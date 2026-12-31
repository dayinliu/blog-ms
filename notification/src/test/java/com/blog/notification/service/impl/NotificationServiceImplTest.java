package com.blog.notification.service.impl;

import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.common.core.Roles;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.ArticleIndexDTO;
import com.blog.contract.event.ArticleEvent;
import com.blog.contract.event.CommentEvent;
import com.blog.contract.event.InteractionEvent;
import com.blog.contract.event.ReportEvent;
import com.blog.contract.feign.ArticleInternalClient;
import com.blog.contract.feign.InteractionInternalClient;
import com.blog.notification.dto.NotificationDTO;
import com.blog.notification.entity.Notification;
import com.blog.notification.mapper.NotificationMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * notification-service 纯 Mockito 单测（契约 v2.0，不连 MySQL/MQ/Nacos/Feign 目标服务）：
 * 列表分类筛选与非法分类 40001、未读数、已读归属校验（40401/40301）、全部已读，
 * comment.created（作者 COMMENT + 被回复人 REPLY 去重/作者兜底 Feign/幂等四元组）、
 * article.published（粉丝通知/空粉丝跳过/失败重试）、article.takedown（作者+原因）、
 * interaction.liked/favorited/followed（排除本人/AB 互不去重）、report.handled（举报人通知）。
 */
@ExtendWith(MockitoExtension.class)
class NotificationServiceImplTest {
    @Test
    void truncationRespectsUnicodeCodePoints() {
        String emoji = "🌱";
        assertEquals(emoji.repeat(254) + "…", NotificationServiceImpl.safeTitle(emoji.repeat(256)));
        assertEquals(emoji.repeat(1000), NotificationServiceImpl.safeContent(emoji.repeat(1001)));
    }

    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 26, 10, 0, 0);

    @Mock
    private NotificationMapper notificationMapper;
    @Mock
    private ArticleInternalClient articleInternalClient;
    @Mock
    private InteractionInternalClient interactionInternalClient;

    private NotificationServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new NotificationServiceImpl(notificationMapper, articleInternalClient, interactionInternalClient);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    // ---------- REST：列表 / 分类 / 未读数 / 已读 ----------

    @Nested
    class RestApi {

        @BeforeEach
        void login() {
            UserContext.set(new UserContext.UserPrincipal(5L, "alice", Roles.USER));
        }

        @Test
        void list_mapsRowsWithReadFlag_andPaginates() {
            when(notificationMapper.countByUser(5L, null)).thenReturn(12L);
            when(notificationMapper.selectPageByUser(10L, 10, 5L, null)).thenReturn(List.of(
                    notification(1L, "COMMENT", "alice 评论了你的文章《Spring 入门》", 100L, false),
                    notification(2L, "ARTICLE", "新文章发布：《新文章》", 42L, true)));

            PageResult<NotificationDTO> result = service.list(2, 10, null);

            assertEquals(12L, result.getTotal());
            assertEquals(2, result.getList().size());
            NotificationDTO first = result.getList().get(0);
            assertEquals(1L, first.getId());
            assertEquals("COMMENT", first.getType());
            assertEquals(100L, first.getRefId());
            assertFalse(first.getRead());
            assertTrue(result.getList().get(1).getRead());
        }

        @Test
        void list_mapsSenderIdAndRefType() {
            Notification row = notification(1L, "LIKE", "bob 赞了你的文章《A》", 42L, false);
            row.setSenderId(7L);
            row.setRefType("ARTICLE");
            when(notificationMapper.countByUser(eq(5L), anyList())).thenReturn(1L);
            when(notificationMapper.selectPageByUser(eq(0L), eq(10), eq(5L), anyList())).thenReturn(List.of(row));

            PageResult<NotificationDTO> result = service.list(1, 10, "INTERACTION");

            assertEquals(7L, result.getList().get(0).getSenderId());
            assertEquals("ARTICLE", result.getList().get(0).getRefType());
        }

        @Test
        void list_category_mapsContractTypes() {
            when(notificationMapper.countByUser(eq(5L), any())).thenReturn(0L);
            when(notificationMapper.selectPageByUser(eq(0L), eq(10), eq(5L), any())).thenReturn(List.of());

            service.list(1, 10, "ALL");

            verify(notificationMapper).countByUser(5L, null);
            verify(notificationMapper).selectPageByUser(0L, 10, 5L, null);

            service.list(1, 10, "COMMENT");
            verify(notificationMapper).countByUser(5L, List.of("COMMENT", "REPLY"));

            service.list(1, 10, "INTERACTION");
            verify(notificationMapper).countByUser(5L, List.of("LIKE", "FAVORITE"));

            service.list(1, 10, "FOLLOW");
            verify(notificationMapper).countByUser(5L, List.of("FOLLOW"));

            service.list(1, 10, "SYSTEM");
            verify(notificationMapper).countByUser(5L,
                    List.of("ARTICLE", "TAKEDOWN", "REPORT_RESULT", "SYSTEM"));
        }

        @Test
        void list_illegalCategory_throws40001() {
            BizException ex = assertThrows(BizException.class, () -> service.list(1, 10, "OTHER"));

            assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
            verifyNoInteractions(notificationMapper);
        }

        @Test
        void list_requiresLogin_with40101() {
            UserContext.clear();

            BizException ex = assertThrows(BizException.class, () -> service.list(1, 10, null));

            assertEquals(ErrorCode.UNAUTHORIZED, ex.getCode());
            verifyNoInteractions(notificationMapper);
        }

        @Test
        void unreadCount_returnsMapperCount() {
            when(notificationMapper.countUnread(5L)).thenReturn(7L);

            assertEquals(7L, service.unreadCount());
        }

        @Test
        void unreadCount_requiresLogin_with40101() {
            UserContext.clear();

            BizException ex = assertThrows(BizException.class, () -> service.unreadCount());

            assertEquals(ErrorCode.UNAUTHORIZED, ex.getCode());
        }

        @Test
        void markRead_missingNotification_with40401() {
            when(notificationMapper.selectById(99L)).thenReturn(null);

            BizException ex = assertThrows(BizException.class, () -> service.markRead(99L));

            assertEquals(ErrorCode.NOT_FOUND, ex.getCode());
            verify(notificationMapper, never()).markRead(eq(99L), eq(5L));
        }

        @Test
        void markRead_otherUsersNotification_with40301() {
            Notification other = notification(3L, "COMMENT", "标题", 100L, false);
            other.setUserId(6L);
            when(notificationMapper.selectById(3L)).thenReturn(other);

            BizException ex = assertThrows(BizException.class, () -> service.markRead(3L));

            assertEquals(ErrorCode.FORBIDDEN, ex.getCode());
            verify(notificationMapper, never()).markRead(eq(3L), eq(5L));
        }

        @Test
        void markRead_ownNotification_marksRead() {
            when(notificationMapper.selectById(3L)).thenReturn(notification(3L, "COMMENT", "标题", 100L, false));

            service.markRead(3L);

            verify(notificationMapper).markRead(3L, 5L);
        }

        @Test
        void markAllRead_marksAllOfCurrentUser() {
            service.markAllRead();

            verify(notificationMapper).markAllRead(5L);
        }
    }

    // ---------- MQ：comment.created ----------

    @Nested
    class CommentCreated {

        @Test
        void notifiesAuthorWithComment_andReplyTargetWithReply() {
            // alice(5) 回复 bob(7) 的评论，文章作者是 carol(9)：carol 收 COMMENT，bob 收 REPLY
            CommentEvent event = commentEvent(100L, 20L, 5L, "alice", "说得好！", "Spring 入门");
            event.setArticleAuthorId(9L);
            event.setReplyToUserId(7L);
            when(notificationMapper.selectByIdempotencyKey(eq(9L), eq("COMMENT"), eq(100L), eq(5L))).thenReturn(null);
            when(notificationMapper.selectByIdempotencyKey(eq(7L), eq("REPLY"), eq(100L), eq(5L))).thenReturn(null);

            service.onCommentCreated(event);

            ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
            verify(notificationMapper, times(2)).insert(captor.capture());
            List<Notification> saved = captor.getAllValues();

            Notification toAuthor = saved.get(0);
            assertEquals(9L, toAuthor.getUserId());
            assertEquals("COMMENT", toAuthor.getType());
            assertEquals("COMMENT", toAuthor.getRefType());
            assertEquals(100L, toAuthor.getRefId());
            assertEquals(5L, toAuthor.getSenderId());
            assertEquals("alice 评论了你的文章《Spring 入门》", toAuthor.getTitle());
            assertEquals("说得好！", toAuthor.getContent());
            assertFalse(toAuthor.getIsRead());

            Notification toReplied = saved.get(1);
            assertEquals(7L, toReplied.getUserId());
            assertEquals("REPLY", toReplied.getType());
            assertEquals("COMMENT", toReplied.getRefType());
            assertEquals("alice 回复了你在《Spring 入门》中的评论", toReplied.getTitle());
            verifyNoInteractions(articleInternalClient);
        }

        @Test
        void authorId_fromFeignFallback_whenEventLacksIt() {
            CommentEvent event = commentEvent(100L, 20L, 5L, "alice", "好文！", "Spring 入门");
            when(articleInternalClient.getById(20L)).thenReturn(Result.ok(article(20L, 9L)));
            when(notificationMapper.selectByIdempotencyKey(9L, "COMMENT", 100L, 5L)).thenReturn(null);

            service.onCommentCreated(event);

            ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
            verify(notificationMapper).insert(captor.capture());
            assertEquals(9L, captor.getValue().getUserId());
            assertEquals("COMMENT", captor.getValue().getType());
        }

        @Test
        void selfComment_skipped_butReplyTargetStillNotified() {
            // 作者(9) 自己评论并回复 bob(7)：作者不收 COMMENT，bob 收 REPLY
            CommentEvent event = commentEvent(101L, 20L, 9L, "carol", "自己顶一下", "Spring 入门");
            event.setArticleAuthorId(9L);
            event.setReplyToUserId(7L);
            when(notificationMapper.selectByIdempotencyKey(eq(7L), eq("REPLY"), eq(101L), eq(9L))).thenReturn(null);

            service.onCommentCreated(event);

            ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
            verify(notificationMapper).insert(captor.capture());
            assertEquals(7L, captor.getValue().getUserId());
            assertEquals("REPLY", captor.getValue().getType());
        }

        @Test
        void replyToArticleAuthor_noDuplicateReply_notice() {
            // alice(5) 回复作者(9)：作者只收一条 COMMENT，不再发 REPLY
            CommentEvent event = commentEvent(102L, 20L, 5L, "alice", "赞", "Spring 入门");
            event.setArticleAuthorId(9L);
            event.setReplyToUserId(9L);
            when(notificationMapper.selectByIdempotencyKey(eq(9L), eq("COMMENT"), eq(102L), eq(5L))).thenReturn(null);

            service.onCommentCreated(event);

            ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
            verify(notificationMapper).insert(captor.capture());
            assertEquals(9L, captor.getValue().getUserId());
            assertEquals("COMMENT", captor.getValue().getType());
        }

        @Test
        void replyToCommenterSelf_noReply_notice() {
            // replyToUserId == 评论者本人（嵌套自回复）：只发 COMMENT
            CommentEvent event = commentEvent(103L, 20L, 5L, "alice", "补充一下", "Spring 入门");
            event.setArticleAuthorId(9L);
            event.setReplyToUserId(5L);
            when(notificationMapper.selectByIdempotencyKey(eq(9L), eq("COMMENT"), eq(103L), eq(5L))).thenReturn(null);

            service.onCommentCreated(event);

            verify(notificationMapper, times(1)).insert(any(Notification.class));
        }

        @Test
        void duplicateLikeFromSameSender_isIdempotentSkipped() {
            CommentEvent event = commentEvent(100L, 20L, 5L, "alice", "好文！", "Spring 入门");
            event.setArticleAuthorId(9L);
            when(notificationMapper.selectByIdempotencyKey(9L, "COMMENT", 100L, 5L))
                    .thenReturn(notification(50L, "COMMENT", "alice 评论了你的文章《Spring 入门》", 100L, false));

            service.onCommentCreated(event);

            verify(notificationMapper, never()).insert(any(Notification.class));
        }

        @Test
        void articleMissing40401_skipped() {
            CommentEvent event = commentEvent(104L, 404L, 5L, "alice", "评论", null);
            when(articleInternalClient.getById(404L)).thenReturn(Result.fail(ErrorCode.NOT_FOUND, "文章不存在"));

            service.onCommentCreated(event);

            verify(notificationMapper, never()).insert(any(Notification.class));
        }

        @Test
        void articleNullData_skipped() {
            CommentEvent event = commentEvent(102L, 404L, 5L, "alice", "评论", null);
            when(articleInternalClient.getById(404L)).thenReturn(Result.ok(null));

            service.onCommentCreated(event);

            verify(notificationMapper, never()).insert(any(Notification.class));
        }

        @Test
        void articleErrorEnvelope50001_rethrowsForRetry_thenDeadLetter() {
            CommentEvent event = commentEvent(105L, 20L, 5L, "alice", "评论", null);
            when(articleInternalClient.getById(20L)).thenReturn(Result.fail(ErrorCode.SERVER_ERROR, "DB 抖动"));

            assertThrows(IllegalStateException.class, () -> service.onCommentCreated(event));

            verify(notificationMapper, never()).insert(any(Notification.class));
        }

        @Test
        void articleServiceDown_rethrowsForRetry_thenDeadLetter() {
            CommentEvent event = commentEvent(103L, 20L, 5L, "alice", "评论", null);
            when(articleInternalClient.getById(20L)).thenThrow(new RuntimeException("connect refused"));

            assertThrows(IllegalStateException.class, () -> service.onCommentCreated(event));

            verify(notificationMapper, never()).insert(any(Notification.class));
        }

        @Test
        void illegalEvent_discarded() {
            service.onCommentCreated(null);
            CommentEvent noReplyTarget = new CommentEvent();
            noReplyTarget.setCommentId(1L);
            noReplyTarget.setArticleId(2L);
            noReplyTarget.setUserId(null);
            service.onCommentCreated(noReplyTarget);

            verifyNoInteractions(notificationMapper, articleInternalClient);
        }
    }

    // ---------- MQ：article.published ----------

    @Nested
    class ArticlePublished {

        @Test
        void notifiesFollowers_exceptAuthor() {
            ArticleEvent event = articleEvent(42L, "新文章", "这是摘要", 9L);
            event.setAuthorNickname("卡罗");
            when(interactionInternalClient.listFollowerIds(9L)).thenReturn(Result.ok(List.of(1L, 2L, 9L)));
            when(notificationMapper.selectByIdempotencyKey(any(), eq("ARTICLE"), eq(42L), eq(9L))).thenReturn(null);

            service.onArticlePublished(event);

            ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
            verify(notificationMapper, times(2)).insert(captor.capture());
            List<Notification> saved = captor.getAllValues();
            assertEquals(List.of(1L, 2L), saved.stream().map(Notification::getUserId).toList());
            for (Notification n : saved) {
                assertEquals("ARTICLE", n.getType());
                assertEquals("ARTICLE", n.getRefType());
                assertEquals(42L, n.getRefId());
                assertEquals(9L, n.getSenderId());
                assertEquals("卡罗 发布了新文章：《新文章》", n.getTitle());
                assertEquals("这是摘要", n.getContent());
                assertFalse(n.getIsRead());
            }
            verifyNoInteractions(articleInternalClient);
        }

        @Test
        void duplicatePerUser_isIdempotentSkipped() {
            ArticleEvent event = articleEvent(42L, "新文章", "这是摘要", 9L);
            when(interactionInternalClient.listFollowerIds(9L)).thenReturn(Result.ok(List.of(1L, 2L)));
            when(notificationMapper.selectByIdempotencyKey(eq(1L), eq("ARTICLE"), eq(42L), eq(9L))).thenReturn(null);
            when(notificationMapper.selectByIdempotencyKey(eq(2L), eq("ARTICLE"), eq(42L), eq(9L)))
                    .thenReturn(notification(60L, "ARTICLE", "已存在", 42L, true));

            service.onArticlePublished(event);

            ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
            verify(notificationMapper, times(1)).insert(captor.capture());
            assertEquals(1L, captor.getValue().getUserId());
        }

        @Test
        void emptyFollowerList_completesWithoutInsert() {
            ArticleEvent event = articleEvent(44L, "新文章", "这是摘要", 9L);
            when(interactionInternalClient.listFollowerIds(9L)).thenReturn(Result.ok(List.of()));

            service.onArticlePublished(event);

            verify(notificationMapper, never()).insert(any(Notification.class));
        }

        @Test
        void nullFollowerData_treatedAsEmpty_skip() {
            ArticleEvent event = articleEvent(45L, "新文章", "这是摘要", 9L);
            when(interactionInternalClient.listFollowerIds(9L)).thenReturn(Result.ok(null));

            service.onArticlePublished(event);

            verify(notificationMapper, never()).insert(any(Notification.class));
        }

        @Test
        void interactionServiceDown_rethrowsForRetry_thenDeadLetter() {
            ArticleEvent event = articleEvent(42L, "新文章", "这是摘要", 9L);
            when(interactionInternalClient.listFollowerIds(9L)).thenThrow(new RuntimeException("connect refused"));

            assertThrows(IllegalStateException.class, () -> service.onArticlePublished(event));

            verify(notificationMapper, never()).insert(any(Notification.class));
        }

        @Test
        void interactionErrorEnvelope50001_rethrowsForRetry_thenDeadLetter() {
            ArticleEvent event = articleEvent(43L, "新文章", "这是摘要", 9L);
            when(interactionInternalClient.listFollowerIds(9L))
                    .thenReturn(Result.fail(ErrorCode.SERVER_ERROR, "interaction 异常"));

            assertThrows(IllegalStateException.class, () -> service.onArticlePublished(event));

            verify(notificationMapper, never()).insert(any(Notification.class));
        }

        @Test
        void missingAuthorId_skipped() {
            ArticleEvent event = articleEvent(46L, "新文章", "这是摘要", null);

            service.onArticlePublished(event);

            verifyNoInteractions(interactionInternalClient, notificationMapper);
        }

        @Test
        void illegalEvent_discarded() {
            service.onArticlePublished(null);
            service.onArticlePublished(new ArticleEvent());

            verifyNoInteractions(notificationMapper, articleInternalClient, interactionInternalClient);
        }
    }

    // ---------- MQ：article.takedown ----------

    @Nested
    class ArticleTakedown {

        @Test
        void notifiesAuthor_withReason() {
            ArticleEvent event = articleEvent(42L, "违规文章", null, 9L);
            event.setAction(ArticleEvent.Action.TAKEDOWN);
            event.setReason("涉及违规内容");
            when(notificationMapper.selectByIdempotencyKey(9L, "TAKEDOWN", 42L, null)).thenReturn(null);

            service.onArticleTakedown(event);

            ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
            verify(notificationMapper).insert(captor.capture());
            Notification saved = captor.getValue();
            assertEquals(9L, saved.getUserId());
            assertEquals("TAKEDOWN", saved.getType());
            assertEquals("ARTICLE", saved.getRefType());
            assertEquals(42L, saved.getRefId());
            assertNull(saved.getSenderId());
            assertEquals("你的文章《违规文章》因违规被下架", saved.getTitle());
            assertEquals("下架原因：涉及违规内容", saved.getContent());
        }

        @Test
        void blankReason_fallsBackToDefault() {
            ArticleEvent event = articleEvent(43L, "违规文章", null, 9L);
            event.setAction(ArticleEvent.Action.TAKEDOWN);
            event.setReason(" ");
            when(notificationMapper.selectByIdempotencyKey(9L, "TAKEDOWN", 43L, null)).thenReturn(null);

            service.onArticleTakedown(event);

            ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
            verify(notificationMapper).insert(captor.capture());
            assertEquals("下架原因：内容违反社区规范", captor.getValue().getContent());
        }

        @Test
        void duplicate_isIdempotentSkipped() {
            ArticleEvent event = articleEvent(42L, "违规文章", null, 9L);
            event.setAction(ArticleEvent.Action.TAKEDOWN);
            event.setReason("涉及违规内容");
            when(notificationMapper.selectByIdempotencyKey(9L, "TAKEDOWN", 42L, null))
                    .thenReturn(notification(70L, "TAKEDOWN", "已存在", 42L, false));

            service.onArticleTakedown(event);

            verify(notificationMapper, never()).insert(any(Notification.class));
        }

        @Test
        void illegalEvent_discarded() {
            service.onArticleTakedown(null);
            service.onArticleTakedown(new ArticleEvent());
            ArticleEvent noAuthor = articleEvent(44L, "T", null, null);
            service.onArticleTakedown(noAuthor);

            verifyNoInteractions(notificationMapper);
        }

        // ---------- P1-14：eventId 二级幂等（二次下架不被吞，同 eventId 重放跳过） ----------

        @Test
        void takedown_withEventId_persistsEventId() {
            ArticleEvent event = articleEvent(42L, "违规文章", null, 9L);
            event.setAction(ArticleEvent.Action.TAKEDOWN);
            event.setReason("涉及违规内容");
            event.setEventId("evt-aaa");
            when(notificationMapper.selectByUserEvent(9L, "evt-aaa")).thenReturn(null);

            service.onArticleTakedown(event);

            ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
            verify(notificationMapper).insert(captor.capture());
            assertEquals("evt-aaa", captor.getValue().getEventId());
        }

        @Test
        void takedown_sameEventIdReplay_isIdempotentSkipped() {
            ArticleEvent event = articleEvent(42L, "违规文章", null, 9L);
            event.setAction(ArticleEvent.Action.TAKEDOWN);
            event.setReason("涉及违规内容");
            event.setEventId("evt-aaa");
            when(notificationMapper.selectByUserEvent(9L, "evt-aaa"))
                    .thenReturn(notification(70L, "TAKEDOWN", "已存在", 42L, false));

            service.onArticleTakedown(event);

            verify(notificationMapper, never()).insert(any(Notification.class));
            // 二级幂等命中后不再走三元组查询与 insert
            verify(notificationMapper, never()).selectByIdempotencyKey(any(), any(), any(), any());
        }

        @Test
        void takedown_secondViolationNewEventId_writesSecondNotice() {
            // 第一次下架（evt-1）写入成功
            ArticleEvent first = articleEvent(42L, "违规文章", null, 9L);
            first.setAction(ArticleEvent.Action.TAKEDOWN);
            first.setReason("第一次违规");
            first.setEventId("evt-1");
            when(notificationMapper.selectByUserEvent(9L, "evt-1")).thenReturn(null);
            service.onArticleTakedown(first);

            // 整改后二次违规再次下架：新 eventId evt-2，三元组相同但必须写入第二条通知
            ArticleEvent second = articleEvent(42L, "违规文章", null, 9L);
            second.setAction(ArticleEvent.Action.TAKEDOWN);
            second.setReason("第二次违规");
            second.setEventId("evt-2");
            when(notificationMapper.selectByUserEvent(9L, "evt-2")).thenReturn(null);
            service.onArticleTakedown(second);
            // 第一次写入后旧键已存在，按该键查询会误吞第二次通知。
            verify(notificationMapper, never()).selectByIdempotencyKey(any(), any(), any(), any());

            ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
            verify(notificationMapper, times(2)).insert(captor.capture());
            assertEquals(List.of("evt-1", "evt-2"),
                    captor.getAllValues().stream().map(Notification::getEventId).toList());
            assertTrue(captor.getAllValues().get(1).getContent().contains("第二次违规"));
        }

        @Test
        void takedown_legacyNullEventId_keepsTupleDedupWithoutEventLookup() {
            ArticleEvent event = articleEvent(42L, "违规文章", null, 9L);
            event.setAction(ArticleEvent.Action.TAKEDOWN);
            when(notificationMapper.selectByIdempotencyKey(9L, "TAKEDOWN", 42L, null)).thenReturn(null);

            service.onArticleTakedown(event);

            verify(notificationMapper, never()).selectByUserEvent(any(), any());
            ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
            verify(notificationMapper).insert(captor.capture());
            assertNull(captor.getValue().getEventId());
        }

        // ---------- P0-2：title/content 超列宽安全截断 ----------

        @Test
        void takedown_overlongTitle_truncatedTo255WithEllipsis() {
            ArticleEvent event = articleEvent(42L, "标".repeat(300), null, 9L);
            event.setAction(ArticleEvent.Action.TAKEDOWN);
            event.setReason("r".repeat(1200));
            when(notificationMapper.selectByIdempotencyKey(9L, "TAKEDOWN", 42L, null)).thenReturn(null);

            service.onArticleTakedown(event);

            ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
            verify(notificationMapper).insert(captor.capture());
            Notification saved = captor.getValue();
            assertEquals(255, saved.getTitle().length());
            assertTrue(saved.getTitle().endsWith("…"));
            assertEquals(NotificationServiceImpl.MAX_TITLE_LENGTH, NotificationServiceImpl.safeTitle(saved.getTitle()).length());
            assertEquals(1000, saved.getContent().length());
        }

        @Test
        void published_120CharTitleWith50CharNickname_assemblesWithin255() {
            // P0-2 回归：50 字昵称 + 120 字标题拼装「昵称 发布了新文章：《标题》」共 179 字符 ≤ 255 正常入库
            ArticleEvent event = articleEvent(42L, "题".repeat(120), "摘", 9L);
            event.setAuthorNickname("昵".repeat(50));
            when(interactionInternalClient.listFollowerIds(9L)).thenReturn(Result.ok(List.of(1L)));
            when(notificationMapper.selectByIdempotencyKey(eq(1L), eq("ARTICLE"), eq(42L), eq(9L))).thenReturn(null);

            service.onArticlePublished(event);

            ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
            verify(notificationMapper).insert(captor.capture());
            String title = captor.getValue().getTitle();
            assertEquals(180, title.length());
            assertTrue(title.length() <= NotificationServiceImpl.MAX_TITLE_LENGTH);
            assertEquals("昵".repeat(50) + " 发布了新文章：《" + "题".repeat(120) + "》", title);
        }

        @Test
        void safeTitle_helpers() {
            assertNull(NotificationServiceImpl.safeContent(null));
            assertEquals("", NotificationServiceImpl.safeTitle(null));
            assertEquals("ab", NotificationServiceImpl.safeTitle("ab"));
            assertEquals("x".repeat(1000), NotificationServiceImpl.safeContent("x".repeat(1200)));
            assertEquals(255, NotificationServiceImpl.safeTitle("超".repeat(260)).length());
        }
    }

    // ---------- MQ：interaction.liked / favorited / followed ----------

    @Nested
    class InteractionEvents {

        @Test
        void liked_notifiesArticleAuthor_withSenderId() {
            InteractionEvent event = new InteractionEvent(
                    InteractionEvent.Action.LIKED, 7L, "bob", 9L, 42L, "新文章", 3L, CREATED_AT);
            when(notificationMapper.selectByIdempotencyKey(9L, "LIKE", 42L, 7L)).thenReturn(null);

            service.onInteraction(event);

            ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
            verify(notificationMapper).insert(captor.capture());
            Notification saved = captor.getValue();
            assertEquals(9L, saved.getUserId());
            assertEquals("LIKE", saved.getType());
            assertEquals("ARTICLE", saved.getRefType());
            assertEquals(42L, saved.getRefId());
            assertEquals(7L, saved.getSenderId());
            assertEquals("bob 赞了你的文章《新文章》", saved.getTitle());
        }

        @Test
        void favorited_notifiesArticleAuthor() {
            InteractionEvent event = new InteractionEvent(
                    InteractionEvent.Action.FAVORITED, 7L, "bob", 9L, 42L, "新文章", 1L, CREATED_AT);
            when(notificationMapper.selectByIdempotencyKey(9L, "FAVORITE", 42L, 7L)).thenReturn(null);

            service.onInteraction(event);

            ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
            verify(notificationMapper).insert(captor.capture());
            assertEquals("FAVORITE", captor.getValue().getType());
            assertEquals("bob 收藏了你的文章《新文章》", captor.getValue().getTitle());
        }

        @Test
        void followed_notifiesTargetAuthor_refUser() {
            InteractionEvent event = new InteractionEvent(
                    InteractionEvent.Action.FOLLOWED, 7L, "bob", 9L, null, null, null, CREATED_AT);
            when(notificationMapper.selectByIdempotencyKey(9L, "FOLLOW", 7L, 7L)).thenReturn(null);

            service.onInteraction(event);

            ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
            verify(notificationMapper).insert(captor.capture());
            Notification saved = captor.getValue();
            assertEquals(9L, saved.getUserId());
            assertEquals("FOLLOW", saved.getType());
            assertEquals("USER", saved.getRefType());
            assertEquals(7L, saved.getRefId());
            assertEquals(7L, saved.getSenderId());
            assertEquals("bob 关注了你", saved.getTitle());
        }

        @Test
        void unlikeAndUnfavoriteAndUnfollow_produceNoNotice() {
            service.onInteraction(new InteractionEvent(
                    InteractionEvent.Action.UNLIKED, 7L, "bob", 9L, 42L, "新文章", 2L, CREATED_AT));
            service.onInteraction(new InteractionEvent(
                    InteractionEvent.Action.UNFAVORITED, 7L, "bob", 9L, 42L, "新文章", 0L, CREATED_AT));
            service.onInteraction(new InteractionEvent(
                    InteractionEvent.Action.UNFOLLOWED, 7L, "bob", 9L, null, null, null, CREATED_AT));

            verifyNoInteractions(notificationMapper);
        }

        @Test
        void selfLike_skipped() {
            service.onInteraction(new InteractionEvent(
                    InteractionEvent.Action.LIKED, 9L, "carol", 9L, 42L, "新文章", 1L, CREATED_AT));

            verify(notificationMapper, never()).insert(any(Notification.class));
        }

        @Test
        void missingFields_discarded() {
            // 点赞缺 articleId
            service.onInteraction(new InteractionEvent(
                    InteractionEvent.Action.LIKED, 7L, "bob", 9L, null, "新文章", 1L, CREATED_AT));
            // 缺 targetUserId
            service.onInteraction(new InteractionEvent(
                    InteractionEvent.Action.FOLLOWED, 7L, "bob", null, null, null, null, CREATED_AT));
            // 缺 action
            service.onInteraction(new InteractionEvent());
            service.onInteraction(null);

            verifyNoInteractions(notificationMapper);
        }
    }

    // ---------- MQ：report.handled ----------

    @Nested
    class ReportHandled {

        @Test
        void notifiesReporter_withNote() {
            ReportEvent event = new ReportEvent(1L, 5L, "ARTICLE", 42L, "RESOLVED",
                    "TAKEDOWN_ARTICLE", "已核实违规并下架", CREATED_AT);
            when(notificationMapper.selectByIdempotencyKey(5L, "REPORT_RESULT", 1L, null)).thenReturn(null);

            service.onReportHandled(event);

            ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
            verify(notificationMapper).insert(captor.capture());
            Notification saved = captor.getValue();
            assertEquals(5L, saved.getUserId());
            assertEquals("REPORT_RESULT", saved.getType());
            assertEquals("REPORT", saved.getRefType());
            assertEquals(1L, saved.getRefId());
            assertNull(saved.getSenderId());
            assertEquals("你的举报已处理完成", saved.getTitle());
            assertEquals("处理结果：RESOLVED，管理员备注：已核实违规并下架", saved.getContent());
        }

        @Test
        void duplicate_isIdempotentSkipped() {
            ReportEvent event = new ReportEvent(1L, 5L, "ARTICLE", 42L, "RESOLVED",
                    "TAKEDOWN_ARTICLE", "已核实违规并下架", CREATED_AT);
            when(notificationMapper.selectByIdempotencyKey(5L, "REPORT_RESULT", 1L, null))
                    .thenReturn(notification(80L, "REPORT_RESULT", "已存在", 1L, false));

            service.onReportHandled(event);

            verify(notificationMapper, never()).insert(any(Notification.class));
        }

        @Test
        void illegalEvent_discarded() {
            service.onReportHandled(null);
            service.onReportHandled(new ReportEvent());
            service.onReportHandled(new ReportEvent(1L, null, null, null, null, null, null, CREATED_AT));

            verifyNoInteractions(notificationMapper);
        }
    }

    // ---------- 测试数据 ----------

    private Notification notification(long id, String type, String title, long refId, boolean read) {
        Notification n = new Notification();
        n.setId(id);
        n.setUserId(5L);
        n.setType(type);
        n.setTitle(title);
        n.setContent("内容");
        n.setRefId(refId);
        n.setIsRead(read);
        n.setCreatedAt(CREATED_AT);
        return n;
    }

    private CommentEvent commentEvent(long commentId, long articleId, long userId,
                                      String username, String snippet, String articleTitle) {
        CommentEvent event = new CommentEvent();
        event.setAction(CommentEvent.Action.CREATED);
        event.setCommentId(commentId);
        event.setArticleId(articleId);
        event.setArticleTitle(articleTitle);
        event.setUserId(userId);
        event.setUsername(username);
        event.setContentSnippet(snippet);
        return event;
    }

    private ArticleEvent articleEvent(Long id, String title, String summary, Long authorId) {
        ArticleEvent event = new ArticleEvent();
        event.setAction(ArticleEvent.Action.PUBLISHED);
        event.setId(id);
        event.setTitle(title);
        event.setSummary(summary);
        event.setAuthorId(authorId);
        return event;
    }

    private ArticleIndexDTO article(long id, long authorId) {
        ArticleIndexDTO dto = new ArticleIndexDTO();
        dto.setId(id);
        dto.setAuthorId(authorId);
        dto.setTitle("Spring 入门");
        return dto;
    }
}
