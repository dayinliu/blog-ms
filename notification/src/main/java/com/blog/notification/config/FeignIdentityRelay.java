package com.blog.notification.config;

import com.blog.common.core.AuthHeaders;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Feign 身份头透传（契约 v1.0）：把网关下发的 X-User-Id/X-Username/X-User-Role 复制到出站 Feign 请求。
 *
 * <p>仅存在 HTTP 请求上下文时透传；MQ 消费线程（comment.created/article.published）没有请求上下文，
 * 调用 /internal/* 时自然不携带身份头，符合内部接口语义。</p>
 */
@Component
public class FeignIdentityRelay implements RequestInterceptor {

    @Override
    public void apply(RequestTemplate template) {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            String userId = request.getHeader(AuthHeaders.USER_ID);
            if (userId == null) {
                return;
            }
            template.header(AuthHeaders.USER_ID, userId);
            copyIfPresent(request, template, AuthHeaders.USERNAME);
            copyIfPresent(request, template, AuthHeaders.USER_ROLE);
        }
    }

    private static void copyIfPresent(HttpServletRequest request, RequestTemplate template, String name) {
        String value = request.getHeader(name);
        if (value != null) {
            template.header(name, value);
        }
    }
}
