package com.blog.gateway.dm;

import com.blog.common.core.JwtUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** DM WS 票据签发、6 字段内容、碰撞重试、GETDEL 单次消费与 Origin 校验单测。 */
class DmWsTicketServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @SuppressWarnings("unchecked")
    private DmWsTicketService serviceWith(ReactiveStringRedisTemplate redis, String allowedOrigins) {
        ObjectProvider<ReactiveStringRedisTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(redis);
        return new DmWsTicketService(provider, allowedOrigins);
    }

    @Test
    @SuppressWarnings("unchecked")
    void issueStoresSixFieldsWithSha256KeyAndMinTtl() throws Exception {
        ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
        ReactiveValueOperations<String, String> ops = mock(ReactiveValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        AtomicReference<String> storedKey = new AtomicReference<>();
        AtomicReference<String> storedValue = new AtomicReference<>();
        AtomicReference<Duration> storedTtl = new AtomicReference<>();
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenAnswer(inv -> {
            storedKey.set(inv.getArgument(0));
            storedValue.set(inv.getArgument(1));
            storedTtl.set(inv.getArgument(2));
            return Mono.just(true);
        });

        DmWsTicketService svc = serviceWith(redis, "http://localhost:5173");
        Instant now = Instant.parse("2026-12-30T05:00:00Z");
        JwtUtil.JwtPayload payload = new JwtUtil.JwtPayload(
                101L, "userA", "USER", 7, null, Date.from(now.plusSeconds(12)));

        DmWsTicketService.IssueResult res = svc.issue(payload, "http://localhost:5173", now).block();

        assertThat(res).isNotNull();
        assertThat(res.ok()).isTrue();
        assertThat(res.ticket()).isNotBlank();
        assertThat(storedKey.get()).isEqualTo("dm:ws:ticket:" + DmWsTicketService.sha256Hex(res.ticket()));
        assertThat(storedTtl.get()).isEqualTo(Duration.ofSeconds(12));
        JsonNode json = mapper.readTree(storedValue.get());
        assertThat(json.path("uid").asText()).isEqualTo("101");
        assertThat(json.path("username").asText()).isEqualTo("userA");
        assertThat(json.path("role").asText()).isEqualTo("USER");
        assertThat(json.path("tokenVersion").asInt()).isEqualTo(7);
        assertThat(json.path("jwtExpiresAtMs").asLong()).isEqualTo(now.plusSeconds(12).toEpochMilli());
        assertThat(json.path("origin").asText()).isEqualTo("http://localhost:5173");
    }

    @Test
    @SuppressWarnings("unchecked")
    void issueRetriesOnCollisionAndReturnsActualRetryTicket() {
        ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
        ReactiveValueOperations<String, String> ops = mock(ReactiveValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        AtomicReference<String> secondKey = new AtomicReference<>();
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenReturn(Mono.just(false))
                .thenAnswer(inv -> {
                    secondKey.set(inv.getArgument(0));
                    return Mono.just(true);
                });

        DmWsTicketService svc = serviceWith(redis, "http://localhost:5173");
        Instant now = Instant.parse("2026-12-30T05:00:00Z");
        JwtUtil.JwtPayload payload = new JwtUtil.JwtPayload(
                101L, "userA", "USER", 1, null, Date.from(now.plusSeconds(300)));

        DmWsTicketService.IssueResult res = svc.issue(payload, "http://localhost:5173", now).block();
        assertThat(res).isNotNull();
        assertThat(res.ok()).isTrue();
        assertThat(secondKey.get()).isEqualTo("dm:ws:ticket:" + DmWsTicketService.sha256Hex(res.ticket()));
    }

    @Test
    @SuppressWarnings("unchecked")
    void consumeEnforcesSingleUseOriginMatchAndJwtExpiry() {
        ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
        ReactiveValueOperations<String, String> ops = mock(ReactiveValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        Instant now = Instant.parse("2026-12-30T05:00:00Z");
        long expMs = now.plusSeconds(60).toEpochMilli();
        String ticket = "abc123ticket";
        String key = DmWsTicketService.TICKET_KEY_PREFIX + DmWsTicketService.sha256Hex(ticket);
        String json = "{\"uid\":\"101\",\"username\":\"userA\",\"role\":\"USER\",\"tokenVersion\":3,"
                + "\"jwtExpiresAtMs\":" + expMs + ",\"origin\":\"http://localhost:5173\"}";
        when(ops.getAndDelete(eq(key))).thenReturn(Mono.just(json)).thenReturn(Mono.empty());

        DmWsTicketService svc = serviceWith(redis, "http://localhost:5173,http://other:5173");

        DmWsTicketService.ConsumeResult first = svc.consume(ticket, "http://localhost:5173", now).block();
        assertThat(first).isNotNull();
        assertThat(first.ok()).isTrue();
        assertThat(first.identity().uid()).isEqualTo(101L);
        assertThat(first.identity().tokenVersion()).isEqualTo(3);

        // 重放
        DmWsTicketService.ConsumeResult second = svc.consume(ticket, "http://localhost:5173", now).block();
        assertThat(second).isNotNull();
        assertThat(second.replay()).isTrue();

        // Origin 不一致
        when(ops.getAndDelete(eq(key))).thenReturn(Mono.just(json));
        DmWsTicketService.ConsumeResult mismatch = svc.consume(ticket, "http://other:5173", now).block();
        assertThat(mismatch).isNotNull();
        assertThat(mismatch.forbidden()).isTrue();

        // JWT 到期
        when(ops.getAndDelete(eq(key))).thenReturn(Mono.just(json));
        DmWsTicketService.ConsumeResult expired = svc.consume(ticket, "http://localhost:5173", now.plusSeconds(61)).block();
        assertThat(expired).isNotNull();
        assertThat(expired.replay()).isTrue();

        // Redis 异常 fail-closed
        when(ops.getAndDelete(eq(key))).thenReturn(Mono.error(new RuntimeException("redis down")));
        DmWsTicketService.ConsumeResult unavailable = svc.consume(ticket, "http://localhost:5173", now).block();
        assertThat(unavailable).isNotNull();
        assertThat(unavailable.unavailable()).isTrue();
    }

    @Test
    void originValidationHandlesSameOriginAllowedListAndMalformedValues() {
        DmWsTicketService svc = serviceWith(null, "http://localhost:5173, http://127.0.0.1:5173");
        // 白名单精确命中
        assertThat(svc.isOriginAllowed("http://localhost:5173", "http", "gateway.local")).isTrue();
        // 受信任 Host（默认 localhost/127.0.0.1/[::1]）允许同源推导
        assertThat(svc.isOriginAllowed("http://localhost:8080", "http", "localhost:8080")).isTrue();
        assertThat(svc.isOriginAllowed("http://127.0.0.1:8080", "http", "127.0.0.1:8080")).isTrue();
        // SEC-B02：伪造 Host: evil.example + Origin: http://evil.example 必须拒绝
        assertThat(svc.isOriginAllowed("http://evil.example", "http", "evil.example")).isFalse();
        assertThat(svc.isOriginAllowed("http://example.org:8443", "http", "example.org:8443")).isFalse();
        assertThat(svc.isOriginAllowed("http://evil.example", "http", "example.org:8443")).isFalse();
        // 拒绝带 "/" 路径的非法 Origin
        assertThat(svc.isOriginAllowed("http://localhost:5173/", "http", "localhost:5173")).isFalse();
        assertThat(svc.isOriginAllowed("null", "http", "localhost:5173")).isFalse();
        assertThat(svc.isOriginAllowed("http://localhost:5173/path", "http", "localhost:5173")).isFalse();
        assertThat(svc.isOriginAllowed("http://user@localhost:5173", "http", "localhost:5173")).isFalse();
        assertThat(svc.isOriginAllowed("ftp://localhost:5173", "ftp", "localhost:5173")).isFalse();
        assertThat(svc.isOriginAllowed(null, "http", "localhost:5173")).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void issueRejectsJwtWithLessThanOneSecondRemaining() {
        ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
        ReactiveValueOperations<String, String> ops = mock(ReactiveValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        DmWsTicketService svc = serviceWith(redis, "http://localhost:5173");
        Instant now = Instant.parse("2026-12-30T05:00:00Z");

        JwtUtil.JwtPayload expiringSoon = new JwtUtil.JwtPayload(
                101L, "userA", "USER", 1, null, Date.from(now.plusMillis(900)));
        DmWsTicketService.IssueResult soonRes = svc.issue(expiringSoon, "http://localhost:5173", now).block();
        assertThat(soonRes.ok()).isFalse();
        assertThat(soonRes.expired()).isTrue();

        JwtUtil.JwtPayload expired = new JwtUtil.JwtPayload(
                101L, "userA", "USER", 1, null, Date.from(now.minusSeconds(1)));
        DmWsTicketService.IssueResult expiredRes = svc.issue(expired, "http://localhost:5173", now).block();
        assertThat(expiredRes.ok()).isFalse();
        assertThat(expiredRes.expired()).isTrue();
    }

    @Test
    void redisUnavailableReturnsFailureOnIssueAndConsume() {
        DmWsTicketService svc = serviceWith(null, "http://localhost:5173");
        JwtUtil.JwtPayload payload = new JwtUtil.JwtPayload(1L, "u", "USER", 1, null,
                Date.from(Instant.now().plusSeconds(60)));
        DmWsTicketService.IssueResult res = svc.issue(payload, "http://localhost:5173", Instant.now()).block();
        assertThat(res.ok()).isFalse();
        assertThat(res.expired()).isFalse();
        assertThat(svc.consume("t", "http://localhost:5173", Instant.now()).block().unavailable()).isTrue();
    }
}
