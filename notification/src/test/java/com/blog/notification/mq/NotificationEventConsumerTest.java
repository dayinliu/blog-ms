package com.blog.notification.mq;

import com.blog.contract.event.ArticleEvent;
import com.blog.contract.event.CommentEvent;
import com.blog.contract.event.InteractionEvent;
import com.blog.contract.event.ReportEvent;
import com.blog.notification.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashMap;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/**
 * notification.q 消费者纯 Mockito 单测（契约 v2.0）：四类事件按消息体类型分发，
 * ArticleEvent 再按 action 细分（TAKEDOWN→下架通知，其余→粉丝发布通知），未知类型丢弃。
 */
@ExtendWith(MockitoExtension.class)
class NotificationEventConsumerTest {

    @Mock
    private NotificationService notificationService;

    private NotificationEventConsumer consumer;

    @BeforeEach
    void setUp() {
        consumer = new NotificationEventConsumer(notificationService);
    }

    @Test
    void commentEvent_routesToCommentCreated() {
        CommentEvent event = new CommentEvent();
        event.setCommentId(1L);

        consumer.onMessage(event);

        verify(notificationService).onCommentCreated(event);
        verifyNoMoreInteractions(notificationService);
    }

    @Test
    void publishedArticleEvent_routesToArticlePublished() {
        ArticleEvent event = new ArticleEvent();
        event.setId(2L);
        event.setAction(ArticleEvent.Action.PUBLISHED);

        consumer.onMessage(event);

        verify(notificationService).onArticlePublished(event);
        verifyNoMoreInteractions(notificationService);
    }

    @Test
    void takedownArticleEvent_routesToArticleTakedown() {
        ArticleEvent event = new ArticleEvent();
        event.setId(2L);
        event.setAction(ArticleEvent.Action.TAKEDOWN);
        event.setReason("违规");

        consumer.onMessage(event);

        verify(notificationService).onArticleTakedown(event);
        verifyNoMoreInteractions(notificationService);
    }

    @Test
    void interactionEvent_routesToOnInteraction() {
        InteractionEvent event = new InteractionEvent();
        event.setAction(InteractionEvent.Action.LIKED);

        consumer.onMessage(event);

        verify(notificationService).onInteraction(event);
        verifyNoMoreInteractions(notificationService);
    }

    @Test
    void reportEvent_routesToOnReportHandled() {
        ReportEvent event = new ReportEvent();
        event.setReportId(9L);
        event.setReporterId(5L);

        consumer.onMessage(event);

        verify(notificationService).onReportHandled(event);
        verifyNoMoreInteractions(notificationService);
    }

    @Test
    void unknownOrNullPayload_discarded() {
        consumer.onMessage(new LinkedHashMap<>());
        consumer.onMessage("plain string");
        consumer.onMessage(null);

        verifyNoInteractions(notificationService);
    }
}
