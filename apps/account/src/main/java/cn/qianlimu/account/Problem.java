package cn.qianlimu.account;

final class Problem extends RuntimeException {
    final int status;
    final String error;
    final long retry;

    Problem(int status, String error, String message) {
        this(status, error, message, 0);
    }

    Problem(int status, String error, String message, long retry) {
        super(message);
        this.status = status;
        this.error = error;
        this.retry = retry;
    }

    static Problem invalid() { return new Problem(400, "invalid_input", "请核对填写的内容"); }
    static Problem invalidCode() { return new Problem(400, "invalid_code", "验证码不正确或已过期，请重新获取"); }
    static Problem unauthorized() { return new Problem(401, "sign_in", "请重新登录千里目"); }
    static Problem forbidden() { return new Problem(403, "forbidden", "本次请求未获授权"); }
    static Problem sessionChanged() { return new Problem(409, "session_changed", "登录账号已变化，请刷新后重试"); }
    static Problem denied() { return new Problem(404, "not_found", "记录不存在或已失效"); }
    static Problem profileChanged() { return new Problem(409, "profile_changed", "资料或登录状态已变化，请核对最新资料后再操作"); }
    static Problem conflict() { return new Problem(409, "already_linked", "该登录方式已经绑定，请核对当前账号"); }
    static Problem disabled() { return new Problem(503, "unavailable", "此登录方式尚未开通"); }
}
