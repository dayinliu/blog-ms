package com.blog.interaction.dm.ws;

import com.blog.interaction.dm.service.DmOutboxService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;
import org.springframework.web.socket.server.support.DefaultHandshakeHandler;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 私信 WebSocket 与跨实例 Redis Pub/Sub 订阅配置（DM v1.0 §7.1/§7.5/§7.8）。
 * 注册精确路径 {@code /api/v1/interaction/dm/ws}，仅协商 {@code dm.v1} 子协议。
 */
@Slf4j
@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class DmWebSocketConfig implements WebSocketConfigurer {

    public static final String WS_PATH = "/api/v1/interaction/dm/ws";

    private final DmWebSocketHandler webSocketHandler;
    private final DmWsHandshakeInterceptor handshakeInterceptor;
    private final DmWsSessionRegistry sessionRegistry;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        DefaultHandshakeHandler handshakeHandler = new DefaultHandshakeHandler() {
            @Override
            protected String selectProtocol(List<String> requestedProtocols, WebSocketHandler handler) {
                if (requestedProtocols != null && requestedProtocols.contains(DmWsHandshakeInterceptor.SUBPROTOCOL_DM_V1)) {
                    return DmWsHandshakeInterceptor.SUBPROTOCOL_DM_V1;
                }
                return null;
            }
        };
        registry.addHandler(webSocketHandler, WS_PATH)
                .addInterceptors(handshakeInterceptor)
                .setHandshakeHandler(handshakeHandler)
                // Origin 已由 Gateway 统一校验；下游握手拦截器强制校验 X-Internal-Service-Token
                .setAllowedOriginPatterns("*");
    }

    /** 容器级缓冲区硬上限（SEC-M02）：收紧为 4096 字节。 */
    @Bean
    public ServletServerContainerFactoryBean createWebSocketContainer() {
        ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean();
        container.setMaxTextMessageBufferSize(4096);
        container.setMaxBinaryMessageBufferSize(4096);
        return container;
    }

    /** 跨实例广播监听：每个实例仅向本机对应用户的连接推送（推送前强复核权威账号态）。 */
    @Bean
    public RedisMessageListenerContainer dmRedisListenerContainer(RedisConnectionFactory connectionFactory) {
        ObjectMapper mapper = new ObjectMapper();
        MessageListener listener = (Message message, byte[] pattern) -> {
            try {
                String json = new String(message.getBody(), StandardCharsets.UTF_8);
                DmWsEvent event = mapper.readValue(json, DmWsEvent.class);
                if (event == null || event.getRecipientId() == null) {
                    return;
                }
                long recipientId = Long.parseLong(event.getRecipientId());
                sessionRegistry.pushToUser(recipientId, event);
            } catch (Exception e) {
                log.warn("DM Redis Pub/Sub 消息处理异常: {}", e.getMessage());
            }
        };
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(listener, new ChannelTopic(DmOutboxService.CHANNEL));
        return container;
    }
}
