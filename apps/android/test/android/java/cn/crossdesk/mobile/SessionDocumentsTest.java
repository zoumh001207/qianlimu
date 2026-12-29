package cn.crossdesk.mobile;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.os.Looper;
import android.provider.MediaStore;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.DataInputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

/** 仅访问测试自己创建、未对其他应用公开的下载项，不申请额外存储权限。 */
@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 29)
public class SessionDocumentsTest {
    private static boolean save(SessionDocuments documents, File source, Uri target) throws Exception {
        var result = new CompletableFuture<Boolean>();
        documents.save(source, target, success -> {
            if (Looper.getMainLooper().isCurrentThread()) {
                result.completeExceptionally(new AssertionError("文件写入回调不能阻塞主线程"));
            } else {
                result.complete(success);
            }
        });
        return result.get(10, TimeUnit.SECONDS);
    }

    @Test public void mimeFollowsTheLastExtensionAndIgnoresUnknownTypes() {
        assertEquals("application/pdf", SessionDocuments.documentType("会议.记录.PDF"));
        assertEquals("image/jpeg", SessionDocuments.documentType("photo.JpG"));
        assertEquals("application/octet-stream", SessionDocuments.documentType("没有后缀"));
        assertEquals("application/octet-stream", SessionDocuments.documentType("report.pdf.unknown-qlm"));
    }

    @Test(timeout = 30000) public void duplicateReceiptsReleaseOnlyTheSavedSessionCopy() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var documents = new SessionDocuments(context);
        var base = documents.directory.toPath();
        try {
            var first = Files.createDirectories(base.resolve("received/1")).resolve("report.pdf");
            var other = Files.createDirectories(base.resolve("received/2")).resolve("report.pdf");
            var destination = base.resolve("output.pdf");
            byte[] sample = {1, 3, 5, 7};
            Files.write(first, sample);
            Files.createFile(other);
            var result = new CompletableFuture<java.util.Map<File, Long>>();
            documents.sizes(java.util.List.of(first.toFile(), other.toFile(), destination.toFile()), sizes -> {
                if (Looper.getMainLooper().isCurrentThread()) {
                    result.completeExceptionally(new AssertionError("不能在界面线程查询文件大小"));
                } else result.complete(sizes);
            });
            assertEquals(java.util.Map.of(first.toFile(), 4L, other.toFile(), 0L), result.get(10, TimeUnit.SECONDS));

            // 目录不是可写文件。失败后原收件仍在，换一个目标可再次保存。
            assertFalse(save(documents, first.toFile(), Uri.fromFile(base.toFile())));
            assertArrayEquals(sample, Files.readAllBytes(first));
            assertTrue(save(documents, first.toFile(), Uri.fromFile(destination.toFile())));
            assertArrayEquals(sample, Files.readAllBytes(destination));
            assertFalse(Files.exists(first));
            assertTrue(Files.isRegularFile(other));
            assertTrue(save(documents, other.toFile(), Uri.fromFile(destination.toFile())));
            assertEquals(0, Files.size(destination));
            assertFalse(Files.exists(other));

            // 非收件缓存即使位于同一会话目录，也不能由另存清理逻辑移除。
            var copy = base.resolve("copy.pdf");
            assertTrue(save(documents, destination.toFile(), Uri.fromFile(copy.toFile())));
            assertTrue(Files.exists(destination));
        } finally {
            documents.close();
        }
    }

    @Test(timeout = 45000) public void savesAcrossBufferBoundariesAndRejectsMissingSource() throws Exception {
        assertFalse(Looper.getMainLooper().isCurrentThread());
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var resolver = context.getContentResolver();
        var documents = new SessionDocuments(context);
        Uri target = null;
        try {
            String name = "千里目-保存测试-" + UUID.randomUUID() + ".bin";
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, name);
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            target = resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
            assertNotNull("无法创建测试下载项", target);

            // 两个完整的 64 KiB 块和一个不满块的尾部，检查缓冲区复用和最后一次写入。
            byte[] expected = new byte[2 * 64 * 1024 + 47];
            new Random(7427).nextBytes(expected);
            Files.createDirectories(documents.directory.toPath());
            File source = new File(documents.directory, name);
            Files.write(source.toPath(), expected);
            assertTrue(save(documents, source, target));

            // 再次写入时若源文件已不存在，应回报失败并保留先前写入的内容。
            assertFalse(save(documents, new File(documents.directory, "missing.bin"), target));
            try (InputStream stream = resolver.openInputStream(target)) {
                assertNotNull(stream);
                DataInputStream input = new DataInputStream(stream);
                byte[] actual = new byte[expected.length];
                input.readFully(actual);
                assertEquals("文件末尾出现额外字节", -1, input.read());
                assertArrayEquals(expected, actual);
            }
        } finally {
            documents.close();
            if (target != null) assertEquals("应只删除本次创建的下载项", 1, resolver.delete(target, null, null));
        }
    }
}
