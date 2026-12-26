package com.blog.article.mq;

import com.blog.article.config.RabbitMqConfig;
import com.blog.article.mapper.ArticleMapper;
import com.blog.contract.event.CommentEvent;
import com.blog.contract.event.InteractionEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitHandler;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * article.stats.q 消费者（B2 数据库单条条件更新强一致版）：
 * <ul>
 *   <li>缺失计数或负数的不完整事件一律跳过，禁止误清零；</li>
 *   <li>点赞、收藏、评论三类事件统一要求携带单调版本号（优先 {@code eventVersion}，兼容回退 {@code occurredAt} 毫秒）；
 *       缺失版本与时间戳的事件一律跳过，绝不盲目覆盖；</li>
 *   <li>全部通过单条数据库条件更新 {@code WHERE ..._ver < #{ver}} 原子落库计数与版本，
 *       彻底消除多实例并发、同毫秒乱序、Redis 降级或过期导致的新计数被旧快照回退风险。</li>
 * </ul>
 */
@Slf4j
@Component
@RabbitListener(queues = RabbitMqConfig.QUEUE_ARTICLE_STATS)
public class ArticleStatsConsumer {

    private final ArticleMapper articleMapper;

    public ArticleStatsConsumer(ArticleMapper articleMapper) {
        this.articleMapper = articleMapper;
    }

    @RabbitHandler
    public void onInteractionEvent(InteractionEvent event) {
        if (event == null || event.getAction() == null || event.getArticleId() == null) {
            log.warn("非法互动事件（缺少 action/articleId），丢弃: {}", event);
            return;
        }
        if (event.getCurrentCount() == null || event.getCurrentCount() < 0) {
            log.warn("互动事件缺少有效 currentCount，跳过更新以防误清零: {}", event);
            return;
        }
        String metric = switch (event.getAction()) {
            case LIKED, UNLIKED -> "like";
            case FAVORITED, UNFAVORITED -> "favorite";
            case FOLLOWED, UNFOLLOWED -> null;
        };
        if (metric == null) {
            log.debug("关注事件不涉及文章计数，忽略 action={}", event.getAction());
            return;
        }
        Long version = resolveVersion(event.getEventVersion(), event.getOccurredAt());
        if (version == null) {
            log.warn("互动事件缺少有效版本号/时间戳，跳过更新以防旧快照倒退 metric={} articleId={}",
                    metric, event.getArticleId());
            return;
        }
        long count = event.getCurrentCount();
        int rows = "like".equals(metric)
                ? articleMapper.updateLikeCountIfNewer(event.getArticleId(), count, version)
                : articleMapper.updateFavoriteCountIfNewer(event.getArticleId(), count, version);
        if (rows == 0) {
            log.info("忽略乱序或重复版本互动快照 metric={} articleId={} count={} ver={}",
                    metric, event.getArticleId(), count, version);
        } else {
            log.info("文章互动计数已原子同步 metric={} articleId={} count={} ver={}",
                    metric, event.getArticleId(), count, version);
        }
    }

    @RabbitHandler
    public void onCommentEvent(CommentEvent event) {
        if (event == null || event.getArticleId() == null) {
            log.warn("非法评论事件（缺少 articleId），丢弃: {}", event);
            return;
        }
        if (event.getCurrentArticleCommentCount() == null || event.getCurrentArticleCommentCount() < 0) {
            log.warn("评论事件缺少 currentArticleCommentCount（兼容旧版消息），跳过计数覆盖 articleId={} action={}",
                    event.getArticleId(), event.getAction());
            return;
        }
        Long version = resolveVersion(event.getEventVersion(), null);
        if (version == null) {
            log.warn("评论事件缺少 eventVersion，跳过更新以防乱序评论快照倒退计数 articleId={} action={}",
                    event.getArticleId(), event.getAction());
            return;
        }
        long count = event.getCurrentArticleCommentCount();
        int rows = articleMapper.updateCommentCountIfNewer(event.getArticleId(), count, version);
        if (rows == 0) {
            log.info("忽略乱序或重复版本评论快照 articleId={} count={} ver={} action={}",
                    event.getArticleId(), count, version, event.getAction());
        } else {
            log.info("文章评论数已原子同步 articleId={} commentCount={} ver={} action={}",
                    event.getArticleId(), count, version, event.getAction());
        }
    }

    @RabbitHandler(isDefault = true)
    public void onUnknown(Object payload) {
        log.warn("article.stats.q 收到未知消息类型，丢弃: {}",
                payload == null ? "null" : payload.getClass().getName());
    }

    /** 兼容既有单元测试直接分发入口。 */
    public void onMessage(Object payload) {
        if (payload instanceof InteractionEvent event) {
            onInteractionEvent(event);
        } else if (payload instanceof CommentEvent event) {
            onCommentEvent(event);
        } else {
            onUnknown(payload);
        }
    }

    private static Long resolveVersion(Long eventVersion, LocalDateTime occurredAt) {
        if (eventVersion != null && eventVersion > 0) {
            return eventVersion;
        }
        if (occurredAt != null) {
            long ms = occurredAt.toInstant(ZoneOffset.UTC).toEpochMilli();
            if (ms > 0) {
                return ms;
            }
        }
        return null;
    }
}
