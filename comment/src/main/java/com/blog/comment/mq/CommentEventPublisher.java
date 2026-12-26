package com.blog.comment.mq;

import com.blog.comment.config.RabbitMqConfig;
import com.blog.common.core.MonotonicVersion;
import com.blog.contract.event.CommentEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/**
 * 评论事件生产者（契约 v2.0）：
 * exchange = blog.topic；routing key = comment.created / comment.approved / comment.hidden / comment.deleted。
 * 发送失败仅记录日志降级，不阻断评论主流程（notification / article 计数同步为最终一致）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CommentEventPublisher {

    private final RabbitTemplate rabbitTemplate;

    public void publish(CommentEvent event) {
        if (event.getEventVersion() == null) {
            event.setEventVersion(MonotonicVersion.next());
        }
        String routingKey = switch (event.getAction()) {
            case CREATED -> RabbitMqConfig.ROUTING_KEY_CREATED;
            case APPROVED -> RabbitMqConfig.ROUTING_KEY_APPROVED;
            case HIDDEN -> RabbitMqConfig.ROUTING_KEY_HIDDEN;
            case DELETED -> RabbitMqConfig.ROUTING_KEY_DELETED;
        };
        try {
            rabbitTemplate.convertAndSend(RabbitMqConfig.TOPIC_EXCHANGE, routingKey, event);
        } catch (Exception e) {
            log.warn("评论事件发送失败（降级跳过） routingKey={} commentId={} err={}",
                    routingKey, event.getCommentId(), e.getMessage());
        }
    }
}
