package com.blog.interaction.dm.ws;

import com.blog.interaction.dm.dto.DmTimes;
import com.blog.interaction.dm.service.DmOutboxService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 私信 WS 会话注册表（DM v1.0 §7.6/§7.8）：
 * <ul>
 *   <li>多标签多连接管理，默认每用户最多 5 条并发连接（可配置）；</li>
 *   <li>每次业务推送前执行 {@link DmWsAuthRevalidator} 权威复核，失配或双源不可达立即停推断连；</li>
 *   <li>≤30 秒周期复核 + JWT 到期强断 + 60 秒心跳超时断连；</li>
 *   <li>推送仅发往本机对应用户连接，绝不跨用户广播或泄露正文。</li>
 * </ul>
 */
@Slf4j
@Component
public class DmWsSessionRegistry {

    public static final String ATTR_IDENTITY = "dm.ws.identity";
    static final long HEARTBEAT_TIMEOUT_MS = 60_000L;
    static final long INBOUND_RATE_WINDOW_MS = 10_000L;
    static final int MAX_INBOUND_FRAMES_PER_WINDOW = 20;

    private final DmWsAuthRevalidator authRevalidator;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final int maxConnectionsPerUser;

    private final Map<Long, CopyOnWriteArrayList<ManagedSession>> sessionsByUser = new ConcurrentHashMap<>();

    public DmWsSessionRegistry(DmWsAuthRevalidator authRevalidator,
                               @Value("${dm.ws.max-connections-per-user:5}") int maxConnectionsPerUser) {
        this.authRevalidator = authRevalidator;
        this.maxConnectionsPerUser = Math.max(1, maxConnectionsPerUser);
    }

    public static final class ManagedSession {
        final WebSocketSession session;
        final DmWsAuthRevalidator.SessionIdentity identity;
        volatile long lastActiveMs;
        private final Deque<Long> inboundTimestamps = new ArrayDeque<>();

        ManagedSession(WebSocketSession session, DmWsAuthRevalidator.SessionIdentity identity, long nowMs) {
            this.session = session;
            this.identity = identity;
            this.lastActiveMs = nowMs;
        }

        /** 滑动窗口入站帧速率限制（10 秒最多 20 帧）。 */
        synchronized boolean allowInboundFrame(long nowMs) {
            long cutoff = nowMs - INBOUND_RATE_WINDOW_MS;
            while (!inboundTimestamps.isEmpty() && inboundTimestamps.peekFirst() <= cutoff) {
                inboundTimestamps.pollFirst();
            }
            if (inboundTimestamps.size() >= MAX_INBOUND_FRAMES_PER_WINDOW) {
                return false;
            }
            inboundTimestamps.addLast(nowMs);
            return true;
        }
    }

    /** 校验指定会话当前入站帧是否未超速率限制。 */
    public boolean tryAcquireInboundFrame(WebSocketSession session) {
        Object attr = session.getAttributes().get(ATTR_IDENTITY);
        if (!(attr instanceof DmWsAuthRevalidator.SessionIdentity id)) {
            return false;
        }
        CopyOnWriteArrayList<ManagedSession> list = sessionsByUser.get(id.uid());
        if (list == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        for (ManagedSession ms : list) {
            if (ms.session.getId().equals(session.getId())) {
                return ms.allowInboundFrame(now);
            }
        }
        return false;
    }

    /**
     * 注册连接；超过每用户并发上限返回 false（调用方关闭新连接，不影响既有连接）。
     * P1-12：全程置于 {@code sessionsByUser.compute(uid, ...)} 原子段内，
     * 消除「取列表引用 → 注销方删空桶 → 注册方写入脱离 map 的旧列表」脱链竞态。
     */
    public boolean register(WebSocketSession session, DmWsAuthRevalidator.SessionIdentity identity) {
        long now = System.currentTimeMillis();
        boolean[] accepted = {false};
        sessionsByUser.compute(identity.uid(), (uid, existing) -> {
            CopyOnWriteArrayList<ManagedSession> list =
                    existing == null ? new CopyOnWriteArrayList<>() : existing;
            list.removeIf(ms -> !ms.session.isOpen());
            if (list.size() >= maxConnectionsPerUser) {
                accepted[0] = false;
                return list;
            }
            list.add(new ManagedSession(session, identity, now));
            accepted[0] = true;
            return list;
        });
        return accepted[0];
    }

    /** 注销连接并清理空用户槽位（compute 原子段内完成移除与删桶，P1-12）。 */
    public void unregister(WebSocketSession session) {
        Object attr = session.getAttributes().get(ATTR_IDENTITY);
        if (!(attr instanceof DmWsAuthRevalidator.SessionIdentity id)) {
            return;
        }
        sessionsByUser.computeIfPresent(id.uid(), (uid, list) -> {
            list.removeIf(ms -> ms.session.getId().equals(session.getId()) || !ms.session.isOpen());
            // 返回 null 即原子移除空桶，杜绝并发 register 拿到被摘除的旧列表引用
            return list.isEmpty() ? null : list;
        });
    }

    /** 更新心跳活跃时间。 */
    public void touch(WebSocketSession session) {
        Object attr = session.getAttributes().get(ATTR_IDENTITY);
        if (!(attr instanceof DmWsAuthRevalidator.SessionIdentity id)) {
            return;
        }
        CopyOnWriteArrayList<ManagedSession> list = sessionsByUser.get(id.uid());
        if (list == null) {
            return;
        }
        long now = System.currentTimeMillis();
        for (ManagedSession ms : list) {
            if (ms.session.getId().equals(session.getId())) {
                ms.lastActiveMs = now;
                return;
            }
        }
    }

    /**
     * 推送单个事件至本机指定用户的全部有效连接：每次业务推送前必做权威态复核，
     * 复核失败立即发送安全允许的 SESSION_REVOKED 并关闭该连接，绝不投递业务事件。
     */
    public void pushToUser(long uid, DmWsEvent event) {
        CopyOnWriteArrayList<ManagedSession> list = sessionsByUser.get(uid);
        if (list == null || list.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        String payload;
        try {
            payload = objectMapper.writeValueAsString(event.toClientFrame());
        } catch (Exception e) {
            return;
        }
        for (ManagedSession ms : List.copyOf(list)) {
            if (!ms.session.isOpen()) {
                unregister(ms.session);
                continue;
            }
            DmWsAuthRevalidator.Status status = authRevalidator.revalidate(ms.identity, now);
            if (status != DmWsAuthRevalidator.Status.OK) {
                revokeAndClose(ms, status);
                continue;
            }
            sendTextSafe(ms.session, payload);
        }
    }

    /** 周期复核（≤30 秒）与心跳超时扫描。 */
    @Scheduled(fixedDelayString = "${dm.ws.revalidate-interval-ms:25000}")
    public void revalidateAll() {
        long now = System.currentTimeMillis();
        for (CopyOnWriteArrayList<ManagedSession> list : List.copyOf(sessionsByUser.values())) {
            for (ManagedSession ms : List.copyOf(list)) {
                if (!ms.session.isOpen()) {
                    unregister(ms.session);
                    continue;
                }
                if (now - ms.lastActiveMs > HEARTBEAT_TIMEOUT_MS) {
                    closeQuietly(ms.session, CloseStatus.SESSION_NOT_RELIABLE);
                    unregister(ms.session);
                    continue;
                }
                DmWsAuthRevalidator.Status status = authRevalidator.revalidate(ms.identity, now);
                if (status != DmWsAuthRevalidator.Status.OK) {
                    revokeAndClose(ms, status);
                }
            }
        }
    }

    private void revokeAndClose(ManagedSession ms, DmWsAuthRevalidator.Status reason) {
        try {
            DmWsEvent revoked = new DmWsEvent(1, UUID.randomUUID().toString(),
                    DmOutboxService.SESSION_REVOKED, null, null, null, DmTimes.nowOffsetString());
            sendTextSafe(ms.session, objectMapper.writeValueAsString(revoked));
        } catch (Exception ignored) {
            // 关闭优先
        }
        CloseStatus closeStatus = reason == DmWsAuthRevalidator.Status.BANNED
                ? CloseStatus.POLICY_VIOLATION
                : new CloseStatus(4401, "AUTH_REVOKED");
        closeQuietly(ms.session, closeStatus);
        unregister(ms.session);
    }

    /** 单会话发送序列化（Spring WebSocketSession 非线程安全）。 */
    public void sendTextSafe(WebSocketSession session, String json) {
        try {
            synchronized (session) {
                if (session.isOpen()) {
                    session.sendMessage(new TextMessage(json));
                }
            }
        } catch (IOException e) {
            log.debug("DM WS 发送失败 sessionId={}", session.getId());
            closeQuietly(session, CloseStatus.SESSION_NOT_RELIABLE);
            unregister(session);
        }
    }

    public int activeConnectionCount(long uid) {
        CopyOnWriteArrayList<ManagedSession> list = sessionsByUser.get(uid);
        return list == null ? 0 : list.size();
    }

    private static void closeQuietly(WebSocketSession session, CloseStatus status) {
        try {
            if (session.isOpen()) {
                session.close(status);
            }
        } catch (IOException ignored) {
            // ignore
        }
    }
}
