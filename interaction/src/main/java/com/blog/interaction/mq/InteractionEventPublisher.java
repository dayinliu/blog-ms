package com.blog.interaction.mq;

import com.blog.common.core.MonotonicVersion;
import com.blog.contract.event.InteractionEvent;
import com.blog.contract.event.ReportEvent;
import com.blog.interaction.config.RabbitMqConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/**
 * 互动/举报事件生产者（契约 v2.0）：exchange = blog.topic。
 * routing key：interaction.liked / interaction.unliked / interaction.favorited /
 * interaction.unfavorited / interaction.followed / interaction.unfollowed / report.handled。
 *
 * <p>发送失败仅记录告警，不向上抛错——事件通知属旁路，已落库数据不因 MQ 故障回滚。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InteractionEventPublisher {

    private final RabbitTemplate rabbitTemplate;

    public void publish(InteractionEvent event) {
        if (event == null || event.getAction() == null) {
            log.warn("InteractionEvent 缺少 action，丢弃");
            return;
        }
        if (event.getEventVersion() == null) {
            event.setEventVersion(MonotonicVersion.next());
        }
        String routingKey = switch (event.getAction()) {
            case LIKED -> RabbitMqConfig.RK_LIKED;
            case UNLIKED -> RabbitMqConfig.RK_UNLIKED;
            case FAVORITED -> RabbitMqConfig.RK_FAVORITED;
            case UNFAVORITED -> RabbitMqConfig.RK_UNFAVORITED;
            case FOLLOWED -> RabbitMqConfig.RK_FOLLOWED;
            case UNFOLLOWED -> RabbitMqConfig.RK_UNFOLLOWED;
        };
        sendQuietly(routingKey, event);
    }

    /** 举报处置结果：routing key = report.handled。 */
    public void publishHandled(ReportEvent event) {
        sendQuietly(RabbitMqConfig.RK_REPORT_HANDLED, event);
    }

    private void sendQuietly(String routingKey, Object event) {
        try {
            rabbitTemplate.convertAndSend(RabbitMqConfig.TOPIC_EXCHANGE, routingKey, event);
        } catch (Exception e) {
            log.warn("MQ 发送失败（数据已落库不回滚）: routingKey={}, error={}", routingKey, e.getMessage());
        }
    }
}
