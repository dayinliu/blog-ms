package com.blog.gateway.filter;

import com.blog.common.core.AuthCacheKeys;
import com.blog.common.core.AuthHeaders;
import com.blog.common.core.JwtUtil;
import com.blog.gateway.dm.DmWsGatewayHeaders;
import com.blog.gateway.dm.DmWsTicketService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Gateway DM WS 同链签票、精确路径拦截、Origin 校验、防伪造头与子协议剥离单测。 */
class AuthGlobalFilterDmWsTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef";

    private ReactiveStringRedisTemplate redis;
    private ReactiveValueOperations<String, String> valueOps;
    private DmWsTicketService ticketService;
    private AuthGlobalFilter filter;
    private String validJwt;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(ReactiveStringRedisTemplate.class);
        valueOps = mock(ReactiveValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(AuthCacheKeys.USER_AUTH_STATE_PREFIX + "101"))
                .thenReturn(Mono.just("ACTIVE|USER|1|"));

        ticketService = mock(DmWsTicketService.class);
        when(ticketService.isOriginAllowed(eq("http://localhost:5173"), any(), any())).thenReturn(true);

        ObjectProvider<ReactiveStringRedisTemplate> redisProvider = mock(ObjectProvider.class);
        when(redisProvider.getIfAvailable()).thenReturn(redis);
        ObjectProvider<DmWsTicketService> ticketProvider = mock(ObjectProvider.class);
        when(ticketProvider.getIfAvailable()).thenReturn(ticketService);

        filter = new AuthGlobalFilter(redisProvider, null, SECRET, ticketProvider, "gw-internal-test-token");
        validJwt = JwtUtil.sign(101L, "userA", "USER", 1, SECRET, 3600L);
    }

    @Test
    void wsTicketShortCircuitsInSameFilterChainWithNoStore() {
        when(ticketService.issue(any(), eq("http://localhost:5173"), any()))
                .thenReturn(Mono.just(new DmWsTicketService.IssueResult(
                        true, "secret-ticket", "2026-12-30T13:00:30.000+08:00", null)));

        MockServerHttpRequest req = MockServerHttpRequest.post("/api/v1/interaction/dm/ws-ticket")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt)
                .header("Origin", "http://localhost:5173")
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(req);
        GatewayFilterChain chain = mock(GatewayFilterChain.class);

        filter.filter(exchange, chain).block();

        verifyNoInteractions(chain);
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(exchange.getResponse().getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("secret-ticket");
    }

    @Test
    void wsTicketRejectsMissingAuthQueryAndBadOrigin() {
        GatewayFilterChain chain = mock(GatewayFilterChain.class);

        // 未登录
        MockServerWebExchange noAuth = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/interaction/dm/ws-ticket")
                        .header("Origin", "http://localhost:5173").build());
        filter.filter(noAuth, chain).block();
        assertThat(noAuth.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // 带 query
        MockServerWebExchange withQuery = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/interaction/dm/ws-ticket?foo=1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt)
                        .header("Origin", "http://localhost:5173").build());
        filter.filter(withQuery, chain).block();
        assertThat(withQuery.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // 缺失 Origin
        MockServerWebExchange noOrigin = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/interaction/dm/ws-ticket")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt).build());
        filter.filter(noOrigin, chain).block();
        assertThat(noOrigin.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        verifyNoInteractions(chain);
    }

    @Test
    void validWsHandshakeInjectsFiveTrustedHeadersStripsSpoofedAndOverwritesSubprotocol() {
        long expMs = Instant.now().plusSeconds(300).toEpochMilli();
        when(ticketService.consume(eq("tok1"), eq("http://localhost:5173"), any()))
                .thenReturn(Mono.just(new DmWsTicketService.ConsumeResult(
                        true, false, false, false,
                        new DmWsTicketService.TicketIdentity(101L, "userA", "USER", 1, expMs))));

        MockServerHttpRequest req = MockServerHttpRequest.get("/api/v1/interaction/dm/ws")
                .header(HttpHeaders.UPGRADE, "websocket")
                .header(HttpHeaders.CONNECTION, "Upgrade")
                .header("Sec-WebSocket-Key", "dGhlIHNhbXBsZSBub25jZQ==")
                .header("Sec-WebSocket-Version", "13")
                .header("Sec-WebSocket-Protocol", "dm.v1, ticket.tok1")
                .header("Origin", "http://localhost:5173")
                .header(HttpHeaders.AUTHORIZATION, "Bearer must-be-stripped")
                .header("X-Internal-Service-Token", "spoofed-internal-token")
                .header("x-internal-custom", "spoofed")
                .header("x-USER-id", "999")
                .header("X-Username", "evil")
                .header("x-dm-jwt-exp-ms", "9999999999999")
                .header("X-DM-TOKEN-VERSION", "99")
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(req);
        AtomicReference<ServerHttpRequest> forwarded = new AtomicReference<>();
        GatewayFilterChain chain = ex -> {
            forwarded.set(ex.getRequest());
            return Mono.empty();
        };

        filter.filter(exchange, chain).block();

        ServerHttpRequest out = forwarded.get();
        assertThat(out).isNotNull();
        assertThat(out.getHeaders().getFirst(AuthHeaders.USER_ID)).isEqualTo("101");
        assertThat(out.getHeaders().getFirst(AuthHeaders.USERNAME)).isEqualTo("userA");
        assertThat(out.getHeaders().getFirst(AuthHeaders.USER_ROLE)).isEqualTo("USER");
        assertThat(out.getHeaders().getFirst(DmWsGatewayHeaders.JWT_EXP_MS)).isEqualTo(String.valueOf(expMs));
        assertThat(out.getHeaders().getFirst(DmWsGatewayHeaders.TOKEN_VERSION)).isEqualTo("1");
        assertThat(out.getHeaders().getFirst(DmWsGatewayHeaders.INTERNAL_SERVICE_TOKEN))
                .isEqualTo("gw-internal-test-token");
        assertThat(out.getHeaders().getFirst("x-internal-custom")).isNull();
        assertThat(out.getHeaders().getFirst(HttpHeaders.AUTHORIZATION)).isNull();
        assertThat(out.getHeaders().get("Sec-WebSocket-Protocol")).containsExactly("dm.v1");
    }

    @Test
    void higherForgedTokenVersionIsRejected() {
        String higherTvJwt = JwtUtil.sign(101L, "userA", "USER", 999999, SECRET, 3600L);
        GatewayFilterChain chain = mock(GatewayFilterChain.class);
        MockServerWebExchange ex = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/interaction/dm/conversations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + higherTvJwt)
                        .build());
        filter.filter(ex, chain).block();
        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verifyNoInteractions(chain);
    }

    @Test
    void wsRejectsBearerWithoutTicketNonEmptyQueryPathVariantsAndWildcardUpgrade() {
        GatewayFilterChain chain = mock(GatewayFilterChain.class);

        // Bearer 代替票据
        MockServerWebExchange bearerOnly = MockServerWebExchange.from(
                wsReq("/api/v1/interaction/dm/ws", null)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt).build());
        filter.filter(bearerOnly, chain).block();
        assertThat(bearerOnly.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // 非空 query
        MockServerWebExchange withQuery = MockServerWebExchange.from(
                wsReq("/api/v1/interaction/dm/ws?token=leak", "dm.v1, ticket.tok1").build());
        filter.filter(withQuery, chain).block();
        assertThat(withQuery.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // 尾斜杠 /ws/
        MockServerWebExchange trailingSlash = MockServerWebExchange.from(
                wsReq("/api/v1/interaction/dm/ws/", "dm.v1, ticket.tok1").build());
        filter.filter(trailingSlash, chain).block();
        assertThat(trailingSlash.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // /ws/extra
        MockServerWebExchange extraPath = MockServerWebExchange.from(
                wsReq("/api/v1/interaction/dm/ws/extra", "dm.v1, ticket.tok1").build());
        filter.filter(extraPath, chain).block();
        assertThat(extraPath.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // 其他路径携带 Upgrade（通配路由隧道绕过）
        MockServerWebExchange wildcardUpgrade = MockServerWebExchange.from(
                wsReq("/api/v1/interaction/report", "dm.v1, ticket.tok1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt).build());
        filter.filter(wildcardUpgrade, chain).block();
        assertThat(wildcardUpgrade.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        verifyNoInteractions(chain);
    }

    @Test
    void wsRejectsReplayAndBannedAfterTicketIssue() {
        GatewayFilterChain chain = mock(GatewayFilterChain.class);

        when(ticketService.consume(eq("replayed"), anyString(), any()))
                .thenReturn(Mono.just(new DmWsTicketService.ConsumeResult(false, true, false, false, null)));
        MockServerWebExchange replayEx = MockServerWebExchange.from(
                wsReq("/api/v1/interaction/dm/ws", "dm.v1, ticket.replayed").build());
        filter.filter(replayEx, chain).block();
        assertThat(replayEx.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        long expMs = Instant.now().plusSeconds(300).toEpochMilli();
        when(ticketService.consume(eq("bannedTok"), anyString(), any()))
                .thenReturn(Mono.just(new DmWsTicketService.ConsumeResult(
                        true, false, false, false,
                        new DmWsTicketService.TicketIdentity(101L, "userA", "USER", 1, expMs))));
        when(valueOps.get(AuthCacheKeys.USER_AUTH_STATE_PREFIX + "101"))
                .thenReturn(Mono.just("BANNED|USER|1|spam"));
        MockServerWebExchange bannedEx = MockServerWebExchange.from(
                wsReq("/api/v1/interaction/dm/ws", "dm.v1, ticket.bannedTok").build());
        filter.filter(bannedEx, chain).block();
        assertThat(bannedEx.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        verifyNoInteractions(chain);
    }

    private MockServerHttpRequest.BaseBuilder<?> wsReq(String uri, String protocols) {
        MockServerHttpRequest.BaseBuilder<?> b = MockServerHttpRequest.get(uri)
                .header(HttpHeaders.UPGRADE, "websocket")
                .header(HttpHeaders.CONNECTION, "Upgrade")
                .header("Sec-WebSocket-Key", "dGhlIHNhbXBsZSBub25jZQ==")
                .header("Sec-WebSocket-Version", "13")
                .header("Origin", "http://localhost:5173");
        if (protocols != null) {
            b.header("Sec-WebSocket-Protocol", protocols);
        }
        return b;
    }

    @Test
    void ambiguousEncodedDmPathClassifiedAsWsRelated() {
        assertThat(AuthGlobalFilter.isDmWsRelatedPath("/api/v1/interaction/dm/%77s", "/api/v1/interaction/dm/ws")).isTrue();
        assertThat(AuthGlobalFilter.isDmWsRelatedPath("/api/v1/interaction/dm//ws", "/api/v1/interaction/dm/ws")).isTrue();
        assertThat(AuthGlobalFilter.isDmWsRelatedPath("/api/v1/interaction/dm/ws-ticket/", "/api/v1/interaction/dm/ws-ticket/")).isTrue();
        assertThat(AuthGlobalFilter.isDmWsRelatedPath("/api/v1/interaction/dm/conversations", "/api/v1/interaction/dm/conversations")).isFalse();
        verify(ticketService, org.mockito.Mockito.never()).consume(anyString(), anyString(), any());
    }

    @Test
    void wsTicketReturns401WhenJwtExpiringAnd503WhenRedisUnavailable() {
        GatewayFilterChain chain = mock(GatewayFilterChain.class);

        when(ticketService.issue(any(), eq("http://localhost:5173"), any()))
                .thenReturn(Mono.just(new DmWsTicketService.IssueResult(
                        false, true, null, null, "登录即将过期，请重新登录")));
        MockServerWebExchange expiredEx = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/interaction/dm/ws-ticket")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt)
                        .header("Origin", "http://localhost:5173").build());
        filter.filter(expiredEx, chain).block();
        assertThat(expiredEx.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(expiredEx.getResponse().getBodyAsString().block()).contains("40101");

        when(ticketService.issue(any(), eq("http://localhost:5173"), any()))
                .thenReturn(Mono.just(new DmWsTicketService.IssueResult(
                        false, false, null, null, "票据签发失败，请稍后重试")));
        MockServerWebExchange redisDownEx = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/interaction/dm/ws-ticket")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt)
                        .header("Origin", "http://localhost:5173").build());
        filter.filter(redisDownEx, chain).block();
        assertThat(redisDownEx.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(redisDownEx.getResponse().getBodyAsString().block()).contains("50001");

        verifyNoInteractions(chain);
    }

    @Test
    void hostHeaderBracketsBareIpv6LiteralsAndPreservesPort() {
        HttpHeaders ipv6Bare = new HttpHeaders();
        ipv6Bare.setHost(java.net.InetSocketAddress.createUnresolved("::1", 8080));
        assertThat(AuthGlobalFilter.hostHeader(ipv6Bare)).isEqualTo("[::1]:8080");

        HttpHeaders ipv6Bracketed = new HttpHeaders();
        ipv6Bracketed.setHost(java.net.InetSocketAddress.createUnresolved("[::1]", 8080));
        assertThat(AuthGlobalFilter.hostHeader(ipv6Bracketed)).isEqualTo("[::1]:8080");

        HttpHeaders ipv4 = new HttpHeaders();
        ipv4.setHost(java.net.InetSocketAddress.createUnresolved("localhost", 8080));
        assertThat(AuthGlobalFilter.hostHeader(ipv4)).isEqualTo("localhost:8080");
    }
}
