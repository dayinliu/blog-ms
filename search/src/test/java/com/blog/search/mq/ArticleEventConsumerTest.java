package com.blog.search.mq;

import com.blog.contract.event.ArticleEvent;
import com.blog.search.service.ArticleIndexService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/**
 * search.q 消费者纯 Mockito 单测（B3 强化版）：
 * PUBLISHED / UPDATED / DELETED / TAKEDOWN 全量路由至权威同步 {@code syncFromEvent}，非法事件丢弃。
 */
@ExtendWith(MockitoExtension.class)
class ArticleEventConsumerTest {

    @Mock
    private ArticleIndexService articleIndexService;

    private ArticleEventConsumer consumer;

    @BeforeEach
    void setUp() {
        consumer = new ArticleEventConsumer(articleIndexService);
    }

    @Test
    void publishedEvent_syncsAuthoritatively() {
        ArticleEvent event = publishedOf(42L);
        consumer.onArticleEvent(event);
        verify(articleIndexService).syncFromEvent(event);
        verifyNoMoreInteractions(articleIndexService);
    }

    @Test
    void updatedEvent_syncsAuthoritatively() {
        ArticleEvent event = publishedOf(43L);
        event.setAction(ArticleEvent.Action.UPDATED);
        consumer.onArticleEvent(event);
        verify(articleIndexService).syncFromEvent(event);
    }

    @Test
    void deletedEvent_syncsAuthoritatively() {
        ArticleEvent event = publishedOf(44L);
        event.setAction(ArticleEvent.Action.DELETED);
        consumer.onArticleEvent(event);
        verify(articleIndexService).syncFromEvent(event);
        verifyNoMoreInteractions(articleIndexService);
    }

    @Test
    void takedownEvent_syncsAuthoritatively() {
        ArticleEvent event = publishedOf(42L);
        event.setAction(ArticleEvent.Action.TAKEDOWN);
        event.setReason("违规内容");
        consumer.onArticleEvent(event);
        verify(articleIndexService).syncFromEvent(event);
        verifyNoMoreInteractions(articleIndexService);
    }

    @Test
    void illegalOrNullEvent_discarded() {
        consumer.onArticleEvent(null);
        consumer.onArticleEvent(new ArticleEvent());
        ArticleEvent noId = publishedOf(45L);
        noId.setId(null);
        consumer.onArticleEvent(noId);

        verifyNoInteractions(articleIndexService);
    }

    private ArticleEvent publishedOf(long id) {
        ArticleEvent event = new ArticleEvent();
        event.setAction(ArticleEvent.Action.PUBLISHED);
        event.setId(id);
        event.setTitle("标题" + id);
        return event;
    }
}
