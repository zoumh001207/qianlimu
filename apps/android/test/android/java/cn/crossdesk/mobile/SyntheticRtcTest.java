package cn.crossdesk.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.ImageFormat;
import android.media.Image;
import android.media.ImageReader;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** 只连本机编排器临时生成的合成画面。通过内存验证可靠数据，不调用系统剪贴板。 */
@RunWith(AndroidJUnit4.class)
public class SyntheticRtcTest {
    private static class Events implements NativeSession.Listener {
        final AtomicReference<String> identity = new AtomicReference<>("");
        final AtomicBoolean connected = new AtomicBoolean(), ended = new AtomicBoolean();
        final AtomicBoolean size = new AtomicBoolean(), securePath = new AtomicBoolean();
        final AtomicBoolean challenge = new AtomicBoolean(), ack = new AtomicBoolean();
        volatile String token;
        volatile boolean forceRelay;
        volatile String expectedTransport = "";
        volatile int reasonCode, progress;
        public void status(String message) {
            progress |= 1;
            if (message.equals(L10n.tr("正在建立安全连接…"))) progress |= 2;
            if (message.equals(L10n.tr("正在确认设备状态…"))) progress |= 4;
            if (message.equals(L10n.tr("正在建立远程连接"))) progress |= 8;
        }
        public void connected() { connected.set(true); }
        public void ended(String reason) {
            // 对外只返回枚举编号，避免异常内容包含设备信息。
            String[] reasons = {"连接超时，请检查设备 ID、服务器及远端在线状态", "服务器登录失败，请检查服务器地址和网络",
                    "连接已断开", "连接失败", "远端已关闭连接", "远端密码错误", "找不到该设备 ID", "远端当前不可用",
                    "无法通过代理取得中继地址", "对端未响应，请确认设备在线后重试。", "服务器 TLS 证书校验失败",
                    "无法发起远程连接", "原生连接初始化失败", "安全存储或证书初始化失败，请重试或清除应用数据"};
            for (int i = 0; i < reasons.length; i++)
                if (L10n.tr(reasons[i]).equals(reason)) reasonCode = i + 1;
            ended.set(true);
        }
        public void data(JSONObject message) { }
        public void videoSize(int width, int height) { size.set(width == 640 && height == 360); }
        public void clipboard(String text) {
            if (token == null) return;
            if (token.equals(text)) challenge.set(true);
            if ((token + "-ack").equals(text)) ack.set(true);
        }
        public void statistics(RemoteNetworkStatistics.Snapshot value) {
            if (value.report != null && value.report.srtp && value.fps > 0
                    && (value.report.mode == 1 || (!forceRelay && value.report.mode == 0))
                    && (expectedTransport.isEmpty() || expectedTransport.equalsIgnoreCase(value.report.relayProtocol))) {
                securePath.set(true);
            }
        }
        public void signaling(int state, String deviceId) {
            if (state == 1 && deviceId.matches("[0-9]{9}")) identity.set(deviceId);
        }
    }

    // close() 将原生析构排入单线程执行器，必须等它释放中继和画面后才能退出测试进程。
    private static void waitForNativeClose() throws Exception {
        var field = NativeSession.class.getDeclaredField("RTC");
        field.setAccessible(true);
        ((ExecutorService) field.get(null)).submit(() -> { }).get(12, TimeUnit.SECONDS);
    }

    @Test public void verifySyntheticScreenAndEcho() throws Exception {
        String socket = InstrumentationRegistry.getArguments().getString("qlmSynthetic", "");
        assumeTrue(socket.matches("qlmTest[0-9a-f]{32}"));
        assertTrue(Build.HARDWARE.startsWith("ranchu") || Build.HARDWARE.startsWith("goldfish"));
        String[] endpoint = NativeSession.publicServerPreset().split(":");
        assertEquals(2, endpoint.length);
        int port = Integer.parseInt(endpoint[1]);
        assertEquals(19099, port);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        assertTrue(prefs.getString("host", "").isEmpty());
        assertTrue(prefs.getString(NativeSession.PROXY_PREFERENCE, "").isEmpty());
        assertFalse(prefs.getBoolean(NativeSession.SESSION_PROXY_PREFERENCE, false));
        boolean existing = prefs.contains(NativeSession.FORCE_RELAY_PREFERENCE);
        boolean previous = prefs.getBoolean(NativeSession.FORCE_RELAY_PREFERENCE, false);
        boolean hadTransport = prefs.contains(NativeSession.RELAY_TRANSPORT_PREFERENCE);
        int savedTransport = NativeSession.relayTransport(prefs);
        Events login = new Events(), peer = new Events();
        AtomicInteger count = new AtomicInteger();
        // 只记录固定分类，不能打印异常消息、媒体帧或会话信息。
        AtomicInteger frameIssue = new AtomicInteger();
        AtomicBoolean dark = new AtomicBoolean(), light = new AtomicBoolean(), invalid = new AtomicBoolean();
        try (LocalSocket pipe = new LocalSocket();
             NativeSession signal = new NativeSession(context, endpoint[0], port, "", "", login);
             ImageReader sink = ImageReader.newInstance(640, 360, ImageFormat.YUV_420_888, 4)) {
            pipe.connect(new LocalSocketAddress(socket, LocalSocketAddress.Namespace.ABSTRACT));
            pipe.setSoTimeout(30000);
            var reader = new BufferedReader(new InputStreamReader(pipe.getInputStream(), StandardCharsets.UTF_8));
            signal.start();
            long end = SystemClock.elapsedRealtime() + 32000;
            while (login.identity.get().isEmpty() && !login.ended.get() && SystemClock.elapsedRealtime() < end)
                SystemClock.sleep(100);
            assertFalse("signaling", login.identity.get().isEmpty());
            pipe.getOutputStream().write("READY\n".getBytes(StandardCharsets.US_ASCII));
            String mode = reader.readLine();
            assertTrue("policy", "auto".equals(mode) || "relay".equals(mode)
                    || "udp".equals(mode) || "tcp".equals(mode));
            peer.forceRelay = !"auto".equals(mode);
            int relayIndex = "tcp".equals(mode) ? 1 : "udp".equals(mode) ? 2 : 0;
            if (relayIndex > 0) peer.expectedTransport = mode;
            peer.token = reader.readLine();
            assertTrue("challenge format", peer.token != null && peer.token.matches("[0-9a-f]{64}"));
            String pair = reader.readLine();
            assertTrue("pair format", pair != null && pair.matches("[0-9]{9}@[^\\r\\n\\x00]{1,374}"));
            assertTrue(prefs.edit().putBoolean(NativeSession.FORCE_RELAY_PREFERENCE, peer.forceRelay)
                    .putInt(NativeSession.RELAY_TRANSPORT_PREFERENCE, relayIndex).commit());
            sink.setOnImageAvailableListener(source -> {
                try (Image frame = source.acquireLatestImage()) {
                    if (frame == null) return;
                    if (frame.getWidth() != 640 || frame.getHeight() != 360) {
                        frameIssue.compareAndSet(0, 1);
                        invalid.set(true);
                        return;
                    }
                    Image.Plane plane = frame.getPlanes()[0];
                    int y = plane.getBuffer().get(plane.getRowStride() * 32 + plane.getPixelStride() * 30) & 255;
                    if (y < 80) dark.set(true);
                    if (y > 180) light.set(true);
                    count.incrementAndGet();
                } catch (RuntimeException error) {
                    frameIssue.compareAndSet(0, error instanceof IllegalStateException ? 2
                            : error instanceof IndexOutOfBoundsException ? 3 : 4);
                    invalid.set(true);
                }
            }, new Handler(Looper.getMainLooper()));
            try (NativeSession client = new NativeSession(context, endpoint[0], port,
                    pair.substring(0, 9), pair.substring(10), peer)) {
                client.surface(sink.getSurface());
                client.start();
                client.connectAs(login.identity.get());
                end = SystemClock.elapsedRealtime() + 64000;
                boolean sent = false;
                long firstFrame = 0;
                AtomicBoolean failed = new AtomicBoolean();
                while (!peer.ack.get() && !peer.ended.get() && !invalid.get() && !failed.get()
                        && SystemClock.elapsedRealtime() < end) {
                    if (count.get() > 0 && firstFrame == 0) firstFrame = SystemClock.elapsedRealtime();
                    if (!sent && peer.connected.get() && peer.size.get() && peer.challenge.get()
                            && peer.securePath.get() && count.get() >= 100 && dark.get() && light.get()
                            && firstFrame > 0 && SystemClock.elapsedRealtime() - firstFrame >= 4500) {
                        sent = true;
                        client.sendClipboard((peer.token + "-screen").getBytes(StandardCharsets.US_ASCII),
                                ok -> failed.set(!ok));
                    }
                    SystemClock.sleep(75);
                }
                String state = "connected=" + peer.connected + " ended=" + peer.ended + " size=" + peer.size
                        + " secure=" + peer.securePath + " light=" + light + " dark=" + dark
                        + " count=" + count + " invalid=" + invalid + " challenge=" + peer.challenge
                        + " sent=" + sent + " ack=" + peer.ack + " progress=" + peer.progress
                        + " reason=" + peer.reasonCode + " imageIssue=" + frameIssue.get();
                assertTrue(state, sent && peer.ack.get() && !failed.get() && !invalid.get());
                // 合成端收到最后一条确认才会退出，回环编排器核对其结果后再通知本端关闭。
                CountDownLatch delivered = new CountDownLatch(1);
                client.sendClipboard((peer.token + "-done").getBytes(StandardCharsets.US_ASCII),
                        ok -> { failed.set(!ok); delivered.countDown(); });
                assertTrue("final reply", delivered.await(5, TimeUnit.SECONDS) && !failed.get());
                pipe.getOutputStream().write(("PASS frames=" + count.get() + " light=1 dark=1 srtp=1 ack=1\n")
                        .getBytes(StandardCharsets.US_ASCII));
                assertTrue("final receipt", "VERIFIED".equals(reader.readLine()));
            } finally {
                sink.setOnImageAvailableListener(null, null);
                waitForNativeClose();
            }
        } finally {
            SharedPreferences.Editor edit = prefs.edit();
            if (existing) edit.putBoolean(NativeSession.FORCE_RELAY_PREFERENCE, previous);
            else edit.remove(NativeSession.FORCE_RELAY_PREFERENCE);
            if (hadTransport) edit.putInt(NativeSession.RELAY_TRANSPORT_PREFERENCE, savedTransport);
            else edit.remove(NativeSession.RELAY_TRANSPORT_PREFERENCE);
            assertTrue(edit.commit());
            waitForNativeClose();
        }
    }
}
