package com.blog.article.mq;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.blog.article.entity.ArticleSyncOutbox;
import com.blog.article.mapper.ArticleSyncOutboxMapper;
import com.blog.contract.event.ArticleEvent;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 文章事件事务发件箱与补偿重放器（B3 强化版）：
 * <ol>
 *   <li>与文章状态变更在同一数据库事务内写入 {@code article_sync_outbox(PENDING)}；</li>
 *   <li>事务提交后立即尝试投递 RabbitMQ，成功标记 {@code SENT}；</li>
 *   <li>若 RabbitMQ 当时不可用，记录保留 {@code PENDING} 并按指数退避由定时任务重放直至投递成功，
 *       确保违规下架/发布/删除/恢复事件在生产端零丢失。</li>
 * </ol>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ArticleOutboxRelay {

    private static final int BATCH_SIZE = 50;
    private static final long MAX_BACKOFF_SECONDS = 300L;

    private final ArticleSyncOutboxMapper outboxMapper;
    private final ArticleEventPublisher eventPublisher;
    private final ObjectMapper objectMapper = createMapper();

    private static ObjectMapper createMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        return mapper;
    }

    /** 在调用方事务内持久化事件并在提交后即时尝试发送；若发送失败留待定时重放。 */
    public void recordAndPublishAfterCommit(String routingKey, ArticleEvent event) {
        ArticleSyncOutbox row = new ArticleSyncOutbox();
        row.setArticleId(event.getId() == null ? 0L : event.getId());
        row.setRoutingKey(routingKey);
        row.setPayloadJson(serialize(event));
        row.setStatus(ArticleSyncOutbox.STATUS_PENDING);
        row.setRetryCount(0);
        row.setNextRetryAt(LocalDateTime.now());
        outboxMapper.insert(row);

        Runnable dispatch = () -> dispatchRow(row, event);
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatch.run();
                }
            });
        } else {
            dispatch.run();
        }
    }

    /** 每 10 秒补偿扫描并重放尚未投递成功的发件箱事件。 */
    @Scheduled(fixedDelay = 10_000L)
    public void relayPending() {
        List<ArticleSyncOutbox> rows;
        try {
            rows = outboxMapper.selectDuePending(LocalDateTime.now(), BATCH_SIZE);
        } catch (Exception e) {
            log.warn("扫描文章事件发件箱失败: {}", e.getMessage());
            return;
        }
        if (rows == null || rows.isEmpty()) {
            return;
        }
        for (ArticleSyncOutbox row : rows) {
            try {
                ArticleEvent event = objectMapper.readValue(row.getPayloadJson(), ArticleEvent.class);
                dispatchRow(row, event);
            } catch (Exception e) {
                log.error("反序列化文章发件箱事件失败 id={}: {}", row.getId(), e.getMessage());
                markRetry(row);
            }
        }
    }

    void dispatchRow(ArticleSyncOutbox row, ArticleEvent event) {
        try {
            eventPublisher.sendStrict(row.getRoutingKey(), event);
            markSent(row.getId());
        } catch (Exception e) {
            log.warn("文章发件箱投递失败，留待重试 id={} routingKey={} articleId={} err={}",
                    row.getId(), row.getRoutingKey(), row.getArticleId(), e.getMessage());
            markRetry(row);
        }
    }

    private void markSent(Long id) {
        if (id == null) {
            return;
        }
        outboxMapper.update(null, new LambdaUpdateWrapper<ArticleSyncOutbox>()
                .eq(ArticleSyncOutbox::getId, id)
                .eq(ArticleSyncOutbox::getStatus, ArticleSyncOutbox.STATUS_PENDING)
                .set(ArticleSyncOutbox::getStatus, ArticleSyncOutbox.STATUS_SENT)
                .set(ArticleSyncOutbox::getUpdatedAt, LocalDateTime.now()));
    }

    private void markRetry(ArticleSyncOutbox row) {
        if (row.getId() == null) {
            return;
        }
        int nextRetry = (row.getRetryCount() == null ? 0 : row.getRetryCount()) + 1;
        long backoffSeconds = Math.min(MAX_BACKOFF_SECONDS, 5L * (1L << Math.min(nextRetry, 6)));
        LocalDateTime now = LocalDateTime.now();
        outboxMapper.update(null, new LambdaUpdateWrapper<ArticleSyncOutbox>()
                .eq(ArticleSyncOutbox::getId, row.getId())
                .eq(ArticleSyncOutbox::getStatus, ArticleSyncOutbox.STATUS_PENDING)
                .set(ArticleSyncOutbox::getRetryCount, nextRetry)
                .set(ArticleSyncOutbox::getNextRetryAt, now.plusSeconds(backoffSeconds))
                .set(ArticleSyncOutbox::getUpdatedAt, now));
    }

    private String serialize(ArticleEvent event) {
        try {
            return objectMapper.writeValueAsString(event);
        } catch (Exception e) {
            throw new IllegalStateException("序列化 ArticleEvent 失败", e);
        }
    }
}
