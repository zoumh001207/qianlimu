-- 账号与远控授权完全分离。所有时间字段均为 UTC 毫秒。
CREATE TABLE qlm_user (
    id VARCHAR(36) PRIMARY KEY,
    public_id VARCHAR(16) NOT NULL UNIQUE,
    nickname VARCHAR(96) NOT NULL,
    created_at BIGINT NOT NULL
);
CREATE TABLE qlm_user_agreement (
    user_id VARCHAR(36) NOT NULL,
    revision VARCHAR(24) NOT NULL,
    accepted_at BIGINT NOT NULL,
    PRIMARY KEY (user_id, revision),
    FOREIGN KEY (user_id) REFERENCES qlm_user(id) ON DELETE CASCADE
);
-- 同一账号每种登录身份只能绑定一次，同一身份不能被多个账号共用。
CREATE TABLE qlm_identity (
    user_id VARCHAR(36) NOT NULL,
    provider VARCHAR(16) NOT NULL,
    subject_key VARCHAR(254) NOT NULL,
    linked_at BIGINT NOT NULL,
    PRIMARY KEY (user_id, provider),
    UNIQUE (provider, subject_key),
    FOREIGN KEY (user_id) REFERENCES qlm_user(id) ON DELETE CASCADE
);
-- 这里只保存用户主动登记的客户端名称，不保存远端 IP、直连口令或系统凭据。
CREATE TABLE qlm_device (
    id VARCHAR(36) PRIMARY KEY,
    user_id VARCHAR(36) NOT NULL,
    install_hash CHAR(64) NOT NULL,
    label VARCHAR(96) NOT NULL,
    platform VARCHAR(16) NOT NULL,
    paired_at BIGINT NOT NULL,
    seen_at BIGINT NOT NULL,
    UNIQUE (user_id, install_hash),
    FOREIGN KEY (user_id) REFERENCES qlm_user(id) ON DELETE CASCADE
);
CREATE TABLE qlm_session (
    id VARCHAR(36) PRIMARY KEY,
    user_id VARCHAR(36) NOT NULL,
    token_hash CHAR(64) NOT NULL UNIQUE,
    login_method VARCHAR(16) NOT NULL,
    device_id VARCHAR(36),
    started_at BIGINT NOT NULL,
    seen_at BIGINT NOT NULL,
    expires_at BIGINT NOT NULL,
    FOREIGN KEY (user_id) REFERENCES qlm_user(id) ON DELETE CASCADE,
    FOREIGN KEY (device_id) REFERENCES qlm_device(id) ON DELETE CASCADE
);
CREATE INDEX idx_session_user ON qlm_session(user_id,expires_at);
CREATE INDEX idx_session_expiry ON qlm_session(expires_at);
CREATE TABLE qlm_event (
    id VARCHAR(36) PRIMARY KEY,
    user_id VARCHAR(36) NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    happened_at BIGINT NOT NULL,
    FOREIGN KEY (user_id) REFERENCES qlm_user(id) ON DELETE CASCADE
);
CREATE INDEX idx_event_user ON qlm_event(user_id,happened_at);
CREATE INDEX idx_event_time ON qlm_event(happened_at);
-- 验证码、会话令牌与临时授权凭据只保留带密钥的摘要。
CREATE TABLE qlm_email_code (
    scope_hash CHAR(64) PRIMARY KEY,
    code_hash CHAR(64) NOT NULL,
    attempts INT NOT NULL,
    expires_at BIGINT NOT NULL
);
CREATE INDEX idx_code_expiry ON qlm_email_code(expires_at);
CREATE TABLE qlm_limit (
    bucket_hash CHAR(64) PRIMARY KEY,
    hits INT NOT NULL,
    resets_at BIGINT NOT NULL
);
CREATE INDEX idx_limit_reset ON qlm_limit(resets_at);
CREATE TABLE qlm_wechat_flow (
    state_hash CHAR(64) PRIMARY KEY,
    browser_hash CHAR(64) NOT NULL,
    bind_session VARCHAR(36),
    expires_at BIGINT NOT NULL,
    FOREIGN KEY (bind_session) REFERENCES qlm_session(id) ON DELETE CASCADE
);
CREATE INDEX idx_wechat_expiry ON qlm_wechat_flow(expires_at);
CREATE TABLE qlm_pairing (
    poll_hash CHAR(64) PRIMARY KEY,
    code_hash CHAR(64) NOT NULL UNIQUE,
    install_hash CHAR(64) NOT NULL,
    platform VARCHAR(16) NOT NULL,
    label VARCHAR(96) NOT NULL,
    expires_at BIGINT NOT NULL,
    approved_by VARCHAR(36),
    approved_at BIGINT,
    FOREIGN KEY (approved_by) REFERENCES qlm_session(id) ON DELETE CASCADE
);
CREATE INDEX idx_pairing_expiry ON qlm_pairing(expires_at);
