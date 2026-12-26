package com.blog.admin.config;

import com.blog.common.core.AuthHeaders;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Feign 身份头透传（契约 v1.0）：把网关下发的 X-User-Id/X-Username/X-User-Role
 * 复制到 admin-service 的全部出站 Feign 请求，下游服务据此完成鉴权，
 * 保证"透传接口以原始调用者（ADMIN）身份"到达 article/comment/user/media。
 *
 * <p>仅存在 HTTP 请求上下文且带 X-User-Id 时透传；缺 username/role 头时跳过对应头，
 * 不写入 null 值。</p>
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
            copyIfPresent(template, AuthHeaders.USERNAME, request.getHeader(AuthHeaders.USERNAME));
            copyIfPresent(template, AuthHeaders.USER_ROLE, request.getHeader(AuthHeaders.USER_ROLE));
        }
    }

    private static void copyIfPresent(RequestTemplate template, String name, String value) {
        if (value != null) {
            template.header(name, value);
        }
    }
}
