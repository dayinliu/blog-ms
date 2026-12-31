package com.blog.comment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.blog.comment.entity.Comment;
import com.blog.comment.entity.CommentStatus;
import com.blog.comment.mapper.CommentMapper;
import com.blog.comment.mq.CommentEventPublisher;
import com.blog.comment.service.UserAuthorEnricher;
import com.blog.common.core.BizException;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.ArticleIndexDTO;
import com.blog.contract.dto.CommentNodeDTO;
import com.blog.contract.dto.UserInfoDTO;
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

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 评论树组装的纯 Mockito 单测（不连 MySQL/MQ/Feign）。 */
@ExtendWith(MockitoExtension.class)
class CommentServiceImplTreeTest {

    private static final long ARTICLE_AUTHOR_ID = 100L;

    @Mock
    private CommentMapper commentMapper;
    @Mock
    private ArticleInternalClient articleInternalClient;
    @Mock
    private CommentEventPublisher eventPublisher;
    @Mock
    private UserClient userClient;

    @Captor
    private ArgumentCaptor<Wrapper<Comment>> countCaptor;
    @Captor
    private ArgumentCaptor<Wrapper<Comment>> listCaptor;

    private UserAuthorEnricher userEnricher;
    private CommentServiceImpl commentService;

    @BeforeAll
    static void initMybatisPlusLambdaCache() {
        // LambdaQueryWrapper 解析 Comment::getXxx 需要 TableInfo 列缓存（纯单测环境手工初始化）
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

    private static Wrapper<Comment> anyWrapper() {
        return ArgumentMatchers.any();
    }

    /** P1-5：评论树按文章状态做可见性门禁，测试用文章快照构造器。 */
    private static ArticleIndexDTO articleSnapshot(String status) {
        ArticleIndexDTO dto = new ArticleIndexDTO();
        dto.setId(1L);
        dto.setTitle("T");
        dto.setAuthorId(ARTICLE_AUTHOR_ID);
        dto.setStatus(status);
        return dto;
    }

    /** 默认放行：文章 PUBLISHED。 */
    private void stubPublishedArticle() {
        when(articleInternalClient.getById(1L)).thenReturn(Result.ok(articleSnapshot("PUBLISHED")));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> paramNameValuePairs(Wrapper<Comment> wrapper) {
        return ((AbstractWrapper<Comment, ?, ?>) wrapper).getParamNameValuePairs();
    }

    private static Comment comment(long id, Long parentId, long userId, String status, LocalDateTime createdAt) {
        Comment c = new Comment();
        c.setId(id);
        c.setArticleId(1L);
        c.setParentId(parentId);
        c.setUserId(userId);
        c.setContent("content-" + id);
        c.setStatus(status);
        c.setCreatedAt(createdAt);
        return c;
    }

    private static Set<Long> collectIds(List<CommentNodeDTO> nodes) {
        Set<Long> ids = new HashSet<>();
        for (CommentNodeDTO node : nodes) {
            ids.add(node.getId());
            ids.addAll(collectIds(node.getChildren()));
        }
        return ids;
    }

    @Test
    void tree_assemblesNestedTreeInChronologicalOrder_andDropsOrphanReplies() {
        LocalDateTime base = LocalDateTime.of(2026, 1, 1, 10, 0);
        Comment top4 = comment(4, null, 11L, CommentStatus.APPROVED, base);                    // 10:00 顶级
        Comment top1 = comment(1, null, 10L, CommentStatus.APPROVED, base.plusMinutes(2));     // 10:02 顶级
        Comment reply3 = comment(3, 1L, 11L, CommentStatus.APPROVED, base.plusMinutes(3));     // 10:03 → 1
        Comment reply2 = comment(2, 1L, 10L, CommentStatus.APPROVED, base.plusMinutes(5));     // 10:05 → 1
        Comment reply5 = comment(5, 2L, 10L, CommentStatus.APPROVED, base.plusMinutes(6));     // 10:06 → 2
        Comment orphan9 = comment(9, 99L, 10L, CommentStatus.APPROVED, base.plusMinutes(7));   // 父评论不可见

        when(commentMapper.selectCount(anyWrapper())).thenReturn(2L);
        when(commentMapper.selectList(anyWrapper())).thenReturn(List.of(top4, top1))
                .thenReturn(List.of(reply3, reply2, reply5, orphan9));
        stubPublishedArticle();
        when(userClient.getById(10L)).thenReturn(Result.ok(
                new UserInfoDTO(10L, "alice", "Alice", "http://a/10.png", null, "USER", null)));
        when(userClient.getById(11L)).thenThrow(new RuntimeException("user-service down"));

        PageResult<CommentNodeDTO> result = commentService.tree(1L, 1, 10);

        assertThat(result.getTotal()).isEqualTo(2L);
        List<CommentNodeDTO> topNodes = result.getList();
        // 顶级时间正序
        assertThat(topNodes).extracting(CommentNodeDTO::getId).containsExactly(4L, 1L);

        // user 11 的作者信息 Feign 失败 → 降级为 null，不影响接口
        CommentNodeDTO n4 = topNodes.get(0);
        assertThat(n4.getUsername()).isNull();
        assertThat(n4.getAvatarUrl()).isNull();

        // user 10 的作者信息补全成功
        CommentNodeDTO n1 = topNodes.get(1);
        assertThat(n1.getUsername()).isEqualTo("alice");
        assertThat(n1.getAvatarUrl()).isEqualTo("http://a/10.png");
        // 一层 children 时间正序
        assertThat(n1.getChildren()).extracting(CommentNodeDTO::getId).containsExactly(3L, 2L);

        // 二层嵌套
        CommentNodeDTO n2 = n1.getChildren().get(1);
        assertThat(n2.getUsername()).isEqualTo("alice");
        assertThat(n2.getChildren()).extracting(CommentNodeDTO::getId).containsExactly(5L);

        CommentNodeDTO n3 = n1.getChildren().get(0);
        assertThat(n3.getUsername()).isNull();

        // 孤儿回复不进公开树
        assertThat(collectIds(topNodes)).doesNotContain(9L);

        verify(commentMapper).selectCount(any(Wrapper.class));
        verify(commentMapper, times(2)).selectList(any(Wrapper.class));
    }

    @Test
    void tree_noApprovedComments_returnsEmptyPage_withoutAuthorCalls() {
        when(commentMapper.selectCount(anyWrapper())).thenReturn(0L);
        when(commentMapper.selectList(anyWrapper())).thenReturn(List.of());
        stubPublishedArticle();

        PageResult<CommentNodeDTO> result = commentService.tree(1L, 1, 10);

        assertThat(result.getTotal()).isZero();
        assertThat(result.getList()).isEmpty();
        // 顶级为空即短路，不再查询回复、也不调用用户服务
        verify(commentMapper, times(1)).selectList(any(Wrapper.class));
        verifyNoInteractions(userClient);
    }

    @Test
    void tree_queriesFilterApprovedAndPaginateTopLevelOnly() {
        Comment top = comment(1, null, 10L, CommentStatus.APPROVED, LocalDateTime.of(2026, 1, 1, 10, 0));
        when(commentMapper.selectCount(anyWrapper())).thenReturn(1L);
        // 第一次调用返回顶级评论（非空才继续查回复），第二次返回空回复列表
        when(commentMapper.selectList(anyWrapper())).thenReturn(List.of(top)).thenReturn(List.of());
        stubPublishedArticle();

        commentService.tree(1L, 2, 5);

        verify(commentMapper).selectCount(countCaptor.capture());
        verify(commentMapper, times(2)).selectList(listCaptor.capture());

        // P1-9：total 只统计顶级评论——计数 wrapper 必须带 parent_id IS NULL 条件
        Wrapper<Comment> countWrapper = countCaptor.getValue();
        // MP 惰性求值：先渲染 SQL 片段才会登记参数值
        assertThat(countWrapper.getSqlSegment()).contains("article_id", "status", "parent_id IS NULL");
        Map<String, Object> countParams = paramNameValuePairs(countWrapper);
        assertThat(countParams).containsValue(1L);
        assertThat(countParams).containsValue(CommentStatus.APPROVED);

        // 顶级查询：parent_id IS NULL + 时间正序 + 手工分页（第 2 页每页 5 条）
        String topSegment = listCaptor.getAllValues().get(0).getSqlSegment();
        assertThat(topSegment).contains("parent_id IS NULL");
        assertThat(topSegment).contains("ORDER BY created_at ASC");
        assertThat(topSegment).contains("LIMIT 5 OFFSET 5");
        assertThat(paramNameValuePairs(listCaptor.getAllValues().get(0))).containsValue(CommentStatus.APPROVED);

        // 回复查询：parent_id IS NOT NULL，取全量后在内存组树
        String replySegment = listCaptor.getAllValues().get(1).getSqlSegment();
        assertThat(replySegment).contains("parent_id IS NOT NULL");
        assertThat(replySegment).contains("ORDER BY created_at ASC");
    }

    // ---------------- P1-5：非 PUBLISHED 文章评论树可见性门禁 ----------------

    @Test
    void tree_nonPublishedArticle_anonymousBlocked_with40401() {
        UserContext.clear();
        when(articleInternalClient.getById(1L)).thenReturn(Result.ok(articleSnapshot("PENDING_REVIEW")));

        assertThatThrownBy(() -> commentService.tree(1L, 1, 10))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40401);
        verifyNoInteractions(commentMapper);
    }

    @Test
    void tree_nonPublishedArticle_byStrangerBlocked_with40401() {
        UserContext.set(new UserContext.UserPrincipal(999L, "stranger", "USER"));
        for (String hidden : List.of("DRAFT", "OFFLINE", "TAKEDOWN", "PENDING_REVIEW")) {
            when(articleInternalClient.getById(1L)).thenReturn(Result.ok(articleSnapshot(hidden)));

            assertThatThrownBy(() -> commentService.tree(1L, 1, 10))
                    .as("文章状态 %s 对陌生用户必须隐藏评论树", hidden)
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).getCode())
                    .isEqualTo(40401);
        }
        verifyNoInteractions(commentMapper);
    }

    @Test
    void tree_nonPublishedArticle_authorCanViewComments() {
        UserContext.set(new UserContext.UserPrincipal(ARTICLE_AUTHOR_ID, "author", "USER"));
        when(articleInternalClient.getById(1L)).thenReturn(Result.ok(articleSnapshot("PENDING_REVIEW")));
        when(commentMapper.selectCount(anyWrapper())).thenReturn(0L);
        when(commentMapper.selectList(anyWrapper())).thenReturn(List.of());

        PageResult<CommentNodeDTO> result = commentService.tree(1L, 1, 10);

        assertThat(result.getList()).isEmpty();
    }

    @Test
    void tree_nonPublishedArticle_adminCanViewComments() {
        UserContext.set(new UserContext.UserPrincipal(1L, "admin", "ADMIN"));
        when(articleInternalClient.getById(1L)).thenReturn(Result.ok(articleSnapshot("TAKEDOWN")));
        when(commentMapper.selectCount(anyWrapper())).thenReturn(0L);
        when(commentMapper.selectList(anyWrapper())).thenReturn(List.of());

        PageResult<CommentNodeDTO> result = commentService.tree(1L, 1, 10);

        assertThat(result.getList()).isEmpty();
    }

    @Test
    void tree_articleMissing_throws40401() {
        when(articleInternalClient.getById(1L)).thenReturn(Result.fail(40401, "文章不存在"));

        assertThatThrownBy(() -> commentService.tree(1L, 1, 10))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40401);
        verifyNoInteractions(commentMapper);
    }
}
