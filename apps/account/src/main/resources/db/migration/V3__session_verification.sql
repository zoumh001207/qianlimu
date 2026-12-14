-- 重新核验只能使用已绑定身份，与首次登录和新增绑定严格区分。
ALTER TABLE qlm_wechat_flow ADD COLUMN verify_session BOOLEAN NOT NULL DEFAULT FALSE;
