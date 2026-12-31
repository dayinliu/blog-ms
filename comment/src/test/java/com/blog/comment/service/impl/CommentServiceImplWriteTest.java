package com.blog.comment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.blog.comment.dto.CommentCreateRequest;
import com.blog.comment.dto.CommentDTO;
import com.blog.comment.entity.Comment;
import com.blog.comment.entity.CommentStatus;
import com.blog.comment.mapper.CommentMapper;
import com.blog.comment.mq.CommentEventPublisher;
import com.blog.comment.service.UserAuthorEnricher;
import com.blog.common.core.BizException;
import com.blog.common.core.Result;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.ArticleIndexDTO;
import com.blog.contract.dto.CommentMetaDTO;
import com.blog.contract.dto.CommentNodeDTO;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.event.CommentEvent;
import com.blog.contract.feign.ArticleInternalClient;
import com.blog.contract.feign.UserClient;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 发表/审核/删除/元信息/统计的纯 Mockito 单测（不连 MySQL/MQ/Feign）。 */
@ExtendWith(MockitoExtension.class)
class CommentServiceImplWriteTest {

    private static final long USER_ID = 7L;
    private static final long ADMIN_ID = 1L;

    @Mock
    private CommentMapper commentMapper;
    @Mock
    private ArticleInternalClient articleInternalClient;
    @Mock
    private CommentEventPublisher eventPublisher;
    @Mock
    private UserClient userClient;

    @Captor
    private ArgumentCaptor<Comment> entityCaptor;
    @Captor
    private ArgumentCaptor<CommentEvent> eventCaptor;
    @Captor
    private ArgumentCaptor<Wrapper<Comment>> wrapperCaptor;

    private UserAuthorEnricher userEnricher;
    private CommentServiceImpl commentService;

    @BeforeAll
    static void initMybatisPlusLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        assistant.setCurrentNamespace("com.blog.comment.mapper.CommentMapper");
        TableInfoHelper.initTableInfo(assistant, Comment.class);
    }

    @BeforeEach
    void setUp() {
        userEnricher = new UserAuthorEnricher(userClient);
        commentService = new CommentServiceImpl(commentMapper, articleInternalClient, eventPublisher, userEnricher);
    }

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    private void loginAsUser() {
        UserContext.set(new UserContext.UserPrincipal(USER_ID, "bob", "USER"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> paramNameValuePairs(Wrapper<Comment> wrapper) {
        return ((AbstractWrapper<Comment, ?, ?>) wrapper).getParamNameValuePairs();
    }

    private void loginAsAdmin() {
        UserContext.set(new UserContext.UserPrincipal(ADMIN_ID, "admin", "ADMIN"));
    }

    private static ArticleIndexDTO article(long id, String title) {
        ArticleIndexDTO dto = new ArticleIndexDTO();
        dto.setId(id);
        dto.setTitle(title);
        dto.setAuthorId(100L);
        dto.setStatus("PUBLISHED");
        return dto;
    }

    private static ArticleIndexDTO article(long id, String title, String status) {
        ArticleIndexDTO dto = article(id, title);
        dto.setStatus(status);
        return dto;
    }

    private static Comment savedComment(long id, long articleId, Long parentId, long userId, String status, String content) {
        Comment c = new Comment();
        c.setId(id);
        c.setArticleId(articleId);
        c.setParentId(parentId);
        c.setUserId(userId);
        c.setContent(content);
        c.setStatus(status);
        return c;
    }

    private static CommentCreateRequest request(long articleId, Long parentId, String content) {
        CommentCreateRequest req = new CommentCreateRequest();
        req.setArticleId(articleId);
        req.setParentId(parentId);
        req.setContent(content);
        return req;
    }

    // ------------------------------------------------------------- 发表评论

    @Test
    void create_savesApprovedComment_andPublishesCreatedEventWithCurrentCount() {
        loginAsUser();
        when(articleInternalClient.getById(1L)).thenReturn(Result.ok(article(1L, "Hello World")));
        when(commentMapper.insert(any(Comment.class))).thenAnswer(invocation -> {
            Comment c = invocation.getArgument(0);
            c.setId(55L);
            return 1;
        });
        when(commentMapper.selectCount(ArgumentMatchers.<Wrapper<Comment>>any())).thenReturn(12L);

        CommentDTO dto = commentService.create(request(1L, null, "nice post"));

        assertThat(dto.getId()).isEqualTo(55L);
        // 契约 v2.0：注册用户发表默认 APPROVED 直显
        assertThat(dto.getStatus()).isEqualTo(CommentStatus.APPROVED);
        assertThat(dto.getUserId()).isEqualTo(USER_ID);
        assertThat(dto.getUsername()).isEqualTo("bob");
        assertThat(dto.getCreatedAt()).isNotNull();

        verify(commentMapper).insert(entityCaptor.capture());
        Comment saved = entityCaptor.getValue();
        assertThat(saved.getStatus()).isEqualTo(CommentStatus.APPROVED);
        assertThat(saved.getArticleId()).isEqualTo(1L);
        assertThat(saved.getParentId()).isNull();
        assertThat(saved.getReplyToUserId()).isNull();
        assertThat(saved.getUserId()).isEqualTo(USER_ID);
        assertThat(saved.getContent()).isEqualTo("nice post");

        verify(eventPublisher).publish(eventCaptor.capture());
        CommentEvent event = eventCaptor.getValue();
        assertThat(event.getAction()).isEqualTo(CommentEvent.Action.CREATED);
        assertThat(event.getCommentId()).isEqualTo(55L);
        assertThat(event.getArticleId()).isEqualTo(1L);
        assertThat(event.getArticleTitle()).isEqualTo("Hello World");
        assertThat(event.getArticleAuthorId()).isEqualTo(100L);
        assertThat(event.getParentId()).isNull();
        assertThat(event.getReplyToUserId()).isNull();
        assertThat(event.getUserId()).isEqualTo(USER_ID);
        assertThat(event.getUsername()).isEqualTo("bob");
        assertThat(event.getContentSnippet()).isEqualTo("nice post");
        assertThat(event.getCurrentArticleCommentCount()).isEqualTo(12L);
    }

    @Test
    void create_truncatesContentSnippetTo100Chars() {
        loginAsUser();
        when(articleInternalClient.getById(2L)).thenReturn(Result.ok(article(2L, "T")));
        when(commentMapper.insert(any(Comment.class))).thenAnswer(invocation -> {
            Comment c = invocation.getArgument(0);
            c.setId(1L);
            return 1;
        });
        String content = "x".repeat(250);

        commentService.create(request(2L, null, content));

        verify(eventPublisher).publish(eventCaptor.capture());
        assertThat(eventCaptor.getValue().getContentSnippet())
                .hasSize(100)
                .isEqualTo(content.substring(0, 100));
    }

    @Test
    void create_withParent_defaultsReplyToUserIdToParentAuthor() {
        loginAsUser();
        when(articleInternalClient.getById(1L)).thenReturn(Result.ok(article(1L, "T")));
        when(commentMapper.selectById(9L))
                .thenReturn(savedComment(9L, 1L, null, 33L, CommentStatus.APPROVED, "parent"));
        when(commentMapper.insert(any(Comment.class))).thenAnswer(invocation -> {
            Comment c = invocation.getArgument(0);
            c.setId(56L);
            return 1;
        });

        commentService.create(request(1L, 9L, "reply"));

        verify(commentMapper).insert(entityCaptor.capture());
        assertThat(entityCaptor.getValue().getParentId()).isEqualTo(9L);
        // 未显式传 replyToUserId：默认取父评论作者
        assertThat(entityCaptor.getValue().getReplyToUserId()).isEqualTo(33L);

        verify(eventPublisher).publish(eventCaptor.capture());
        assertThat(eventCaptor.getValue().getParentId()).isEqualTo(9L);
        assertThat(eventCaptor.getValue().getReplyToUserId()).isEqualTo(33L);
    }

    @Test
    void create_withExplicitReplyToUserId_keepsIt() {
        loginAsUser();
        when(articleInternalClient.getById(1L)).thenReturn(Result.ok(article(1L, "T")));
        when(commentMapper.selectById(9L))
                .thenReturn(savedComment(9L, 1L, null, 33L, CommentStatus.APPROVED, "parent"));
        when(commentMapper.insert(any(Comment.class))).thenAnswer(invocation -> {
            Comment c = invocation.getArgument(0);
            c.setId(57L);
            return 1;
        });

        CommentCreateRequest req = request(1L, 9L, "reply to earlier commenter");
        req.setReplyToUserId(44L);
        commentService.create(req);

        verify(commentMapper).insert(entityCaptor.capture());
        assertThat(entityCaptor.getValue().getReplyToUserId()).isEqualTo(44L);
    }

    @Test
    void create_blankOrOverlongContent_throwsBadRequest_withoutTouchingArticleService() {
        loginAsUser();
        assertThatThrownBy(() -> commentService.create(request(1L, null, "   ")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40001);
        assertThatThrownBy(() -> commentService.create(request(1L, null, "x".repeat(1001))))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40001);
        verifyNoInteractions(articleInternalClient, commentMapper, eventPublisher);
    }

    @Test
    void create_articleMissing_throwsNotFound_andPublishesNothing() {
        loginAsUser();
        when(articleInternalClient.getById(404L)).thenReturn(Result.fail(40401, "文章不存在"));

        assertThatThrownBy(() -> commentService.create(request(404L, null, "hi")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40401);
        verify(commentMapper, never()).insert(any(Comment.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void create_articleServiceUnavailable_failsClosedWithNotFound() {
        loginAsUser();
        when(articleInternalClient.getById(1L)).thenThrow(new RuntimeException("connection refused"));

        assertThatThrownBy(() -> commentService.create(request(1L, null, "hi")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40401);
        verify(commentMapper, never()).insert(any(Comment.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void create_parentMustExist() {
        loginAsUser();
        when(articleInternalClient.getById(1L)).thenReturn(Result.ok(article(1L, "T")));
        when(commentMapper.selectById(9L)).thenReturn(null);

        assertThatThrownBy(() -> commentService.create(request(1L, 9L, "hi")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40401);
        verify(commentMapper, never()).insert(any(Comment.class));
    }

    @Test
    void create_parentMustBelongToSameArticle() {
        loginAsUser();
        when(articleInternalClient.getById(1L)).thenReturn(Result.ok(article(1L, "T")));
        when(commentMapper.selectById(9L)).thenReturn(savedComment(9L, 2L, null, 3L, CommentStatus.APPROVED, "p"));

        assertThatThrownBy(() -> commentService.create(request(1L, 9L, "hi")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40001);
        verify(commentMapper, never()).insert(any(Comment.class));
    }

    // ------------------------------------------------ P1-5 / P1-9：状态门禁

    @Test
    void create_rejectsNonPublishedArticles_with40401() {
        loginAsUser();
        for (String hidden : List.of("DRAFT", "OFFLINE", "TAKEDOWN", "PENDING_REVIEW")) {
            when(articleInternalClient.getById(1L)).thenReturn(Result.ok(article(1L, "T", hidden)));

            assertThatThrownBy(() -> commentService.create(request(1L, null, "hi")))
                    .as("文章状态 %s 必须被拦截", hidden)
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).getCode())
                    .isEqualTo(40401);
        }
        verify(commentMapper, never()).insert(any(Comment.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void create_rejectsReplyToNonApprovedParent_with40001() {
        loginAsUser();
        when(articleInternalClient.getById(1L)).thenReturn(Result.ok(article(1L, "T")));
        for (String parentStatus : List.of(CommentStatus.PENDING, CommentStatus.REJECTED)) {
            when(commentMapper.selectById(9L))
                    .thenReturn(savedComment(9L, 1L, null, 33L, parentStatus, "hidden parent"));

            assertThatThrownBy(() -> commentService.create(request(1L, 9L, "hi")))
                    .as("父评论状态 %s 必须禁止回复", parentStatus)
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).getCode())
                    .isEqualTo(40001);
        }
        verify(commentMapper, never()).insert(any(Comment.class));
        verifyNoInteractions(eventPublisher);
    }

    // ------------------------------------------------ P1-9：删/藏父评论级联隐藏子孙

    @Test
    void reject_cascadesHideApprovedChildren_andRecountExcludesOrphans() {
        loginAsAdmin();
        when(commentMapper.selectById(6L))
                .thenReturn(savedComment(6L, 1L, null, 10L, CommentStatus.APPROVED, "spam"));
        when(commentMapper.updateById(any(Comment.class))).thenReturn(1);
        // 级联第一层：子评论 7（APPROVED）；第二层：无更多子级
        when(commentMapper.selectList(any()))
                .thenReturn(List.of(savedComment(7L, 1L, 6L, 11L, CommentStatus.APPROVED, "child")))
                .thenReturn(List.of());
        when(commentMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1);
        // 级联后可见计数归零
        when(commentMapper.selectCount(ArgumentMatchers.<Wrapper<Comment>>any())).thenReturn(0L);

        commentService.reject(6L);

        verify(commentMapper).update(org.mockito.ArgumentMatchers.isNull(), wrapperCaptor.capture());
        Wrapper<Comment> cascade = wrapperCaptor.getValue();
        assertThat(cascade.getSqlSegment()).contains("IN");
        assertThat(paramNameValuePairs(cascade)).containsValue(7L);
        // 事件携带级联后的最新可见计数
        verify(eventPublisher).publish(eventCaptor.capture());
        assertThat(eventCaptor.getValue().getCurrentArticleCommentCount()).isZero();
    }

    @Test
    void delete_cascadesLogicalDeleteChildren_soCountsMatchTree() {
        loginAsUser();
        when(commentMapper.selectById(5L))
                .thenReturn(savedComment(5L, 1L, null, USER_ID, CommentStatus.APPROVED, "hi"));
        when(commentMapper.selectList(any()))
                .thenReturn(List.of(savedComment(7L, 1L, 5L, 11L, CommentStatus.APPROVED, "child")))
                .thenReturn(List.of());
        when(commentMapper.selectCount(ArgumentMatchers.<Wrapper<Comment>>any())).thenReturn(0L);

        commentService.delete(5L);

        verify(commentMapper).deleteById(5L);
        // 子孙回复一并逻辑删除
        verify(commentMapper).delete(wrapperCaptor.capture());
        // MP 惰性求值：先渲染 SQL 片段才会登记条件参数
        assertThat(wrapperCaptor.getValue().getSqlSegment()).contains("IN");
        assertThat(paramNameValuePairs(wrapperCaptor.getValue())).containsValue(7L);
        verify(eventPublisher).publish(eventCaptor.capture());
        assertThat(eventCaptor.getValue().getCurrentArticleCommentCount()).isZero();
    }

    // ------------------------------------------------------------- 审核

    @Test
    void approve_setsApproved_andPublishesApprovedEventWithCurrentCount() {
        loginAsAdmin();
        when(commentMapper.selectById(5L))
                .thenReturn(savedComment(5L, 1L, null, 10L, CommentStatus.PENDING, "hello"));
        when(articleInternalClient.getById(1L)).thenReturn(Result.ok(article(1L, "Hello World")));
        when(commentMapper.updateById(any(Comment.class))).thenReturn(1);
        when(commentMapper.selectCount(ArgumentMatchers.<Wrapper<Comment>>any())).thenReturn(11L);
        when(userClient.getById(10L)).thenReturn(Result.ok(
                new UserInfoDTO(10L, "alice", "Alice", "http://a/10.png", null, "USER", null)));

        commentService.approve(5L);

        verify(commentMapper).updateById(entityCaptor.capture());
        assertThat(entityCaptor.getValue().getStatus()).isEqualTo(CommentStatus.APPROVED);

        verify(eventPublisher).publish(eventCaptor.capture());
        CommentEvent event = eventCaptor.getValue();
        assertThat(event.getAction()).isEqualTo(CommentEvent.Action.APPROVED);
        assertThat(event.getCommentId()).isEqualTo(5L);
        assertThat(event.getArticleId()).isEqualTo(1L);
        assertThat(event.getArticleTitle()).isEqualTo("Hello World");
        assertThat(event.getArticleAuthorId()).isEqualTo(100L);
        assertThat(event.getUserId()).isEqualTo(10L);
        assertThat(event.getUsername()).isEqualTo("alice");
        assertThat(event.getContentSnippet()).isEqualTo("hello");
        assertThat(event.getCurrentArticleCommentCount()).isEqualTo(11L);
    }

    @Test
    void approve_requiresAdminRole() {
        loginAsUser();
        assertThatThrownBy(() -> commentService.approve(5L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40301);
        verifyNoInteractions(commentMapper, eventPublisher);
    }

    @Test
    void approve_missingComment_throwsNotFound() {
        loginAsAdmin();
        when(commentMapper.selectById(99L)).thenReturn(null);
        assertThatThrownBy(() -> commentService.approve(99L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40401);
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void approve_articleServiceDown_stillApproves_withNullTitle() {
        loginAsAdmin();
        when(commentMapper.selectById(5L))
                .thenReturn(savedComment(5L, 1L, null, 10L, CommentStatus.PENDING, "hello"));
        when(articleInternalClient.getById(1L)).thenThrow(new RuntimeException("down"));
        when(commentMapper.updateById(any(Comment.class))).thenReturn(1);

        commentService.approve(5L);

        verify(eventPublisher).publish(eventCaptor.capture());
        assertThat(eventCaptor.getValue().getAction()).isEqualTo(CommentEvent.Action.APPROVED);
        assertThat(eventCaptor.getValue().getArticleTitle()).isNull();
        assertThat(eventCaptor.getValue().getArticleAuthorId()).isNull();
    }

    @Test
    void reject_setsRejectedStatus_andPublishesHiddenEventWithRecomputedCount() {
        loginAsAdmin();
        when(commentMapper.selectById(6L))
                .thenReturn(savedComment(6L, 1L, null, 10L, CommentStatus.APPROVED, "spam"));
        when(commentMapper.updateById(any(Comment.class))).thenReturn(1);
        when(commentMapper.selectCount(ArgumentMatchers.<Wrapper<Comment>>any())).thenReturn(4L);

        commentService.reject(6L);

        verify(commentMapper).updateById(entityCaptor.capture());
        assertThat(entityCaptor.getValue().getStatus()).isEqualTo(CommentStatus.REJECTED);

        verify(eventPublisher).publish(eventCaptor.capture());
        CommentEvent event = eventCaptor.getValue();
        assertThat(event.getAction()).isEqualTo(CommentEvent.Action.HIDDEN);
        assertThat(event.getCommentId()).isEqualTo(6L);
        assertThat(event.getArticleId()).isEqualTo(1L);
        // 隐藏后按最新 APPROVED 总数覆盖 article.comment_count
        assertThat(event.getCurrentArticleCommentCount()).isEqualTo(4L);
    }

    // ------------------------------------------------------------- 删除

    @Test
    void delete_ownerCanDeleteOwnComment_andPublishesDeletedEvent() {
        loginAsUser();
        when(commentMapper.selectById(5L))
                .thenReturn(savedComment(5L, 1L, null, USER_ID, CommentStatus.APPROVED, "hi"));
        when(commentMapper.selectCount(ArgumentMatchers.<Wrapper<Comment>>any())).thenReturn(2L);

        commentService.delete(5L);

        verify(commentMapper).deleteById(5L);
        verify(eventPublisher).publish(eventCaptor.capture());
        CommentEvent event = eventCaptor.getValue();
        assertThat(event.getAction()).isEqualTo(CommentEvent.Action.DELETED);
        assertThat(event.getCommentId()).isEqualTo(5L);
        assertThat(event.getArticleId()).isEqualTo(1L);
        assertThat(event.getCurrentArticleCommentCount()).isEqualTo(2L);
    }

    @Test
    void delete_otherUsersComment_throwsForbidden() {
        loginAsUser();
        when(commentMapper.selectById(5L))
                .thenReturn(savedComment(5L, 1L, null, 99L, CommentStatus.APPROVED, "hi"));

        assertThatThrownBy(() -> commentService.delete(5L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40301);
        verify(commentMapper, never()).deleteById(any(Long.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void delete_adminCanDeleteAnyComment() {
        loginAsAdmin();
        when(commentMapper.selectById(5L))
                .thenReturn(savedComment(5L, 1L, null, 99L, CommentStatus.APPROVED, "hi"));

        commentService.delete(5L);

        verify(commentMapper).deleteById(5L);
        verify(eventPublisher).publish(eventCaptor.capture());
        assertThat(eventCaptor.getValue().getAction()).isEqualTo(CommentEvent.Action.DELETED);
    }

    @Test
    void delete_missingComment_throwsNotFound() {
        loginAsUser();
        when(commentMapper.selectById(404L)).thenReturn(null);
        assertThatThrownBy(() -> commentService.delete(404L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40401);
        verifyNoInteractions(eventPublisher);
    }

    // ------------------------------------------------------------- 管理端列表

    @Test
    void adminList_keywordFiltersContent() {
        loginAsAdmin();
        when(commentMapper.selectCount(ArgumentMatchers.<Wrapper<Comment>>any())).thenReturn(0L);
        when(commentMapper.selectList(ArgumentMatchers.<Wrapper<Comment>>any())).thenReturn(List.of());

        commentService.adminList(1, 10, null, "spam");

        verify(commentMapper).selectCount(wrapperCaptor.capture());
        String segment = wrapperCaptor.getValue().getSqlSegment();
        assertThat(segment).contains("LIKE");
        assertThat(paramNameValuePairs(wrapperCaptor.getValue())).containsValue("%spam%");
    }

    @Test
    void adminList_requiresAdmin() {
        loginAsUser();
        assertThatThrownBy(() -> commentService.adminList(1, 10, null, null))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40301);
        verifyNoInteractions(commentMapper);
    }

    // ------------------------------------------------------------- internal 元信息

    @Test
    void getMetaById_returnsMetaWithSnippet() {
        when(commentMapper.selectById(5L))
                .thenReturn(savedComment(5L, 1L, null, 10L, CommentStatus.APPROVED, "a".repeat(150)));

        CommentMetaDTO meta = commentService.getMetaById(5L);

        assertThat(meta.getId()).isEqualTo(5L);
        assertThat(meta.getArticleId()).isEqualTo(1L);
        assertThat(meta.getUserId()).isEqualTo(10L);
        assertThat(meta.getStatus()).isEqualTo(CommentStatus.APPROVED);
        assertThat(meta.getContentSnippet()).hasSize(100);
    }

    @Test
    void getMetaById_missing_throwsNotFound() {
        when(commentMapper.selectById(99L)).thenReturn(null);
        assertThatThrownBy(() -> commentService.getMetaById(99L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40401);
    }

    // ------------------------------------------------------------- 内部统计

    @Test
    void countByArticleIds_parsesGroupedRows_caseInsensitiveKeys() {
        when(commentMapper.selectMaps(ArgumentMatchers.<Wrapper<Comment>>any())).thenReturn(List.of(
                Map.of("article_id", 1L, "cnt", 2L),
                Map.of("ARTICLE_ID", 3L, "CNT", 5L)));

        Map<Long, Long> counts = commentService.countByArticleIds(List.of(1L, 3L));

        assertThat(counts).containsEntry(1L, 2L).containsEntry(3L, 5L);

        verify(commentMapper).selectMaps(wrapperCaptor.capture());
        String segment = wrapperCaptor.getValue().getSqlSegment();
        assertThat(segment).contains("GROUP BY article_id", "WITH RECURSIVE visible",
                "parent_id IS NULL", "c.parent_id = v.id AND c.article_id = v.article_id",
                "c.deleted = 0 AND c.status = 'APPROVED'");
        assertThat(paramNameValuePairs(wrapperCaptor.getValue())).containsValue(CommentStatus.APPROVED);
    }

    @Test
    void countByArticleIds_emptyInput_returnsEmptyMap_withoutQuery() {
        assertThat(commentService.countByArticleIds(List.of())).isEmpty();
        verify(commentMapper, times(0)).selectMaps(any());
    }
}
