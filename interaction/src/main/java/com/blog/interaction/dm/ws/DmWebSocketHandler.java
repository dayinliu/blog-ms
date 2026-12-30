package com.blog.interaction.dm.ws;

import com.blog.interaction.dm.dto.DmTimes;
import com.blog.interaction.dm.service.DmOutboxService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * 私信 WS 处理器（DM v1.0 §7.7/§7.8）：
 * <ul>
 *   <li>仅承担通知与心跳（PING/PONG）；</li>
 *   <li>严禁代发消息、订阅他人会话、撤回或举报等业务帧，遇违规帧立即关闭当前连接而不影响其他连接；</li>
 *   <li>限制入站业务帧大小（默认 4 KiB），超限关闭违规连接。</li>
 * </ul>
 */
@Slf4j
@Component
public class DmWebSocketHandler extends TextWebSocketHandler {

    private final DmWsSessionRegistry registry;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final int maxInboundFrameBytes;

    public DmWebSocketHandler(DmWsSessionRegistry registry,
                              @Value("${dm.ws.max-inbound-frame-bytes:4096}") int maxInboundFrameBytes) {
        this.registry = registry;
        this.maxInboundFrameBytes = Math.max(64, maxInboundFrameBytes);
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        Object attr = session.getAttributes().get(DmWsSessionRegistry.ATTR_IDENTITY);
        if (!(attr instanceof DmWsAuthRevalidator.SessionIdentity id)) {
            session.close(new CloseStatus(4401, "UNAUTHORIZED"));
            return;
        }
        if (!registry.register(session, id)) {
            session.close(CloseStatus.POLICY_VIOLATION);
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        String payload = message.getPayload();
        if (payload == null || payload.getBytes(StandardCharsets.UTF_8).length > maxInboundFrameBytes) {
            closePolicy(session);
            return;
        }
        if (!registry.tryAcquireInboundFrame(session)) {
            log.warn("DM WS 入站帧超频断连 sessionId={}", session.getId());
            closePolicy(session);
            return;
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(payload);
        } catch (Exception e) {
            closePolicy(session);
            return;
        }
        String type = root == null ? "" : root.path("type").asText("");
        if (!DmOutboxService.PING.equals(type)) {
            // 拒绝任何非心跳帧（代发、订阅他人、撤回、举报等业务命令一律关闭违规连接）
            log.warn("DM WS 拒绝非法入站帧 sessionId={}", session.getId());
            closePolicy(session);
            return;
        }
        registry.touch(session);
        DmWsEvent pong = new DmWsEvent(1, UUID.randomUUID().toString(),
                DmOutboxService.PONG, null, null, null, DmTimes.nowOffsetString());
        registry.sendTextSafe(session, objectMapper.writeValueAsString(pong));
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        registry.unregister(session);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        registry.unregister(session);
    }

    private static void closePolicy(WebSocketSession session) {
        try {
            if (session.isOpen()) {
                session.close(CloseStatus.POLICY_VIOLATION);
            }
        } catch (IOException ignored) {
            // ignore
        }
    }
}
