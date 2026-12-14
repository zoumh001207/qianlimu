package cn.qianlimu.account;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 启动时核对当前身份来源和密钥，防止配置错误造成测试账号进入正式服务或老用户重复注册。 */
@Component
@DependsOnDatabaseInitialization
final class IdentityEnvironment implements SmartInitializingSingleton {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final AccountSettings settings;
    private final Secrets secrets;

    IdentityEnvironment(JdbcTemplate db, TransactionTemplate tx, AccountSettings settings, Secrets secrets,
                        java.util.Optional<LocalQq> local) {
        // 不能通过部署环境变量或命令行将公网服务切换到本机模式。
        if (settings.localQq() != local.isPresent()) {
            throw new IllegalStateException("本机 QQ 邮箱只能由专用入口启动");
        }
        this.db = db;
        this.tx = tx;
        this.settings = settings;
        this.secrets = secrets;
    }

    @Override public void afterSingletonsInstantiated() {
        tx.executeWithoutResult(status -> verify());
    }

    private void verify() {
        boolean enabled = !settings.delivery().equals("disabled") || settings.wechat();
        String mode = settings.localQq() ? "local_qq" : settings.delivery().equals("outbox") ? "preview" : "live";
        String check = secrets.hash("environment", "qianlimu-account-v1");
        String wechat = settings.wechat() ? secrets.hash("wechat-app", settings.wechatId()) : null;
        if (enabled) {
            // 并发冷启动时统一以数据库中的第一条配置为准。
            db.update("INSERT INTO qlm_environment(id,mode_name,key_check,wechat_check) VALUES (1,?,?,?) "
                    + "ON DUPLICATE KEY UPDATE id=id", mode, check, wechat);
        }
        record Stored(String mode, String check, String wechat) {}
        var saved = db.query("SELECT mode_name,key_check,wechat_check FROM qlm_environment WHERE id=1 FOR UPDATE",
                (r, i) -> new Stored(r.getString(1), r.getString(2), r.getString(3)));
        if (saved.isEmpty()) return;
        Stored old = saved.getFirst();
        if (!Secrets.matches(check, old.check())) {
            throw new IllegalStateException("摘要密钥和已有数据不匹配，请恢复该环境原有的 QLM_SECRET");
        }
        if (!enabled) return;
        if (!mode.equals(old.mode())) {
            throw new IllegalStateException("测试信箱和真实登录必须使用不同的数据库与配置");
        }
        if (wechat != null && old.wechat() != null && !Secrets.matches(wechat, old.wechat())) {
            throw new IllegalStateException("微信应用与已经登记的身份来源不一致，请先核查迁移方案");
        }
        if (wechat != null && old.wechat() == null) {
            db.update("UPDATE qlm_environment SET wechat_check=? WHERE id=1", wechat);
        }
        // 兼容环境标记引入前的数据库，仅检查是否存在跨环境身份。
        String filter = switch (mode) {
            case "preview" -> "provider<>'email' OR subject_key NOT LIKE '%@qianlimu.test'";
            case "local_qq" -> "provider<>'email' OR subject_key NOT LIKE '%@qq.com'";
            default -> "provider='email' AND subject_key LIKE '%@qianlimu.test'";
        };
        if (!db.query("SELECT 1 FROM qlm_identity WHERE " + filter + " LIMIT 1", (r, i) -> 1).isEmpty()) {
            throw new IllegalStateException("已有登录身份与此环境不匹配，请为测试信箱使用独立数据库");
        }
    }
}
