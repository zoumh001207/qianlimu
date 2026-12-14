-- 测试账号和正式身份必须使用不同的数据库。这里只记录环境校验值，不保存密钥原文。
CREATE TABLE qlm_environment (
    id INT PRIMARY KEY,
    mode_name VARCHAR(16) NOT NULL,
    key_check CHAR(64) NOT NULL,
    wechat_check CHAR(64)
);
