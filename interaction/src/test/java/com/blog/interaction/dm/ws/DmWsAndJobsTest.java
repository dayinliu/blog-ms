package com.blog.interaction.dm.ws;

import com.blog.common.core.AuthCacheKeys;
import com.blog.common.core.AuthHeaders;
import com.blog.common.core.Result;
import com.blog.contract.dto.UserAuthStateDTO;
import com.blog.contract.feign.MediaPrivateClient;
import com.blog.contract.feign.UserAuthClient;
import com.blog.interaction.dm.entity.DmMedia;
import com.blog.interaction.dm.entity.DmOutbox;
import com.blog.interaction.dm.job.DmMediaCleanupJob;
import com.blog.interaction.dm.job.DmOutboxRelayJob;
import com.blog.interaction.dm.mapper.DmMediaMapper;
import com.blog.interaction.dm.mapper.DmOutboxMapper;
import com.blog.interaction.dm.service.DmOutboxService;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** WS 握手、持续复核、帧校验、连接上限、outbox 中继与过期媒体清理单测。 */
class DmWsAndJobsTest {

    @Test
    @SuppressWarnings("unchecked")
    void authRevalidatorCoversCacheFallbackExpiryAndFailClosed() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        UserAuthClient authClient = mock(UserAuthClient.class);
        DmWsAuthRevalidator revalidator = new DmWsAuthRevalidator(redis, authClient);

        long now = 1_000_000L;
        DmWsAuthRevalidator.SessionIdentity id =
                new DmWsAuthRevalidator.SessionIdentity(101L, "userA", "USER", 2, now + 60_000);

        // JWT 到期
        assertThat(revalidator.revalidate(id, now + 60_000)).isEqualTo(DmWsAuthRevalidator.Status.EXPIRED);

        // 缓存正常
        when(ops.get(AuthCacheKeys.USER_AUTH_STATE_PREFIX + 101L)).thenReturn("ACTIVE|USER|2|");
        assertThat(revalidator.revalidate(id, now)).isEqualTo(DmWsAuthRevalidator.Status.OK);

        // 缓存封禁
        when(ops.get(AuthCacheKeys.USER_AUTH_STATE_PREFIX + 101L)).thenReturn("BANNED|USER|2|abuse");
        assertThat(revalidator.revalidate(id, now)).isEqualTo(DmWsAuthRevalidator.Status.BANNED);

        // tokenVersion 变化（更大与更小均必须拒绝）
        when(ops.get(AuthCacheKeys.USER_AUTH_STATE_PREFIX + 101L)).thenReturn("ACTIVE|USER|3|");
        assertThat(revalidator.revalidate(id, now)).isEqualTo(DmWsAuthRevalidator.Status.REVOKED);
        DmWsAuthRevalidator.SessionIdentity higherTv =
                new DmWsAuthRevalidator.SessionIdentity(101L, "userA", "USER", 999999, now + 60_000);
        when(ops.get(AuthCacheKeys.USER_AUTH_STATE_PREFIX + 101L)).thenReturn("ACTIVE|USER|2|");
        assertThat(revalidator.revalidate(higherTv, now)).isEqualTo(DmWsAuthRevalidator.Status.REVOKED);

        // 损坏缓存 fail-closed
        when(ops.get(AuthCacheKeys.USER_AUTH_STATE_PREFIX + 101L)).thenReturn("GARBAGE");
        assertThat(revalidator.revalidate(id, now)).isEqualTo(DmWsAuthRevalidator.Status.UNAVAILABLE);

        // 缓存缺失 -> 回源正常
        when(ops.get(AuthCacheKeys.USER_AUTH_STATE_PREFIX + 101L)).thenReturn(null);
        UserAuthStateDTO okDto = new UserAuthStateDTO();
        okDto.setStatus("ACTIVE");
        okDto.setRole("USER");
        okDto.setTokenVersion(2);
        when(authClient.authState(101L)).thenReturn(Result.ok(okDto));
        assertThat(revalidator.revalidate(id, now)).isEqualTo(DmWsAuthRevalidator.Status.OK);

        // 回源失败 -> fail-closed
        when(authClient.authState(101L)).thenThrow(new RuntimeException("down"));
        assertThat(revalidator.revalidate(id, now)).isEqualTo(DmWsAuthRevalidator.Status.UNAVAILABLE);
    }

    @Test
    void handshakeInterceptorRequiresServiceTokenFiveHeadersAndOnlyDmV1() {
        String token = "internal-ws-test-token";
        DmWsHandshakeInterceptor interceptor = new DmWsHandshakeInterceptor(token);
        ServerHttpRequest req = mock(ServerHttpRequest.class);
        ServerHttpResponse resp = mock(ServerHttpResponse.class);
        HttpHeaders headers = new HttpHeaders();
        when(req.getHeaders()).thenReturn(headers);
        Map<String, Object> attrs = new HashMap<>();

        // 缺少或错误内部服务令牌 -> 403
        assertThat(interceptor.beforeHandshake(req, resp, null, attrs)).isFalse();
        verify(resp).setStatusCode(HttpStatus.FORBIDDEN);

        headers.set(DmWsHandshakeInterceptor.HEADER_INTERNAL_SERVICE_TOKEN, "wrong-token");
        assertThat(interceptor.beforeHandshake(req, resp, null, attrs)).isFalse();

        // 带合法内部服务令牌但缺身份头 -> 401
        headers.set(DmWsHandshakeInterceptor.HEADER_INTERNAL_SERVICE_TOKEN, token);
        assertThat(interceptor.beforeHandshake(req, resp, null, attrs)).isFalse();
        verify(resp).setStatusCode(HttpStatus.UNAUTHORIZED);

        // 含残留 ticket.* -> 400
        long exp = Instant.now().plusSeconds(300).toEpochMilli();
        headers.set(AuthHeaders.USER_ID, "101");
        headers.set(AuthHeaders.USERNAME, "userA");
        headers.set(AuthHeaders.USER_ROLE, "USER");
        headers.set(DmWsHandshakeInterceptor.HEADER_JWT_EXP_MS, String.valueOf(exp));
        headers.set(DmWsHandshakeInterceptor.HEADER_TOKEN_VERSION, "1");
        headers.set("Sec-WebSocket-Protocol", "dm.v1, ticket.should-not-arrive");
        assertThat(interceptor.beforeHandshake(req, resp, null, attrs)).isFalse();
        verify(resp).setStatusCode(HttpStatus.BAD_REQUEST);

        // 合法
        headers.set("Sec-WebSocket-Protocol", "dm.v1");
        assertThat(interceptor.beforeHandshake(req, resp, null, attrs)).isTrue();
        assertThat(attrs.get(DmWsSessionRegistry.ATTR_IDENTITY))
                .isInstanceOf(DmWsAuthRevalidator.SessionIdentity.class);

        // 配置令牌带首尾空白时自动 trim 对齐发送端
        DmWsHandshakeInterceptor trimmedInterceptor = new DmWsHandshakeInterceptor("  " + token + "\n");
        Map<String, Object> attrs2 = new HashMap<>();
        assertThat(trimmedInterceptor.beforeHandshake(req, resp, null, attrs2)).isTrue();
        assertThat(attrs2.get(DmWsSessionRegistry.ATTR_IDENTITY))
                .isInstanceOf(DmWsAuthRevalidator.SessionIdentity.class);
    }

    @Test
    void handlerAllowsPingRejectsBusinessCommandAndOversizedAndPrePushRevokes() throws Exception {
        DmWsAuthRevalidator revalidator = mock(DmWsAuthRevalidator.class);
        DmWsSessionRegistry registry = new DmWsSessionRegistry(revalidator, 2);
        DmWebSocketHandler handler = new DmWebSocketHandler(registry, 256);

        DmWsAuthRevalidator.SessionIdentity id =
                new DmWsAuthRevalidator.SessionIdentity(101L, "userA", "USER", 1,
                        System.currentTimeMillis() + 60_000);
        WebSocketSession s1 = mockSession("s1", id);
        WebSocketSession s2 = mockSession("s2", id);
        WebSocketSession s3 = mockSession("s3", id);

        handler.afterConnectionEstablished(s1);
        handler.afterConnectionEstablished(s2);
        assertThat(registry.activeConnectionCount(101L)).isEqualTo(2);
        // 超上限被关
        handler.afterConnectionEstablished(s3);
        verify(s3).close(CloseStatus.POLICY_VIOLATION);

        // PING -> PONG（occurredAt 统一 +08:00）
        handler.handleTextMessage(s1, new TextMessage("{\"type\":\"PING\"}"));
        org.mockito.ArgumentCaptor<TextMessage> pongCap = org.mockito.ArgumentCaptor.forClass(TextMessage.class);
        verify(s1).sendMessage(pongCap.capture());
        assertThat(pongCap.getValue().getPayload()).contains("+08:00");

        // 业务命令代发 -> 关闭 s2
        handler.handleTextMessage(s2, new TextMessage("{\"type\":\"SEND_MESSAGE\",\"to\":\"102\"}"));
        verify(s2).close(CloseStatus.POLICY_VIOLATION);

        // 推送前复核封禁 -> 立即阻断并关闭 s1
        when(revalidator.revalidate(eq(id), anyLong())).thenReturn(DmWsAuthRevalidator.Status.BANNED);
        DmWsEvent ev = new DmWsEvent(1, "evt-1", DmOutboxService.MESSAGE_CREATED, "501", "3001", "101", "2026-12-30T13:00:00+08:00");
        registry.pushToUser(101L, ev);
        verify(s1).close(CloseStatus.POLICY_VIOLATION);
    }

    @Test
    void inboundPingFloodDisconnectsWithPolicyViolation() throws Exception {
        DmWsAuthRevalidator revalidator = mock(DmWsAuthRevalidator.class);
        DmWsSessionRegistry registry = new DmWsSessionRegistry(revalidator, 5);
        DmWebSocketHandler handler = new DmWebSocketHandler(registry, 256);
        DmWsAuthRevalidator.SessionIdentity id =
                new DmWsAuthRevalidator.SessionIdentity(102L, "userB", "USER", 1,
                        System.currentTimeMillis() + 60_000);
        WebSocketSession s = mockSession("flood-1", id);
        handler.afterConnectionEstablished(s);

        for (int i = 0; i < DmWsSessionRegistry.MAX_INBOUND_FRAMES_PER_WINDOW; i++) {
            handler.handleTextMessage(s, new TextMessage("{\"type\":\"PING\"}"));
        }
        verify(s, never()).close(any(CloseStatus.class));

        // 第 21 帧超限 -> 1008 POLICY_VIOLATION 断连
        handler.handleTextMessage(s, new TextMessage("{\"type\":\"PING\"}"));
        verify(s).close(CloseStatus.POLICY_VIOLATION);
    }

    @Test
    void outboxRelayPublishesAndBacksOffOnFailure() {
        DmOutboxMapper outboxMapper = mock(DmOutboxMapper.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        DmOutboxRelayJob job = new DmOutboxRelayJob(outboxMapper, redis);

        DmOutbox row = new DmOutbox();
        row.setId(1L);
        row.setEventId("e1");
        row.setEventType(DmOutboxService.MESSAGE_CREATED);
        row.setConversationId(501L);
        row.setMessageId(3001L);
        row.setRecipientId(102L);
        row.setCreatedAt(LocalDateTime.of(2026, 12, 30, 13, 0, 0));
        row.setAttempts(0L);

        when(outboxMapper.claimLease(eq(1L), any(), any())).thenReturn(1);
        assertThat(job.relaySingle(row, LocalDateTime.now())).isTrue();
        verify(redis).convertAndSend(eq(DmOutboxService.CHANNEL), anyString());
        verify(outboxMapper).markPublished(eq(1L), any());

        // 发布失败 -> 退避重试
        when(redis.convertAndSend(eq(DmOutboxService.CHANNEL), anyString()))
                .thenThrow(new RuntimeException("pubsub down"));
        assertThat(job.relaySingle(row, LocalDateTime.now())).isFalse();
        verify(outboxMapper).markRetry(eq(1L), any());
    }

    @Test
    void mediaCleanupDeletesExpiredTempAndKeepsRowOnStorageFailure() {
        DmMediaMapper mediaMapper = mock(DmMediaMapper.class);
        MediaPrivateClient mediaClient = mock(MediaPrivateClient.class);
        PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
        when(tx.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        DmMediaCleanupJob job = new DmMediaCleanupJob(mediaMapper, mediaClient, tx);

        DmMedia expired = new DmMedia();
        expired.setId(9L);
        expired.setStatus("TEMP");
        expired.setObjectKey("dm/2026/12/exp.png");
        when(mediaMapper.lockIfExpiredTemp(9L)).thenReturn(expired);

        // 存储删除抛异常 -> 保留行
        when(mediaClient.delete("dm/2026/12/exp.png"))
                .thenThrow(new RuntimeException("minio err"))
                .thenReturn(Result.fail(50001, "delete failed"))
                .thenReturn(null)
                .thenReturn(Result.ok());
        assertThat(job.cleanupSingle(9L)).isFalse();
        // 存储返回 Result.fail(50001) -> 保留行（R1-02）
        assertThat(job.cleanupSingle(9L)).isFalse();
        // 存储返回 null -> 保留行（R1-02）
        assertThat(job.cleanupSingle(9L)).isFalse();
        verify(mediaMapper, never()).deleteIfStillExpiredTemp(9L);

        // 存储删除成功（code==0） -> 删除过期 TEMP 行
        when(mediaMapper.deleteIfStillExpiredTemp(9L)).thenReturn(1);
        assertThat(job.cleanupSingle(9L)).isTrue();
    }

    @Test
    void concurrentRegisterUnregister_keepsLiveSessionsAcquirableInRegistry() throws Exception {
        // P1-12：高频并发注册/注销交错后，存活连接必须仍挂在 sessionsByUser 上
        // （旧实现取列表引用与删空桶竞态会把连接孤立到 map 之外），tryAcquireInboundFrame 保持可用
        DmWsAuthRevalidator revalidator = mock(DmWsAuthRevalidator.class);
        DmWsSessionRegistry registry = new DmWsSessionRegistry(revalidator, 200);
        DmWsAuthRevalidator.SessionIdentity id =
                new DmWsAuthRevalidator.SessionIdentity(900L, "stormUser", "USER", 1,
                        System.currentTimeMillis() + 600_000);

        // 常驻连接：风暴结束后必须仍在注册表且能获取入站帧配额
        WebSocketSession anchor = mockSession("anchor", id);
        org.assertj.core.api.Assertions.assertThat(registry.register(anchor, id)).isTrue();

        int stormSessions = 64;
        int roundsPerSession = 200;
        java.util.List<WebSocketSession> storm = new java.util.ArrayList<>();
        for (int i = 0; i < stormSessions; i++) {
            storm.add(mockSession("storm-" + i, id));
        }
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.List<java.util.concurrent.Future<?>> workers = new java.util.ArrayList<>();
        for (WebSocketSession s : storm) {
            workers.add(pool.submit(() -> {
                start.await();
                for (int r = 0; r < roundsPerSession; r++) {
                    if (!registry.register(s, id)) {
                        throw new IllegalStateException("register 被拒绝（未超上限）sessionId=" + s.getId());
                    }
                    registry.unregister(s);
                }
                return null;
            }));
        }
        // 并发读者：模拟推送线程并发扫描注册表
        java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean(false);
        java.util.concurrent.Future<?> reader = pool.submit(() -> {
            start.await();
            while (!stop.get()) {
                registry.activeConnectionCount(900L);
            }
            return null;
        });

        start.countDown();
        for (java.util.concurrent.Future<?> f : workers) {
            f.get(60, java.util.concurrent.TimeUnit.SECONDS);
        }
        stop.set(true);
        reader.get(10, java.util.concurrent.TimeUnit.SECONDS);
        pool.shutdown();

        // 全部风暴会话均已注销，仅剩 anchor 一条存活连接
        org.assertj.core.api.Assertions.assertThat(registry.activeConnectionCount(900L)).isEqualTo(1);
        // anchor 从未被注销：必须仍可获取入站帧配额（未被孤立）
        org.assertj.core.api.Assertions.assertThat(registry.tryAcquireInboundFrame(anchor)).isTrue();
    }

    private static WebSocketSession mockSession(String id, DmWsAuthRevalidator.SessionIdentity identity) {
        WebSocketSession s = mock(WebSocketSession.class);
        when(s.getId()).thenReturn(id);
        when(s.isOpen()).thenReturn(true);
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(DmWsSessionRegistry.ATTR_IDENTITY, identity);
        when(s.getAttributes()).thenReturn(attrs);
        return s;
    }
}
