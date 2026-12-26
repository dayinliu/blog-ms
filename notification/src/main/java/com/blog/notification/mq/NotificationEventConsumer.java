package com.blog.notification.mq;

import com.blog.contract.event.ArticleEvent;
import com.blog.contract.event.CommentEvent;
import com.blog.contract.event.InteractionEvent;
import com.blog.contract.event.ReportEvent;
import com.blog.notification.config.RabbitConfig;
import com.blog.notification.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitHandler;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * notification.q 事件消费者（契约 v2.0）：使用类级 @RabbitListener + 类型化 @RabbitHandler，
 * 确保 Spring AMQP 通过 __TypeId__ 将 JSON 反序列化为对应契约事件类型，再精准分发。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@RabbitListener(queues = RabbitConfig.QUEUE_NOTIFICATION)
public class NotificationEventConsumer {

    private final NotificationService notificationService;

    @RabbitHandler
    public void onComment(CommentEvent event) {
        notificationService.onCommentCreated(event);
    }

    @RabbitHandler
    public void onArticle(ArticleEvent event) {
        if (event.getAction() == ArticleEvent.Action.TAKEDOWN) {
            notificationService.onArticleTakedown(event);
        } else {
            notificationService.onArticlePublished(event);
        }
    }

    @RabbitHandler
    public void onInteraction(InteractionEvent event) {
        notificationService.onInteraction(event);
    }

    @RabbitHandler
    public void onReport(ReportEvent event) {
        notificationService.onReportHandled(event);
    }

    @RabbitHandler(isDefault = true)
    public void onUnknown(Object payload) {
        log.warn("notification.q 收到未知消息类型，丢弃: {}",
                payload == null ? "null" : payload.getClass().getName());
    }

    /** 兼容既有单元测试直接分发入口。 */
    public void onMessage(Object payload) {
        if (payload instanceof CommentEvent event) {
            onComment(event);
        } else if (payload instanceof ArticleEvent event) {
            onArticle(event);
        } else if (payload instanceof InteractionEvent event) {
            onInteraction(event);
        } else if (payload instanceof ReportEvent event) {
            onReport(event);
        } else {
            onUnknown(payload);
        }
    }
}
