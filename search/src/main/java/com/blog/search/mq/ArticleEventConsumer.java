package com.blog.search.mq;

import com.blog.contract.event.ArticleEvent;
import com.blog.search.config.RabbitConfig;
import com.blog.search.service.ArticleIndexService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * 文章事件消费者：search.q ← blog.topic（routing key article.*，失败 3 次进 search.dlq）。
 * <p>B3：所有文章变更事件（PUBLISHED/UPDATED/DELETED/TAKEDOWN）统一走权威状态同步，
 * 由 {@link ArticleIndexService#syncFromEvent} 回查 article-service 决定写索引或删索引，
 * 杜绝迟到 TAKEDOWN/DELETED 误删已恢复文章，或迟到 UPDATED 在下游抖动时复活违规文章。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ArticleEventConsumer {

    private final ArticleIndexService articleIndexService;

    @RabbitListener(queues = RabbitConfig.QUEUE_SEARCH)
    public void onArticleEvent(ArticleEvent event) {
        if (event == null || event.getId() == null || event.getAction() == null) {
            log.warn("非法文章事件（缺少 action/id），丢弃: {}", event);
            return;
        }
        log.info("收到文章事件: action={}, id={}", event.getAction(), event.getId());
        switch (event.getAction()) {
            case PUBLISHED, UPDATED, DELETED, TAKEDOWN -> articleIndexService.syncFromEvent(event);
            default -> log.warn("未知的文章事件 action，丢弃: {}", event.getAction());
        }
    }
}
