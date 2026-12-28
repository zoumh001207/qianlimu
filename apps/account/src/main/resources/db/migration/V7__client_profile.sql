-- 旧账号默认没有登录密码。凭据随邮箱身份一起解绑或注销，不与远控访问密码共用。
ALTER TABLE qlm_identity ADD COLUMN password_hash VARCHAR(160);
-- 空值沿用昵称头像，非空值仅允许内置头像编号或经过重新编码的小尺寸 JPEG。
ALTER TABLE qlm_user ADD COLUMN avatar TEXT;
