package cn.qianlimu.account;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class SignalDirectory {
    private static final int MAX_BYTES = 1_048_576;
    private static final Pattern TIMESTAMP = Pattern.compile("[0-9]{13}");
    private static final Pattern DIGEST = Pattern.compile("[a-f0-9]{64}");
    private final Path path;
    private final Clock clock;

    SignalDirectory(@Value("${qlm.rtc-index:}") String configured, Clock clock) {
        this.path = configured.isBlank() ? null : Path.of(configured);
        this.clock = clock;
    }

    // 账号进程只读取由本机信令服务导出的在线摘要，不读取信令数据库或管理凭据。
    static String digest(String peer, String key) {
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha.digest(("qianlimu-rtc-1:" + peer + ":" + key)
                    .getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    record Snapshot(boolean available, Set<String> online) {
        static Snapshot unavailable() { return new Snapshot(false, Set.of()); }
        boolean verifies(String proof) { return available && proof != null && online.contains(proof); }
        @Override public String toString() { return "Snapshot[已隐藏在线设备]"; }
    }

    Snapshot read() {
        if (path == null || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return Snapshot.unavailable();
        try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            var data = stream.readNBytes(MAX_BYTES + 1);
            if (data.length > MAX_BYTES || data.length == 0 || data[data.length - 1] != '\n')
                return Snapshot.unavailable();
            var lines = new String(data, StandardCharsets.US_ASCII).split("\n", -1);
            if (!TIMESTAMP.matcher(lines[0]).matches()) return Snapshot.unavailable();
            long age = clock.millis() - Long.parseLong(lines[0]);
            if (age < -2000 || age >= 20000) return Snapshot.unavailable();
            var entries = new HashSet<String>();
            for (int i = 1; i < lines.length - 1; i++) {
                if (!DIGEST.matcher(lines[i]).matches() || !entries.add(lines[i])) return Snapshot.unavailable();
            }
            return new Snapshot(true, entries);
        } catch (IOException | SecurityException failure) {
            return Snapshot.unavailable();
        }
    }
}
