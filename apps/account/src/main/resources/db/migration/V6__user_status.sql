-- 管理端可停用账号；停用后现有会话失效且不能重新登录。
ALTER TABLE qlm_user ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'active';
