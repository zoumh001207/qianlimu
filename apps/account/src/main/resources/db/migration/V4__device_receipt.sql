-- 只有新签发的客户端凭据需要在短时限内确认。历史会话、浏览器和旧版应用写入的记录保持原有效期。
ALTER TABLE qlm_session ADD COLUMN receipt_pending BOOLEAN NOT NULL DEFAULT FALSE;
