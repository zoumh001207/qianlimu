-- 登录设备保持原有含义。只有明确选择加入本机后才会出现个人电脑记录。
ALTER TABLE qlm_device ADD COLUMN join_revision BIGINT NOT NULL DEFAULT 0;

-- 会话退出后保留电脑备注，移除登录设备或注销账号时级联清理。
-- 不保存设备私钥、远控密码、局域网地址或公网地址。
CREATE TABLE qlm_computer (
    id VARCHAR(36) PRIMARY KEY,
    device_id VARCHAR(36) NOT NULL UNIQUE,
    label VARCHAR(96) NOT NULL,
    key_hash CHAR(64) NOT NULL,
    joined_at BIGINT NOT NULL,
    reported_at BIGINT NOT NULL,
    FOREIGN KEY (device_id) REFERENCES qlm_device(id) ON DELETE CASCADE
);

-- 连接信息只在发布会话内有效，不进入备份。注销登录或移除电脑时立即清理。
CREATE TABLE qlm_computer_status (
    computer_id VARCHAR(36) PRIMARY KEY,
    publishing_session VARCHAR(36) NOT NULL,
    reported_state VARCHAR(16) NOT NULL,
    peer_id VARCHAR(9),
    proof_hash CHAR(64),
    FOREIGN KEY (computer_id) REFERENCES qlm_computer(id) ON DELETE CASCADE,
    FOREIGN KEY (publishing_session) REFERENCES qlm_session(id) ON DELETE CASCADE
);
