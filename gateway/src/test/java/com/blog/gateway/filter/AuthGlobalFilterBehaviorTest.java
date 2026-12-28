package com.blog.gateway.filter;

import com.blog.common.core.AuthCacheKeys;
import com.blog.common.core.AuthHeaders;
import com.blog.common.core.JwtUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpResponse;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AuthGlobalFilter 行为与安全强化单测（契约 v2.0 + R2-SEC-B01/B02/B03 闭环）：
 * 弱/占位密钥拒启、持久化 tokenVersion+角色一致校验、Redis 缺失/重启回源 user-service 权威态、
 * 缓存损坏与双源不可用 fail-closed、narrow onErrorResume 不吞下游异常、全前缀 X-User* 剥离、路径段边界匹配。
 */
class AuthGlobalFilterBehaviorTest {

    private static final String SECRET = "k8x9P2mN4qR7vW1yZ3bC6fH0jL5tS8uD2aE4gK7nQ1w=";

    private AuthGlobalFilter filter;
    private GatewayFilterChain chain;
    private ReactiveStringRedisTemplate redisTemplate;
    private ReactiveValueOperations<String, String> valueOps;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisTemplate = mock(ReactiveStringRedisTemplate.class);
        valueOps = mock(ReactiveValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(anyString())).thenReturn(Mono.empty());
        when(valueOps.setIfAbsent(anyString(), anyString())).thenReturn(Mono.just(true));
        ObjectProvider<ReactiveStringRedisTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(redisTemplate);
        filter = new AuthGlobalFilter(provider, SECRET);
        chain = mock(GatewayFilterChain.class);
        when(chain.filter(any(ServerWebExchange.class))).thenReturn(Mono.empty());
    }

    private String tokenOf(long uid, String username, String role, int tv) {
        return JwtUtil.sign(uid, username, role, tv, SECRET, 30);
    }

    private String tokenOf(long uid, String username, String role) {
        return tokenOf(uid, username, role, 1);
    }

    private MockServerWebExchange exchangeOf(MockServerHttpRequest request) {
        return MockServerWebExchange.from(request);
    }

    private ServerWebExchange capturedForward() {
        ArgumentCaptor<ServerWebExchange> captor = ArgumentCaptor.forClass(ServerWebExchange.class);
        verify(chain).filter(captor.capture());
        return captor.getValue();
    }

    @SuppressWarnings("unchecked")
    private AuthGlobalFilter filterWithFallback(String jsonBody) {
        ExchangeFunction ef = req -> Mono.just(ClientResponse.create(HttpStatus.OK)
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .body(jsonBody)
                .build());
        WebClient.Builder webClientBuilder = WebClient.builder().exchangeFunction(ef);
        ObjectProvider<ReactiveStringRedisTemplate> redisProvider = mock(ObjectProvider.class);
        when(redisProvider.getIfAvailable()).thenReturn(redisTemplate);
        ObjectProvider<WebClient.Builder> webProvider = mock(ObjectProvider.class);
        when(webProvider.getIfAvailable()).thenReturn(webClientBuilder);
        return new AuthGlobalFilter(redisProvider, webProvider, SECRET);
    }

    // ---------- R2-SEC-B01：弱密钥/缺失密钥/公开占位密钥拒绝启动 ----------

    @Test
    @SuppressWarnings("unchecked")
    void missingWeakOrPlaceholderSecret_failsFastAtConstruction() {
        ObjectProvider<ReactiveStringRedisTemplate> provider = mock(ObjectProvider.class);
        assertThrows(IllegalStateException.class, () -> new AuthGlobalFilter(provider, ""));
        assertThrows(IllegalStateException.class, () -> new AuthGlobalFilter(provider, "short-secret"));
        assertThrows(IllegalStateException.class,
                () -> new AuthGlobalFilter(provider, "change-me-to-random-string-at-least-32-chars"));
        assertThrows(IllegalStateException.class,
                () -> new AuthGlobalFilter(provider, "blog-secret-key-please-change-in-production-2026"));
    }

    // ---------- 强制鉴权路由：封禁拦截 & R2-SEC-B02 并发降权 tokenVersion 失效 ----------

    @Test
    void bannedUserOnAuthRoute_getsHttp403WithCode40301() {
        when(valueOps.get(AuthGlobalFilter.AUTH_STATE_KEY_PREFIX + 7))
                .thenReturn(Mono.just(AuthCacheKeys.encodeAuthState("BANNED", "USER", 2, "刷屏作弊")));
        MockServerWebExchange exchange = exchangeOf(MockServerHttpRequest
                .get("/api/v1/notification/list")
                .header("Authorization", "Bearer " + tokenOf(7L, "bob", "USER", 1))
                .build());

        filter.filter(exchange, chain).block();

        MockServerHttpResponse response = (MockServerHttpResponse) exchange.getResponse();
        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        String body = response.getBodyAsString().block();
        assertTrue(body.contains("40301"));
        assertTrue(body.contains("刷屏作弊"));
        verify(chain, never()).filter(any(ServerWebExchange.class));
    }

    @Test
    void bannedStateWithBlankReason_usesDefaultReason() {
        when(valueOps.get(AuthGlobalFilter.AUTH_STATE_KEY_PREFIX + 7))
                .thenReturn(Mono.just("BANNED|USER|2| "));
        MockServerWebExchange exchange = exchangeOf(MockServerHttpRequest
                .get("/api/v1/media/list")
                .header("Authorization", "Bearer " + tokenOf(7L, "bob", "USER", 2))
                .build());

        filter.filter(exchange, chain).block();

        assertEquals(HttpStatus.FORBIDDEN, exchange.getResponse().getStatusCode());
        assertTrue(((MockServerHttpResponse) exchange.getResponse()).getBodyAsString().block()
                .contains("账号已被封禁：违反社区规范"));
    }

    /** R2-SEC-B02：即使并发登录在降权之后才完成签发，因携带旧 tv=1 < 当前 tv=2 且 role=ADMIN != USER，仍立即拒签 40101。 */
    @Test
    void concurrentLoginOldRoleToken_rejectedImmediatelyByTokenVersion() {
        String lateSignedOldRoleToken = tokenOf(2L, "exadmin", "ADMIN", 1);
        when(valueOps.get(AuthGlobalFilter.AUTH_STATE_KEY_PREFIX + 2))
                .thenReturn(Mono.just(AuthCacheKeys.encodeAuthState("ACTIVE", "USER", 2, null)));
        MockServerWebExchange exchange = exchangeOf(MockServerHttpRequest
                .get("/api/v1/admin/dashboard")
                .header("Authorization", "Bearer " + lateSignedOldRoleToken)
                .build());

        filter.filter(exchange, chain).block();

        MockServerHttpResponse response = (MockServerHttpResponse) exchange.getResponse();
        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertTrue(response.getBodyAsString().block().contains("40101"));
        verify(chain, never()).filter(any(ServerWebExchange.class));
    }

    // ---------- R2-SEC-B03：Redis 丢失/重建回源权威数据库 & 缓存损坏/双源故障 fail-closed ----------

    @Test
    void redisCacheMissAfterFlush_fallsBackToAuthoritativeUserServiceAndBlocksDemotedToken() {
        when(valueOps.get(AuthGlobalFilter.AUTH_STATE_KEY_PREFIX + 2)).thenReturn(Mono.empty());
        AuthGlobalFilter fallbackFilter = filterWithFallback(
                "{\"code\":0,\"message\":\"ok\",\"data\":{\"userId\":2,\"status\":\"ACTIVE\",\"role\":\"USER\",\"tokenVersion\":2,\"banReason\":null}}");

        MockServerWebExchange exchange = exchangeOf(MockServerHttpRequest
                .get("/api/v1/admin/dashboard")
                .header("Authorization", "Bearer " + tokenOf(2L, "exadmin", "ADMIN", 1))
                .build());

        fallbackFilter.filter(exchange, chain).block();

        assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
        verify(valueOps).setIfAbsent(AuthGlobalFilter.AUTH_STATE_KEY_PREFIX + 2, "ACTIVE|USER|2|");
        verify(chain, never()).filter(any(ServerWebExchange.class));
    }

    @Test
    void redisCacheMissAfterFlush_fallsBackAndAllowsValidActiveUser() {
        when(valueOps.get(AuthGlobalFilter.AUTH_STATE_KEY_PREFIX + 7)).thenReturn(Mono.empty());
        AuthGlobalFilter fallbackFilter = filterWithFallback(
                "{\"code\":0,\"message\":\"ok\",\"data\":{\"userId\":7,\"status\":\"ACTIVE\",\"role\":\"USER\",\"tokenVersion\":1,\"banReason\":null}}");

        MockServerWebExchange exchange = exchangeOf(MockServerHttpRequest
                .get("/api/v1/notification/list")
                .header("Authorization", "Bearer " + tokenOf(7L, "bob", "USER", 1))
                .build());

        fallbackFilter.filter(exchange, chain).block();

        ServerWebExchange forwarded = capturedForward();
        assertEquals("7", forwarded.getRequest().getHeaders().getFirst(AuthHeaders.USER_ID));
        assertEquals("USER", forwarded.getRequest().getHeaders().getFirst(AuthHeaders.USER_ROLE));
    }

    @Test
    void malformedAuthStateCache_failsClosedWith503() {
        when(valueOps.get(AuthGlobalFilter.AUTH_STATE_KEY_PREFIX + 7)).thenReturn(Mono.just("CORRUPTED_VALUE"));
        MockServerWebExchange exchange = exchangeOf(MockServerHttpRequest
                .get("/api/v1/notification/list")
                .header("Authorization", "Bearer " + tokenOf(7L, "bob", "USER", 1))
                .build());

        filter.filter(exchange, chain).block();

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exchange.getResponse().getStatusCode());
        verify(chain, never()).filter(any(ServerWebExchange.class));
    }

    @Test
    void redisOutageWithoutFallback_onAuthRoute_failsClosedWith503() {
        when(valueOps.get(anyString())).thenReturn(Mono.error(new RuntimeException("connection refused")));
        MockServerWebExchange exchange = exchangeOf(MockServerHttpRequest
                .get("/api/v1/notification/list")
                .header("Authorization", "Bearer " + tokenOf(7L, "bob", "USER"))
                .build());

        filter.filter(exchange, chain).block();

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exchange.getResponse().getStatusCode());
        assertTrue(((MockServerHttpResponse) exchange.getResponse()).getBodyAsString().block().contains("50001"));
        verify(chain, never()).filter(any(ServerWebExchange.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void noRedisAndNoFallback_onAuthRoute_failsClosedWith503() {
        ObjectProvider<ReactiveStringRedisTemplate> absent = mock(ObjectProvider.class);
        when(absent.getIfAvailable()).thenReturn(null);
        AuthGlobalFilter noRedisFilter = new AuthGlobalFilter(absent, SECRET);
        MockServerWebExchange exchange = exchangeOf(MockServerHttpRequest
                .get("/api/v1/notification/list")
                .header("Authorization", "Bearer " + tokenOf(7L, "bob", "USER"))
                .build());

        noRedisFilter.filter(exchange, chain).block();

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exchange.getResponse().getStatusCode());
        verify(chain, never()).filter(any(ServerWebExchange.class));
    }

    /** 建议 #2：onErrorResume 仅包裹鉴权查询，下游 chain.filter 异常绝不被误判为 503 或重复调用。 */
    @Test
    void downstreamChainError_isNotSwallowedAs503OrRetried() {
        when(valueOps.get(AuthGlobalFilter.AUTH_STATE_KEY_PREFIX + 7))
                .thenReturn(Mono.just(AuthCacheKeys.encodeAuthState("ACTIVE", "USER", 1, null)));
        when(chain.filter(any(ServerWebExchange.class))).thenReturn(Mono.error(new IllegalStateException("downstream boom")));

        MockServerWebExchange exchange = exchangeOf(MockServerHttpRequest
                .get("/api/v1/notification/list")
                .header("Authorization", "Bearer " + tokenOf(7L, "bob", "USER", 1))
                .build());

        assertThrows(IllegalStateException.class, () -> filter.filter(exchange, chain).block());
        verify(chain, times(1)).filter(any(ServerWebExchange.class));
    }

    @Test
    void authRouteWithoutToken_getsHttp401WithCode40101() {
        MockServerWebExchange exchange = exchangeOf(MockServerHttpRequest
                .get("/api/v1/notification/list").build());

        filter.filter(exchange, chain).block();

        MockServerHttpResponse response = (MockServerHttpResponse) exchange.getResponse();
        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertTrue(response.getBodyAsString().block().contains("40101"));
        verify(chain, never()).filter(any(ServerWebExchange.class));
    }

    @Test
    void authRouteWithGarbageToken_getsHttp401() {
        MockServerWebExchange exchange = exchangeOf(MockServerHttpRequest
                .get("/api/v1/notification/list")
                .header("Authorization", "Bearer not-a-jwt")
                .build());

        filter.filter(exchange, chain).block();

        assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
        verify(chain, never()).filter(any(ServerWebExchange.class));
    }

    // ---------- 白名单路由：可选 JWT 解析与 SEC-05 边界 ----------

    @Test
    void whitelistRouteWithValidToken_injectsIdentity() {
        when(valueOps.get(AuthGlobalFilter.AUTH_STATE_KEY_PREFIX + 7))
                .thenReturn(Mono.just(AuthCacheKeys.encodeAuthState("ACTIVE", "USER", 1, null)));
        MockServerWebExchange exchange = exchangeOf(MockServerHttpRequest
                .get("/api/v1/article/12")
                .header("Authorization", "Bearer " + tokenOf(7L, "bob", "USER", 1))
                .build());

        filter.filter(exchange, chain).block();

        ServerWebExchange forwarded = capturedForward();
        assertEquals("7", forwarded.getRequest().getHeaders().getFirst(AuthHeaders.USER_ID));
        assertEquals("bob", forwarded.getRequest().getHeaders().getFirst(AuthHeaders.USERNAME));
        assertEquals("USER", forwarded.getRequest().getHeaders().getFirst(AuthHeaders.USER_ROLE));
    }

    @Test
    void whitelistRouteWithBannedToken_treatedAsAnonymous() {
        when(valueOps.get(AuthGlobalFilter.AUTH_STATE_KEY_PREFIX + 7))
                .thenReturn(Mono.just(AuthCacheKeys.encodeAuthState("BANNED", "USER", 2, "违规")));
        MockServerWebExchange exchange = exchangeOf(MockServerHttpRequest
                .get("/api/v1/article/12")
                .header("Authorization", "Bearer " + tokenOf(7L, "bob", "USER", 1))
                .build());

        filter.filter(exchange, chain).block();

        ServerWebExchange forwarded = capturedForward();
        assertNull(forwarded.getRequest().getHeaders().getFirst(AuthHeaders.USER_ID));
    }

    @Test
    void whitelistRouteWithRedisOutage_safelyDegradesToAnonymous() {
        when(valueOps.get(anyString())).thenReturn(Mono.error(new RuntimeException("redis down")));
        MockServerWebExchange exchange = exchangeOf(MockServerHttpRequest
                .get("/api/v1/article/12")
                .header("Authorization", "Bearer " + tokenOf(7L, "bob", "USER"))
                .build());

        filter.filter(exchange, chain).block();

        ServerWebExchange forwarded = capturedForward();
        assertNull(forwarded.getRequest().getHeaders().getFirst(AuthHeaders.USER_ID));
    }

    @Test
    void prefixWhitelistEnforcesSegmentBoundary() {
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/search"));
        assertTrue(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/search/suggest"));
        assertFalse(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/search-admin"));
        assertFalse(AuthGlobalFilter.isWhitelisted("GET", "/api/v1/comment/tree-admin"));
    }

    // ---------- SEC-04：全前缀 X-User* 剥离 ----------

    @Test
    void spoofedIdentityHeaders_includingCustomXUserPrefix_areAlwaysStripped() {
        MockServerWebExchange exchange = exchangeOf(MockServerHttpRequest
                .post("/api/v1/user/login")
                .header(AuthHeaders.USER_ID, "999")
                .header(AuthHeaders.USERNAME, "hacker")
                .header(AuthHeaders.USER_ROLE, "ADMIN")
                .header("X-User-Custom-Scope", "super")
                .build());

        filter.filter(exchange, chain).block();

        ServerWebExchange forwarded = capturedForward();
        assertNull(forwarded.getRequest().getHeaders().getFirst(AuthHeaders.USER_ID));
        assertNull(forwarded.getRequest().getHeaders().getFirst(AuthHeaders.USERNAME));
        assertNull(forwarded.getRequest().getHeaders().getFirst(AuthHeaders.USER_ROLE));
        assertNull(forwarded.getRequest().getHeaders().getFirst("X-User-Custom-Scope"));
    }
}
