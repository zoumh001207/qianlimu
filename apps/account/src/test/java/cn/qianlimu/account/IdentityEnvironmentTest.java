package cn.qianlimu.account;

import java.net.URI;
import java.nio.file.Path;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IdentityEnvironmentTest {
    private static final String LOCAL = "http://127.0.0.1:18581";
    private static final String LIVE = "https://account.example.test";
    private static final String KEY = "only-for-testing-the-identity-environment-mark-001";
    private JdbcTemplate db;
    private TransactionTemplate tx;

    @BeforeEach void init() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().dataSource(ds).load().migrate();
        db = new JdbcTemplate(ds);
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
    }

    private AccountSettings options(String origin, String mode, String secret, String app) {
        return new AccountSettings(URI.create(origin), secret, mode, Path.of("target", "mock"), true,
                "localhost", 465, "no-user", "no-password", "sender@example.invalid",
                app, app.isEmpty() ? "" : "wx-placeholder-secret", "contact@example.invalid", "本机测试", "");
    }

    private void verify(AccountSettings settings) {
        new IdentityEnvironment(db, tx, settings, new Secrets(settings), java.util.Optional.empty()).afterSingletonsInstantiated();
    }

    @Test void previewCannotBecomeProductionEvenAfterDisablingSignIn() {
        var preview = options(LOCAL, "outbox", KEY, "");
        var disabled = options(LOCAL, "disabled", KEY, "");
        verify(disabled);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_environment", Integer.class)).isZero();
        verify(preview);
        verify(disabled);
        verify(preview);
        assertThatThrownBy(() -> verify(options(LIVE, "smtp", KEY, "")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("不同的数据库");
        assertThat(db.queryForObject("SELECT mode_name FROM qlm_environment", String.class)).isEqualTo("preview");
    }

    @Test void productionKeyAndAppIdMustRemainStable() {
        verify(options(LIVE, "smtp", KEY, ""));
        verify(options(LIVE, "smtp", KEY, "wx0000000000000000"));
        verify(options(LIVE, "disabled", KEY, ""));
        assertThatThrownBy(() -> verify(options(LIVE, "smtp", KEY, "wx0000000000000001")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("微信应用");
        assertThatThrownBy(() -> verify(options(LIVE, "smtp", KEY + "changed", "")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("QLM_SECRET");
        assertThatThrownBy(() -> verify(options(LOCAL, "outbox", KEY, "")))
                .isInstanceOf(IllegalStateException.class);
        assertThat(db.queryForMap("SELECT * FROM qlm_environment").toString()).doesNotContain(KEY, "wx0000");
    }

    @Test void importedPreviewUsersDoNotRegisterARealEnvironment() {
        db.update("INSERT INTO qlm_user(id,public_id,nickname,created_at) VALUES ('u','p','测试',1)");
        db.update("INSERT INTO qlm_identity(user_id,provider,subject_key,linked_at) "
                + "VALUES ('u','email','test@qianlimu.test',1)");
        assertThatThrownBy(() -> verify(options(LIVE, "smtp", KEY, "")))
                .isInstanceOf(IllegalStateException.class);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_environment", Integer.class)).isZero();
        verify(options(LOCAL, "outbox", KEY, ""));
        assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_identity", Integer.class)).isOne();
    }

    @Test void productionNeedsSecureCanonicalOrigin() {
        for (String origin : new String[]{LOCAL, "http://account.example.test", "https://u@host.test",
                "https://host.test:", "https://host.test:443", "https://host.test:06500",
                "https://host.test/", "https://host.test#demo", "https://host.test?next=foo", "https://Host.test"}) {
            assertThatThrownBy(() -> options(origin, "smtp", KEY, "")).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> options(LIVE, "outbox", KEY, "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> options(LOCAL, "outbox", KEY, "wx0000000000000000"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> options(LIVE, "smtp", "short", "")).isInstanceOf(IllegalArgumentException.class);
        assertThat(options(LIVE, "smtp", KEY, "").toString()).doesNotContain(KEY, "no-password", "no-user");
    }
}
