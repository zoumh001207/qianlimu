package cn.qianlimu.account;

import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

// 官网由静态站点提供全文。独立账号服务沿用相同的客户端入口，只打开本机当前版本的说明。
@RestController
class PortalDocuments {
    @GetMapping("/terms/")
    ResponseEntity<Void> terms() {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create("/#terms")).build();
    }

    @GetMapping("/privacy/")
    ResponseEntity<Void> privacy() {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create("/#privacy")).build();
    }
}
