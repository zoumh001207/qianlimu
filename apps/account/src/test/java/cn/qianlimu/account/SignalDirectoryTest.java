package cn.qianlimu.account;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;

class SignalDirectoryTest {
    @Test void onlyFreshWellFormedSnapshotsCanVerifyAHost(@TempDir Path directory) throws Exception {
        var now = 1800000000000L;
        var clock = Clock.fixed(Instant.ofEpochMilli(now), ZoneOffset.UTC);
        var path = directory.resolve("online");
        var index = new SignalDirectory(path.toString(), clock);
        var digest = SignalDirectory.digest("123456789", "ab".repeat(32));
        assertThat(new SignalDirectory("", clock).read().available()).isFalse();
        assertThat(index.read().available()).isFalse();
        for (var malformed : List.of("not a snapshot\n", now + "\nwrong\n", now + "\n" + digest,
                now + "\n" + digest + "\n" + digest + "\n", (now - 20000) + "\n", (now + 2001) + "\n")) {
            Files.writeString(path, malformed);
            assertThat(index.read().available()).isFalse();
        }
        Files.writeString(path, now + "\n" + digest + "\n");
        assertThat(index.read().online()).containsExactly(digest);
        Files.writeString(path, now + "\n");
        assertThat(index.read().online()).isEmpty();
        assertThat(index.read().available()).isTrue();
    }
}
