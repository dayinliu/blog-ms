package com.blog.article.mq;

import com.blog.article.config.RabbitMqConfig;
import com.blog.contract.event.ArticleEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/**
 * 文章事件生产者（契约 v2.0）：
 * exchange {@code blog.topic}，routing key：article.published / article.updated / article.deleted / article.takedown。
 * <ul>
 *   <li>{@link #sendStrict}：供事务发件箱（{@link ArticleOutboxRelay}）调用，发送失败抛出异常以保留 PENDING 状态并定时重放；</li>
 *   <li>{@link #send}：兼容非发件箱测试场景的容错发送。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ArticleEventPublisher {

    private final RabbitTemplate rabbitTemplate;

    /** 严格发送（失败抛异常，供事务发件箱确认投递结果）。 */
    public void sendStrict(String routingKey, ArticleEvent event) {
        rabbitTemplate.convertAndSend(RabbitMqConfig.TOPIC_EXCHANGE, routingKey, event);
        log.info("文章事件已发送 routingKey={} action={} articleId={}", routingKey, event.getAction(), event.getId());
    }

    /** 容错发送（降级记录告警，不抛异常）。 */
    public void send(String routingKey, ArticleEvent event) {
        try {
            sendStrict(routingKey, event);
        } catch (Exception e) {
            log.warn("文章事件发送失败（降级跳过） routingKey={} articleId={} err={}",
                    routingKey, event.getId(), e.getMessage());
        }
    }
}
