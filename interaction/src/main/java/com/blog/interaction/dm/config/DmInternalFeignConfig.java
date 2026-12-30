package com.blog.interaction.dm.config;

import com.blog.contract.feign.MediaPrivateClient;
import feign.RequestInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 私信内部 Feign 认证配置：仅对 {@link MediaPrivateClient} 自动附加 {@code X-Internal-Service-Token}，
 * 避免向其他 Feign 客户端泄漏内部服务令牌；严禁打印令牌值。
 */
@Configuration
public class DmInternalFeignConfig {

    @Bean
    public RequestInterceptor mediaPrivateInternalTokenInterceptor(
            @Value("${blog.internal.service-token:}") String internalServiceToken) {
        String token = internalServiceToken == null ? "" : internalServiceToken.trim();
        return template -> {
            if (token.isEmpty() || template.feignTarget() == null) {
                return;
            }
            if (MediaPrivateClient.class.equals(template.feignTarget().type())) {
                template.header(MediaPrivateClient.INTERNAL_SERVICE_TOKEN_HEADER, token);
            }
        };
    }
}
