package cn.qianlimu.account;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(basePackages = "cn.qianlimu.account")
class Errors {
    private static final Logger log = LoggerFactory.getLogger(Errors.class);

    @ExceptionHandler(Problem.class)
    ResponseEntity<Map<String, Object>> failure(Problem error) {
        var response = ResponseEntity.status(error.status);
        if (error.retry > 0) response.header(HttpHeaders.RETRY_AFTER, Long.toString(error.retry));
        return response.body(Map.of("message", error.getMessage(), "error", error.error, "retryAfter", error.retry));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, Object>> invalid() { return failure(Problem.invalid()); }

    @ExceptionHandler(DuplicateKeyException.class)
    ResponseEntity<Map<String, Object>> duplicate() { return failure(Problem.conflict()); }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Map<String, Object>> unexpected(Exception error) {
        // 绝不输出可能包含邮箱、授权码、令牌或密钥的原始异常正文。
        log.error("用户中心请求失败，异常类型 {}", error.getClass().getSimpleName());
        return failure(new Problem(500, "internal", "服务暂时不可用，请稍后再试"));
    }
}
