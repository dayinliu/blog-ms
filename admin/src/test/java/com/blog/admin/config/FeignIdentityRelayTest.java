package com.blog.admin.config;

import com.blog.common.core.AuthHeaders;
import feign.RequestTemplate;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * Feign 身份头透传纯 Mockito 单测（契约 v1.0）：
 * 有网关身份头时全部复制到出站 Feign 请求；无 X-User-Id（未登录/内部调用）不透传；
 * 无请求上下文时不抛错；缺 username/role 头时不写入 null 头。
 */
@ExtendWith(MockitoExtension.class)
class FeignIdentityRelayTest {

    private final FeignIdentityRelay relay = new FeignIdentityRelay();

    @Mock
    private HttpServletRequest request;

    @BeforeEach
    void setUpRequestContext() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach
    void resetContext() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    @DisplayName("网关身份三头全部复制到出站请求")
    void copies_all_identity_headers_to_outbound_request() {
        when(request.getHeader(AuthHeaders.USER_ID)).thenReturn("1");
        when(request.getHeader(AuthHeaders.USERNAME)).thenReturn("admin");
        when(request.getHeader(AuthHeaders.USER_ROLE)).thenReturn("ADMIN");

        RequestTemplate template = new RequestTemplate();
        relay.apply(template);

        Map<String, Collection<String>> headers = template.headers();
        assertEquals(List.of("1"), headers.get(AuthHeaders.USER_ID));
        assertEquals(List.of("admin"), headers.get(AuthHeaders.USERNAME));
        assertEquals(List.of("ADMIN"), headers.get(AuthHeaders.USER_ROLE));
    }

    @Test
    @DisplayName("未登录（无 X-User-Id）不透传任何头")
    void no_user_id_copies_nothing() {
        when(request.getHeader(AuthHeaders.USER_ID)).thenReturn(null);

        RequestTemplate template = new RequestTemplate();
        relay.apply(template);

        assertNull(headers_first(template, AuthHeaders.USER_ID));
        assertNull(headers_first(template, AuthHeaders.USERNAME));
        assertNull(headers_first(template, AuthHeaders.USER_ROLE));
    }

    @Test
    @DisplayName("无 HTTP 请求上下文（如启动期调用）不抛错、不透传")
    void no_request_context_is_ignored_silently() {
        RequestContextHolder.resetRequestAttributes();

        RequestTemplate template = new RequestTemplate();
        relay.apply(template);

        assertTrue(template.headers().isEmpty());
    }

    @Test
    @DisplayName("缺 username/role 头时只透传存在的头，不写 null 值头")
    void missing_username_or_role_is_skipped() {
        when(request.getHeader(AuthHeaders.USER_ID)).thenReturn("7");
        when(request.getHeader(AuthHeaders.USERNAME)).thenReturn(null);
        when(request.getHeader(AuthHeaders.USER_ROLE)).thenReturn("USER");

        RequestTemplate template = new RequestTemplate();
        relay.apply(template);

        assertEquals(List.of("7"), template.headers().get(AuthHeaders.USER_ID));
        assertNull(headers_first(template, AuthHeaders.USERNAME));
        assertEquals(List.of("USER"), template.headers().get(AuthHeaders.USER_ROLE));
        assertFalse(template.headers().containsKey("X-User-Username"));
    }

    private static String headers_first(RequestTemplate template, String name) {
        Collection<String> values = template.headers().get(name);
        return values == null || values.isEmpty() ? null : values.iterator().next();
    }
}
