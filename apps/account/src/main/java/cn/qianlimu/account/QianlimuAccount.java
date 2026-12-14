package cn.qianlimu.account;

import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(AccountSettings.class)
public class QianlimuAccount {
    public static void main(String[] args) {
        if (java.util.Arrays.asList(args).contains("--local-qq-check")) {
            LocalQq.check(args);
            return;
        }
        if (java.util.Arrays.asList(args).contains("--local-qq")) {
            LocalQq.run(args);
            return;
        }
        if (java.util.Arrays.asList(args).contains("--local-preview")) {
            LocalPreview.run(args);
            return;
        }
        SpringApplication.run(QianlimuAccount.class, args);
    }

    // 邮箱、验证码、设备码均按原始字符串校验，不能由数字或布尔值隐式转换。
    @Bean
    Jackson2ObjectMapperBuilderCustomizer requestFormat() {
        return builder -> builder.postConfigurer(mapper -> {
            mapper.coercionConfigFor(LogicalType.Textual)
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
            mapper.coercionConfigFor(LogicalType.Boolean)
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.String, CoercionAction.Fail);
            mapper.getFactory().setStreamReadConstraints(StreamReadConstraints.builder()
                    .maxNestingDepth(16).maxNumberLength(128).maxNameLength(128).maxStringLength(16384).build());
        });
    }

    @Bean
    Clock utcClock() {
        return Clock.systemUTC();
    }
}
