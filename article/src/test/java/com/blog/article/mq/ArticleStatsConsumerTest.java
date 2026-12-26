package com.blog.article.mq;

import com.blog.article.mapper.ArticleMapper;
import com.blog.contract.event.CommentEvent;
import com.blog.contract.event.InteractionEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * article.stats.q 消费者单测（B2 数据库单条条件更新强一致版）：
 * 点赞/收藏/评论统一通过 {@code WHERE ..._ver < #{ver}} 原子落库，杜绝乱序、同版本重复覆盖及缺版本旧事件倒退计数。
 */
@ExtendWith(MockitoExtension.class)
class ArticleStatsConsumerTest {

    @Mock
    private ArticleMapper articleMapper;

    @InjectMocks
    private ArticleStatsConsumer consumer;

    @Test
    void likedEvent_updatesConditionallyWithEventVersion() {
        when(articleMapper.updateLikeCountIfNewer(1L, 5L, 1001L)).thenReturn(1);
        consumer.onInteractionEvent(event(InteractionEvent.Action.LIKED, 1L, 5L, 1001L));

        verify(articleMapper).updateLikeCountIfNewer(1L, 5L, 1001L);
        verify(articleMapper, never()).updateFavoriteCountIfNewer(anyLong(), anyLong(), anyLong());
    }

    @Test
    void unlikedEvent_passesStrictMonotonicVersion_andOlderVersionIgnoredByDb() {
        when(articleMapper.updateLikeCountIfNewer(1L, 4L, 2002L)).thenReturn(1);
        when(articleMapper.updateLikeCountIfNewer(1L, 5L, 2001L)).thenReturn(0);

        consumer.onInteractionEvent(event(InteractionEvent.Action.UNLIKED, 1L, 4L, 2002L));
        consumer.onInteractionEvent(event(InteractionEvent.Action.LIKED, 1L, 5L, 2001L));

        verify(articleMapper).updateLikeCountIfNewer(1L, 4L, 2002L);
        verify(articleMapper).updateLikeCountIfNewer(1L, 5L, 2001L);
    }

    @Test
    void favoritedEvent_updatesFavoriteCountConditionally() {
        when(articleMapper.updateFavoriteCountIfNewer(2L, 7L, 3001L)).thenReturn(1);
        consumer.onInteractionEvent(event(InteractionEvent.Action.FAVORITED, 2L, 7L, 3001L));

        verify(articleMapper).updateFavoriteCountIfNewer(2L, 7L, 3001L);
        verify(articleMapper, never()).updateLikeCountIfNewer(anyLong(), anyLong(), anyLong());
    }

    @Test
    void unfavoritedEvent_fallsBackToOccurredAtWhenEventVersionAbsent() {
        InteractionEvent ev = event(InteractionEvent.Action.UNFAVORITED, 2L, 6L, null);
        ev.setOccurredAt(LocalDateTime.of(2026, 12, 26, 12, 0, 10));
        consumer.onInteractionEvent(ev);

        verify(articleMapper).updateFavoriteCountIfNewer(anyLong(), org.mockito.ArgumentMatchers.eq(6L), anyLong());
    }

    @Test
    void likedEvent_nullCurrentCount_skippedToPreventZeroing() {
        consumer.onInteractionEvent(event(InteractionEvent.Action.LIKED, 1L, null, 1001L));

        verify(articleMapper, never()).updateLikeCountIfNewer(anyLong(), anyLong(), anyLong());
    }

    @Test
    void interactionEvent_missingVersionAndTimestamp_skipped() {
        consumer.onInteractionEvent(event(InteractionEvent.Action.LIKED, 1L, 5L, null));

        verify(articleMapper, never()).updateLikeCountIfNewer(anyLong(), anyLong(), anyLong());
    }

    @Test
    void commentCreatedEvent_updatesCommentCountConditionallyWithVersion() {
        CommentEvent ev = commentEvent(CommentEvent.Action.CREATED, 1L, 9L, 5001L);
        when(articleMapper.updateCommentCountIfNewer(1L, 9L, 5001L)).thenReturn(1);

        consumer.onMessage(ev);

        verify(articleMapper).updateCommentCountIfNewer(1L, 9L, 5001L);
    }

    /** B2 核心回归：评论隐藏(4, ver=5002) 先到达，迟到的评论创建(5, ver=5001) 由数据库单条条件更新拒绝回退。 */
    @Test
    void outOfOrderCommentEvent_usesDbConditionalVersionGuard() {
        when(articleMapper.updateCommentCountIfNewer(1L, 4L, 5002L)).thenReturn(1);
        when(articleMapper.updateCommentCountIfNewer(1L, 5L, 5001L)).thenReturn(0);

        consumer.onMessage(commentEvent(CommentEvent.Action.HIDDEN, 1L, 4L, 5002L));
        consumer.onMessage(commentEvent(CommentEvent.Action.CREATED, 1L, 5L, 5001L));

        verify(articleMapper).updateCommentCountIfNewer(1L, 4L, 5002L);
        verify(articleMapper).updateCommentCountIfNewer(1L, 5L, 5001L);
    }

    @Test
    void legacyCommentEvent_nullCountOrMissingVersion_skippedToPreventZeroingOrDrift() {
        CommentEvent nullCount = commentEvent(CommentEvent.Action.CREATED, 1L, null, 5001L);
        CommentEvent noVer = commentEvent(CommentEvent.Action.CREATED, 1L, 5L, null);

        consumer.onMessage(nullCount);
        consumer.onMessage(noVer);

        verify(articleMapper, never()).updateCommentCountIfNewer(anyLong(), anyLong(), anyLong());
    }

    @Test
    void followEvents_doNotTouchArticleCounters() {
        consumer.onInteractionEvent(event(InteractionEvent.Action.FOLLOWED, null, null, 1001L));

        verify(articleMapper, never()).updateLikeCountIfNewer(anyLong(), anyLong(), anyLong());
        verify(articleMapper, never()).updateFavoriteCountIfNewer(anyLong(), anyLong(), anyLong());
        verify(articleMapper, never()).updateCommentCountIfNewer(anyLong(), anyLong(), anyLong());
    }

    @Test
    void illegalInteractionEvent_missingArticleId_discarded() {
        consumer.onInteractionEvent(event(InteractionEvent.Action.LIKED, null, 5L, 1001L));

        verify(articleMapper, never()).updateLikeCountIfNewer(anyLong(), anyLong(), anyLong());
    }

    @Test
    void commentEvent_missingArticleId_discarded() {
        CommentEvent event = new CommentEvent();
        event.setAction(CommentEvent.Action.DELETED);

        consumer.onMessage(event);

        verify(articleMapper, never()).updateCommentCountIfNewer(anyLong(), anyLong(), anyLong());
    }

    @Test
    void unknownPayloadType_discarded() {
        consumer.onMessage("junk");

        verify(articleMapper, never()).updateLikeCountIfNewer(anyLong(), anyLong(), anyLong());
        verify(articleMapper, never()).updateFavoriteCountIfNewer(anyLong(), anyLong(), anyLong());
        verify(articleMapper, never()).updateCommentCountIfNewer(anyLong(), anyLong(), anyLong());
    }

    @Test
    void dispatchesByPayloadType_viaOnMessage() {
        consumer.onMessage(event(InteractionEvent.Action.LIKED, 3L, 2L, 9001L));

        verify(articleMapper).updateLikeCountIfNewer(3L, 2L, 9001L);
        verify(articleMapper, never()).updateFavoriteCountIfNewer(anyLong(), anyLong(), anyLong());
    }

    private InteractionEvent event(InteractionEvent.Action action, Long articleId, Long currentCount, Long ver) {
        InteractionEvent event = new InteractionEvent();
        event.setAction(action);
        event.setArticleId(articleId);
        event.setCurrentCount(currentCount);
        event.setEventVersion(ver);
        return event;
    }

    private CommentEvent commentEvent(CommentEvent.Action action, Long articleId, Long count, Long ver) {
        CommentEvent event = new CommentEvent();
        event.setAction(action);
        event.setArticleId(articleId);
        event.setCurrentArticleCommentCount(count);
        event.setEventVersion(ver);
        return event;
    }
}
