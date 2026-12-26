package com.blog.article.mq;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.blog.article.entity.ArticleSyncOutbox;
import com.blog.article.mapper.ArticleSyncOutboxMapper;
import com.blog.contract.event.ArticleEvent;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** B3 事务发件箱单测：持久化 PENDING → 提交后立即发送标记 SENT；MQ 故障保留 PENDING 并由定时重放恢复投递。 */
@ExtendWith(MockitoExtension.class)
class ArticleOutboxRelayTest {

    @Mock
    private ArticleSyncOutboxMapper outboxMapper;

    @Mock
    private ArticleEventPublisher eventPublisher;

    @InjectMocks
    private ArticleOutboxRelay relay;

    @BeforeAll
    static void initLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        assistant.setCurrentNamespace("com.blog.article.mapper.ArticleSyncOutboxMapper");
        TableInfoHelper.initTableInfo(assistant, ArticleSyncOutbox.class);
    }

    @Test
    void recordAndPublishAfterCommit_persistsPendingAndMarksSentOnSuccess() {
        when(outboxMapper.insert(any(ArticleSyncOutbox.class))).thenAnswer(inv -> {
            ArticleSyncOutbox row = inv.getArgument(0);
            row.setId(11L);
            return 1;
        });

        ArticleEvent event = new ArticleEvent();
        event.setId(42L);
        event.setAction(ArticleEvent.Action.TAKEDOWN);
        event.setTitle("违规文章");
        event.setReason("涉政违规");

        relay.recordAndPublishAfterCommit("article.takedown", event);

        ArgumentCaptor<ArticleSyncOutbox> captor = ArgumentCaptor.forClass(ArticleSyncOutbox.class);
        verify(outboxMapper).insert(captor.capture());
        assertEquals(42L, captor.getValue().getArticleId());
        assertEquals("article.takedown", captor.getValue().getRoutingKey());
        assertEquals(ArticleSyncOutbox.STATUS_PENDING, captor.getValue().getStatus());
        verify(eventPublisher).sendStrict("article.takedown", event);
        verify(outboxMapper).update(isNull(), any());
    }

    @Test
    void mqFailureDuringCommit_keepsPending_andRelayPendingRetriesLater() {
        when(outboxMapper.insert(any(ArticleSyncOutbox.class))).thenAnswer(inv -> {
            ArticleSyncOutbox row = inv.getArgument(0);
            row.setId(12L);
            return 1;
        });
        doThrow(new RuntimeException("rabbitmq down"))
                .doNothing()
                .when(eventPublisher).sendStrict(eq("article.takedown"), any(ArticleEvent.class));

        ArticleEvent event = new ArticleEvent();
        event.setId(42L);
        event.setAction(ArticleEvent.Action.TAKEDOWN);
        event.setTitle("违规文章");

        // 1. 首次提交发送失败：不向上抛错，记录退避重试
        relay.recordAndPublishAfterCommit("article.takedown", event);

        ArgumentCaptor<ArticleSyncOutbox> inserted = ArgumentCaptor.forClass(ArticleSyncOutbox.class);
        verify(outboxMapper).insert(inserted.capture());
        ArticleSyncOutbox saved = inserted.getValue();
        saved.setRetryCount(1);
        saved.setNextRetryAt(LocalDateTime.now().minusSeconds(1));

        // 2. RabbitMQ 恢复后定时扫描重放成功
        when(outboxMapper.selectDuePending(any(LocalDateTime.class), anyInt())).thenReturn(List.of(saved));
        relay.relayPending();

        verify(eventPublisher, times(2)).sendStrict(eq("article.takedown"), any(ArticleEvent.class));
        verify(outboxMapper, times(2)).update(isNull(), any());
    }
}
