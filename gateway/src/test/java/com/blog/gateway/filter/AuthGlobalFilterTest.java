package com.blog.gateway.filter;

import com.blog.common.core.JwtUtil;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 白名单与 JWT 往返纯逻辑测试（契约 v2.0 §2）。 */
class AuthGlobalFilterTest {

    private static final String SECRET = "blog-ms-dev-secret-please-change-32ch";

    @Test
    void loginAndRegisterAreWhitelisted() {
        assertTrue(AuthGlobalFilter.isWhitelisted("POST", "/api/v1/user/login"));
        assertTrue(AuthGlobalFilter.isWhitelisted("POST", "/api/v1/user/register"));
    }

    @Test
    void publicReadEndpointsAreWhitelisted() {
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/article/12"));
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/article/archives"));
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/article/hot-authors"));
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/category/list"));
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/tag/list"));
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/tag/hot"));
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/search?q=java"));
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/comment/tree/3"));
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/v3/api-docs"));
    }

    /** 契约 v2.0 §2.2：用户公开主页与 interaction 公开读白名单。 */
    @Test
    void v2PublicUserAndInteractionEndpointsAreWhitelisted() {
        // 用户公开资料与聚合主页（数字 id）
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/user/12"));
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/user/12/profile"));
        // interaction 公开读
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/interaction/author/12/stats"));
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/interaction/author/12/followers"));
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/interaction/author/12/following"));
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/interaction/user/12/favorites"));
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/interaction/article/12/status"));
    }

    @Test
    void protectedEndpointsAreNotWhitelisted() {
        assertFalse(AuthGlobalFilter.isWhitelisted("POST", "/api/v1/article"));
        assertFalse(AuthGlobalFilter.isWhitelisted("POST", "/api/v1/comment"));
        assertFalse(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/notification/list"));
        assertFalse(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/admin/dashboard"));
        // 非数字 id 的 article 路径不可匿名（admin/list 等子路径）
        assertFalse(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/article/admin/list"));
        // 非公开方法不得匿名
        assertFalse(AuthGlobalFilter.isWhitelisted("DELETE", "/api/v1/article/12"));
        // me / list / 管理端操作不属于 {id} 数字白名单
        assertFalse(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/user/me"));
        assertFalse(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/user/list"));
        assertFalse(AuthGlobalFilter.isWhitelisted("PUT", "/api/v1/user/12/ban"));
        assertFalse(AuthGlobalFilter.isWhitelisted("PUT", "/api/v1/user/12/unban"));
        assertFalse(AuthGlobalFilter.isWhitelisted("PUT", "/api/v1/user/12/role"));
        // interaction 写操作与非白名单读
        assertFalse(AuthGlobalFilter.isWhitelisted("POST", "/api/v1/interaction/article/12/like"));
        assertFalse(AuthGlobalFilter.isWhitelisted("DELETE", "/api/v1/interaction/follow/12"));
        assertFalse(AuthGlobalFilter.isWhitelisted("POST", "/api/v1/interaction/report"));
        assertFalse(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/interaction/admin/reports"));
        assertFalse(AuthGlobalFilter.isWhitelisted("POST", "/api/v1/interaction/follow/12"));
    }

    @Test
    void jwtRoundTripCarriesIdentity() {
        String token = JwtUtil.sign(7L, "admin", "ADMIN", SECRET, 30);
        JwtUtil.JwtPayload payload = JwtUtil.parse(token, SECRET);
        assertEquals(7L, payload.uid());
        assertEquals("admin", payload.username());
        assertEquals("ADMIN", payload.role());
    }

    @Test
    void tamperedTokenRejected() {
        String token = JwtUtil.sign(1L, "u", "USER", SECRET, 30);
        String tampered = token.substring(0, token.length() - 3) + "abc";
        try {
            JwtUtil.parse(tampered, SECRET);
            assertTrue(false, "should reject");
        } catch (Exception expected) {
            assertTrue(true);
        }
    }
}
