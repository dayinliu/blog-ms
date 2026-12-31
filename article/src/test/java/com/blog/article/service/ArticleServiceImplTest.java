package com.blog.article.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.blog.article.dto.ArticleAuthorAggregateRow;
import com.blog.article.dto.ArticleSaveRequest;
import com.blog.article.dto.ArticleStatusStatsRow;
import com.blog.article.entity.Article;
import com.blog.article.entity.ArticleCategory;
import com.blog.article.entity.ArticleTag;
import com.blog.article.entity.ArticleTagRel;
import com.blog.article.mapper.ArticleCategoryMapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.blog.article.mapper.ArticleMapper;
import com.blog.article.mapper.ArticleTagMapper;
import com.blog.article.mapper.ArticleTagRelMapper;
import com.blog.article.mq.ArticleEventPublisher;
import com.blog.article.service.impl.ArticleServiceImpl;
import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.common.core.Roles;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.ArticleCardDTO;
import com.blog.contract.dto.ArticleDetailDTO;
import com.blog.contract.dto.ArticleIndexDTO;
import com.blog.contract.dto.AuthorStatsDTO;
import com.blog.contract.dto.CreatorStatsDTO;
import com.blog.contract.dto.InteractionStatusDTO;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.event.ArticleEvent;
import com.blog.contract.feign.InteractionInternalClient;
import com.blog.contract.feign.UserClient;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * article-service 纯 Mockito 单测（不连 MySQL/Redis/MQ/Feign）：
 * 归属校验（v2.0）、状态机（DRAFT/OFFLINE→PUBLISHED→OFFLINE、TAKEDOWN→PENDING_REVIEW）、
 * ArticleEvent 组装完整性、管理端 approve/takedown/restore、创作者中心统计、互动富化与降级。
 */
@ExtendWith(MockitoExtension.class)
class ArticleServiceImplTest {

    private static final LocalDateTime UPDATED_AT = LocalDateTime.of(2026, 12, 26, 10, 0, 0);
    private static final long AUTHOR_ID = 7L;
    private static final long OTHER_ID = 8L;
    private static final long ADMIN_ID = 9L;

    @Mock
    private ArticleMapper articleMapper;
    @Mock
    private ArticleCategoryMapper categoryMapper;
    @Mock
    private ArticleTagMapper tagMapper;
    @Mock
    private ArticleTagRelMapper tagRelMapper;
    @Mock
    private ArticleEventPublisher eventPublisher;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private UserClient userClient;
    @Mock
    private InteractionInternalClient interactionClient;

    @org.mockito.Captor
    private ArgumentCaptor<Article> articleCaptor;
    @Captor
    private ArgumentCaptor<LambdaUpdateWrapper<Article>> updateWrapperCaptor;

    private ArticleServiceImpl service;

    @BeforeAll
    static void initMybatisPlusLambdaCache() {
        // LambdaUpdateWrapper/LambdaQueryWrapper 解析 Article::getXxx 需要 TableInfo 列缓存（纯单测手工初始化）
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        assistant.setCurrentNamespace("com.blog.article.mapper.ArticleMapper");
        TableInfoHelper.initTableInfo(assistant, Article.class);
    }

    @BeforeEach
    void setUp() {
        service = new ArticleServiceImpl(articleMapper, categoryMapper, tagMapper, tagRelMapper,
                eventPublisher, redisTemplate, userClient, interactionClient);
        loginAsAdmin();
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    private void loginAsAdmin() {
        UserContext.set(new UserContext.UserPrincipal(ADMIN_ID, "admin", Roles.ADMIN));
    }

    private void loginAsUser() {
        UserContext.set(new UserContext.UserPrincipal(AUTHOR_ID, "alice", Roles.USER));
    }

    private void loginAsOther() {
        UserContext.set(new UserContext.UserPrincipal(OTHER_ID, "mallory", Roles.USER));
    }

    // ---------- 归属校验（v2.0） ----------

    @Test
    void create_byRegularUser_setsAuthorDraftAndZeroCounters() {
        loginAsUser();
        when(articleMapper.insert(any(Article.class))).thenAnswer(invocation -> {
            Article a = invocation.getArgument(0);
            a.setId(1L);
            return 1;
        });
        when(articleMapper.selectById(1L)).thenAnswer(invocation -> draft(AUTHOR_ID));
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleDetailDTO detail = service.create(request("我的第一篇"));

        assertEquals(AUTHOR_ID, detail.getAuthorId());
        assertEquals("alice", detail.getAuthorName());
        assertEquals(Article.STATUS_DRAFT, detail.getStatus());

        verify(articleMapper).insert(articleCaptor.capture());
        Article saved = articleCaptor.getValue();
        assertEquals(AUTHOR_ID, saved.getAuthorId());
        assertEquals(Article.STATUS_DRAFT, saved.getStatus());
        assertEquals(Article.REVIEW_UNREVIEWED, saved.getReviewStatus());
        assertEquals(0L, saved.getLikeCount());
        assertEquals(0L, saved.getFavoriteCount());
        assertEquals(0L, saved.getCommentCount());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void create_withoutLogin_throws40101() {
        UserContext.clear();
        BizException ex = assertThrows(BizException.class, () -> service.create(request("标题")));
        assertEquals(ErrorCode.UNAUTHORIZED, ex.getCode());
        verifyNoInteractions(articleMapper);
    }

    @Test
    void update_byNonOwnerUser_throws40301_withoutTouchingDb() {
        loginAsOther();
        when(articleMapper.selectById(1L)).thenReturn(draft(AUTHOR_ID));

        BizException ex = assertThrows(BizException.class, () -> service.update(1L, request("抢标题")));

        assertEquals(ErrorCode.FORBIDDEN, ex.getCode());
        verify(articleMapper, never()).updateById(any(Article.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void delete_byNonOwnerUser_throws40301() {
        loginAsOther();
        when(articleMapper.selectById(1L)).thenReturn(draft(AUTHOR_ID));

        BizException ex = assertThrows(BizException.class, () -> service.delete(1L));

        assertEquals(ErrorCode.FORBIDDEN, ex.getCode());
        verify(articleMapper, never()).deleteById(any(Long.class));
    }

    @Test
    void autosave_byNonOwnerUser_throws40301() {
        loginAsOther();
        when(articleMapper.selectById(1L)).thenReturn(draft(AUTHOR_ID));

        BizException ex = assertThrows(BizException.class,
                () -> service.autosave(1L, autosaveRequest(null, null, "内容")));

        assertEquals(ErrorCode.FORBIDDEN, ex.getCode());
        verify(articleMapper, never()).updateById(any(Article.class));
    }

    // ---------- 状态机 ----------

    @Test
    void publish_rejectsPublishedState_with40901() {
        when(articleMapper.selectById(1L)).thenReturn(published(AUTHOR_ID));

        BizException ex = assertThrows(BizException.class, () -> service.publish(1L));

        assertEquals(ErrorCode.CONFLICT, ex.getCode());
        verify(articleMapper, never()).updateById(any(Article.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void publish_rejectsPendingReviewState_with40901() {
        Article pending = draft(AUTHOR_ID);
        pending.setStatus(Article.STATUS_PENDING_REVIEW);
        when(articleMapper.selectById(1L)).thenReturn(pending);

        BizException ex = assertThrows(BizException.class, () -> service.publish(1L));

        assertEquals(ErrorCode.CONFLICT, ex.getCode());
        verify(articleMapper, never()).updateById(any(Article.class));
    }

    @Test
    void publish_takedownArticle_byNormalUser_throws40301_appealGuidance() {
        loginAsUser();
        Article takedown = draft(AUTHOR_ID);
        takedown.setStatus(Article.STATUS_TAKEDOWN);
        when(articleMapper.selectById(1L)).thenReturn(takedown);

        BizException ex = assertThrows(BizException.class, () -> service.publish(1L));

        assertEquals(ErrorCode.FORBIDDEN, ex.getCode());
        verify(articleMapper, never()).updateById(any(Article.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void publish_offlineArticle_movesToPublished_withUnreviewedAndPublishedAt() {
        loginAsUser();
        Article offline = draft(AUTHOR_ID);
        offline.setStatus(Article.STATUS_OFFLINE);
        when(articleMapper.selectById(1L)).thenReturn(offline);
        when(articleMapper.updateById(any(Article.class))).thenReturn(1);
        when(categoryMapper.selectById(2L)).thenReturn(category(2L, "技术"));
        when(categoryMapper.selectByIds(anyCollection())).thenReturn(List.of(category(2L, "技术")));
        when(tagRelMapper.selectList(any())).thenReturn(List.of(rel(11L)));
        when(tagMapper.selectByIds(anyCollection())).thenReturn(List.of(tag(11L, "Java")));

        ArticleDetailDTO detail = service.publish(1L);

        assertEquals(Article.STATUS_PUBLISHED, detail.getStatus());
        assertEquals(Article.REVIEW_UNREVIEWED, detail.getReviewStatus());
        assertNotNull(detail.getPublishedAt());
        verify(eventPublisher, times(1)).send(eq("article.published"), any(ArticleEvent.class));
    }

    @Test
    void withdraw_rejectsNonPublishedState_with40901() {
        when(articleMapper.selectById(1L)).thenReturn(draft(AUTHOR_ID));

        BizException ex = assertThrows(BizException.class, () -> service.withdraw(1L));

        assertEquals(ErrorCode.CONFLICT, ex.getCode());
        verify(articleMapper, never()).updateById(any(Article.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void withdraw_movesPublishedToOffline_andSendsDeletedEvent() {
        loginAsUser();
        when(articleMapper.selectById(1L)).thenReturn(published(AUTHOR_ID));
        when(articleMapper.updateById(any(Article.class))).thenReturn(1);
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleDetailDTO detail = service.withdraw(1L);

        assertEquals(Article.STATUS_OFFLINE, detail.getStatus());
        ArgumentCaptor<ArticleEvent> captor = ArgumentCaptor.forClass(ArticleEvent.class);
        verify(eventPublisher, times(1)).send(eq("article.deleted"), captor.capture());
        assertEquals(ArticleEvent.Action.DELETED, captor.getValue().getAction());
    }

    // ---------- 整改申诉 ----------

    @Test
    void appeal_byOwner_movesTakedownToPendingReview() {
        loginAsUser();
        Article takedown = takedownArticle(AUTHOR_ID);
        when(articleMapper.selectById(1L)).thenReturn(takedown);
        when(articleMapper.updateById(any(Article.class))).thenReturn(1);
        when(categoryMapper.selectByIds(anyCollection())).thenReturn(List.of());
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleDetailDTO detail = service.appeal(1L);

        assertEquals(Article.STATUS_PENDING_REVIEW, detail.getStatus());
        verify(articleMapper).updateById(articleCaptor.capture());
        assertEquals(Article.STATUS_PENDING_REVIEW, articleCaptor.getValue().getStatus());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void appeal_byNonOwner_evenAdmin_throws40301() {
        loginAsAdmin();
        when(articleMapper.selectById(1L)).thenReturn(takedownArticle(AUTHOR_ID));

        BizException ex = assertThrows(BizException.class, () -> service.appeal(1L));

        assertEquals(ErrorCode.FORBIDDEN, ex.getCode());
        verify(articleMapper, never()).updateById(any(Article.class));
    }

    @Test
    void appeal_nonTakedownState_throws40901() {
        loginAsUser();
        when(articleMapper.selectById(1L)).thenReturn(published(AUTHOR_ID));

        BizException ex = assertThrows(BizException.class, () -> service.appeal(1L));

        assertEquals(ErrorCode.CONFLICT, ex.getCode());
    }

    // ---------- 自动保存 ----------

    @Test
    void autosave_blankTitleOnUntitledDraft_fallsBackToDefaultTitle() {
        loginAsUser();
        Article draft = draft(AUTHOR_ID);
        draft.setTitle(null);
        when(articleMapper.selectById(1L)).thenReturn(draft);
        when(articleMapper.updateById(any(Article.class))).thenReturn(1);
        when(categoryMapper.selectByIds(anyCollection())).thenReturn(List.of());
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleDetailDTO detail = service.autosave(1L, autosaveRequest("", "新摘要", "新正文"));

        assertEquals("无标题草稿", detail.getTitle());
        assertEquals("新摘要", detail.getSummary());
        assertEquals("新正文", detail.getContent());
        assertEquals(Article.STATUS_DRAFT, detail.getStatus());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void autosave_blankTitle_keepsExistingTitle() {
        loginAsUser();
        when(articleMapper.selectById(1L)).thenReturn(draft(AUTHOR_ID));
        when(articleMapper.updateById(any(Article.class))).thenReturn(1);
        when(categoryMapper.selectByIds(anyCollection())).thenReturn(List.of());
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleDetailDTO detail = service.autosave(1L, autosaveRequest(null, null, "继续写"));

        assertEquals("第一篇文章", detail.getTitle());
        assertEquals("继续写", detail.getContent());
    }

    @Test
    void autosave_publishedArticle_updatesContent_andSendsArticleUpdated() {
        loginAsUser();
        when(articleMapper.selectById(1L)).thenReturn(published(AUTHOR_ID));
        when(articleMapper.updateById(any(Article.class))).thenReturn(1);
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        service.autosave(1L, autosaveRequest("新标题", null, "修订正文"));

        assertEquals(Article.STATUS_PUBLISHED, articleMapper.selectById(1L).getStatus());
        ArgumentCaptor<ArticleEvent> captor = ArgumentCaptor.forClass(ArticleEvent.class);
        verify(eventPublisher, times(1)).send(eq("article.updated"), captor.capture());
        assertEquals("新标题", captor.getValue().getTitle());
    }

    @Test
    void autosave_publishedArticle_resetsReviewStatusToUnreviewed() {
        // P1-6：已发布文章自动保存同样重置审核态，防违规内容借自动保存绕过复审
        loginAsUser();
        Article published = published(AUTHOR_ID);
        published.setReviewStatus(Article.REVIEW_APPROVED);
        when(articleMapper.selectById(1L)).thenReturn(published);
        when(articleMapper.updateById(any(Article.class))).thenReturn(1);
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        service.autosave(1L, autosaveRequest(null, null, "自动保存正文"));

        verify(articleMapper).updateById(articleCaptor.capture());
        assertEquals(Article.REVIEW_UNREVIEWED, articleCaptor.getValue().getReviewStatus());
    }

    @Test
    void autosave_draftArticle_keepsReviewStatusUnchanged() {
        loginAsUser();
        when(articleMapper.selectById(1L)).thenReturn(draft(AUTHOR_ID));
        when(articleMapper.updateById(any(Article.class))).thenReturn(1);
        when(categoryMapper.selectByIds(anyCollection())).thenReturn(List.of());
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        service.autosave(1L, autosaveRequest(null, null, "草稿继续写"));

        verify(articleMapper).updateById(articleCaptor.capture());
        // 草稿不受影响：本来就是 UNREVIEWED，且不因保存动作触发额外审核状态变化语义
        assertEquals(Article.REVIEW_UNREVIEWED, articleCaptor.getValue().getReviewStatus());
    }

    // ---------- ArticleEvent 组装 ----------

    @Test
    void publish_sendsCompleteArticlePublishedEvent() {
        Article draft = draft(AUTHOR_ID);
        when(articleMapper.selectById(1L)).thenReturn(draft);
        when(articleMapper.updateById(any(Article.class))).thenReturn(1);
        when(categoryMapper.selectById(2L)).thenReturn(category(2L, "技术"));
        when(categoryMapper.selectByIds(anyCollection())).thenReturn(List.of(category(2L, "技术")));
        when(tagRelMapper.selectList(any())).thenReturn(List.of(rel(11L), rel(12L)));
        when(tagMapper.selectByIds(anyCollection())).thenReturn(List.of(tag(11L, "Java"), tag(12L, "Spring")));

        ArticleDetailDTO detail = service.publish(1L);

        assertEquals(Article.STATUS_PUBLISHED, detail.getStatus());
        assertEquals("技术", detail.getCategoryName());
        assertEquals(List.of("Java", "Spring"), detail.getTags());

        ArgumentCaptor<ArticleEvent> captor = ArgumentCaptor.forClass(ArticleEvent.class);
        verify(eventPublisher, times(1)).send(eq("article.published"), captor.capture());
        ArticleEvent event = captor.getValue();
        assertEquals(ArticleEvent.Action.PUBLISHED, event.getAction());
        assertEquals(1L, event.getId());
        assertEquals("第一篇文章", event.getTitle());
        assertEquals("这是摘要", event.getSummary());
        assertEquals("# 正文", event.getContent());
        assertEquals("http://img/1.png", event.getCoverUrl());
        assertEquals(AUTHOR_ID, event.getAuthorId());
        assertEquals("alice", event.getAuthorName());
        assertEquals(2L, event.getCategoryId());
        assertEquals("技术", event.getCategoryName());
        assertEquals(List.of("Java", "Spring"), event.getTags());
        // publish 会把 updated_at 刷新为当前时间（与库内 ON UPDATE 行为一致），断言晚于原值即可
        assertNotNull(event.getUpdatedAt());
        assertTrue(event.getUpdatedAt().isAfter(UPDATED_AT));
    }

    @Test
    void delete_sendsArticleDeletedEvent() {
        loginAsUser();
        when(articleMapper.selectById(1L)).thenReturn(published(AUTHOR_ID));
        when(articleMapper.deleteById(1L)).thenReturn(1);
        when(tagRelMapper.delete(any())).thenReturn(0);
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        service.delete(1L);

        verify(articleMapper).deleteById(1L);
        ArgumentCaptor<ArticleEvent> captor = ArgumentCaptor.forClass(ArticleEvent.class);
        verify(eventPublisher, times(1)).send(eq("article.deleted"), captor.capture());
        assertEquals(ArticleEvent.Action.DELETED, captor.getValue().getAction());
        assertEquals(1L, captor.getValue().getId());
    }

    // ---------- article.updated 触发条件（仅已发布） ----------

    @Test
    void update_sendsArticleUpdated_onlyWhenPublished() {
        loginAsUser();
        Article published = published(AUTHOR_ID);
        Article updatedCopy = published(AUTHOR_ID);
        updatedCopy.setTitle("新标题");
        // 第一次读取校验归属，update 后重读最新行（单测用两份快照模拟）
        when(articleMapper.selectById(1L)).thenReturn(published, updatedCopy);
        when(articleMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1);
        when(tagRelMapper.delete(any())).thenReturn(0);
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        service.update(1L, request("新标题"));

        ArgumentCaptor<ArticleEvent> captor = ArgumentCaptor.forClass(ArticleEvent.class);
        verify(eventPublisher, times(1)).send(eq("article.updated"), captor.capture());
        assertEquals(ArticleEvent.Action.UPDATED, captor.getValue().getAction());
        assertEquals("新标题", captor.getValue().getTitle());
    }

    @Test
    void update_onDraft_sendsNoEvent() {
        loginAsUser();
        when(articleMapper.selectById(1L)).thenReturn(draft(AUTHOR_ID));
        when(articleMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1);
        when(tagRelMapper.delete(any())).thenReturn(1);
        when(tagMapper.selectOne(any())).thenReturn(tag(11L, "Java"));
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleSaveRequest request = request("新标题");
        request.setTags(List.of("Java"));

        service.update(1L, request);

        verifyNoInteractions(eventPublisher);
    }

    // ---------- P1-6 / P1-7：update 乐观锁条件更新、显式置空、重置审核态 ----------

    @Test
    void update_usesVersionOptimisticLock_andExplicitlyNullsNullableFields_withoutTouchingCounters() {
        loginAsUser();
        when(articleMapper.selectById(1L)).thenReturn(published(AUTHOR_ID));
        when(articleMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1);
        when(tagRelMapper.delete(any())).thenReturn(0);
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleSaveRequest request = request("新标题");
        request.setSummary(null);       // 允许置空
        request.setCoverUrl(null);      // 允许置空
        request.setCategoryId(null);    // 允许置空
        service.update(1L, request);

        verify(articleMapper).update(org.mockito.ArgumentMatchers.isNull(), updateWrapperCaptor.capture());
        LambdaUpdateWrapper<Article> wrapper = updateWrapperCaptor.getValue();

        // WHERE 带 id + 乐观锁 version 条件，SET 显式 version+1
        String where = wrapper.getSqlSegment();
        assertTrue(where.contains("version"));
        Map<String, Object> params = ((AbstractWrapper<Article, ?, ?>) wrapper).getParamNameValuePairs();
        assertTrue(params.containsValue(0)); // eq(version, 0)
        assertTrue(params.containsValue(1)); // set(version, 0+1)

        String sqlSet = wrapper.getSqlSet();
        assertTrue(sqlSet.contains("summary"));
        assertTrue(sqlSet.contains("cover_url"));
        assertTrue(sqlSet.contains("category_id"));
        assertTrue(sqlSet.contains("version"));
        // 显式 null 赋值（summary/cover_url/category_id 均可置空）
        assertTrue(params.containsValue(null));
        // 绝不覆盖并发计数列
        assertFalse(sqlSet.contains("view_count"));
        assertFalse(sqlSet.contains("like_count"));
        assertFalse(sqlSet.contains("favorite_count"));
        assertFalse(sqlSet.contains("comment_count"));
    }

    @Test
    void update_publishedArticle_resetsReviewStatusToUnreviewed() {
        // P1-6：已发布文章编辑后重置审核态，防违规内容绕过复审
        loginAsUser();
        Article published = published(AUTHOR_ID);
        published.setReviewStatus(Article.REVIEW_APPROVED);
        when(articleMapper.selectById(1L)).thenReturn(published);
        when(articleMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1);
        when(tagRelMapper.delete(any())).thenReturn(0);
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        service.update(1L, request("改标题"));

        verify(articleMapper).update(org.mockito.ArgumentMatchers.isNull(), updateWrapperCaptor.capture());
        LambdaUpdateWrapper<Article> wrapper = updateWrapperCaptor.getValue();
        assertTrue(wrapper.getSqlSet().contains("review_status"));
        assertTrue(((AbstractWrapper<Article, ?, ?>) wrapper).getParamNameValuePairs()
                .containsValue(Article.REVIEW_UNREVIEWED));
        // 已发布编辑仍发 article.updated
        verify(eventPublisher, times(1)).send(eq("article.updated"), any(ArticleEvent.class));
    }

    @Test
    void update_concurrentModification_versionMismatch_throws40901() {
        loginAsUser();
        when(articleMapper.selectById(1L)).thenReturn(published(AUTHOR_ID));
        when(articleMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(0);

        BizException ex = assertThrows(BizException.class, () -> service.update(1L, request("并发改")));
        assertEquals(ErrorCode.CONFLICT, ex.getCode());
        verifyNoInteractions(eventPublisher);
    }

    // ---------- P1-7：restore / approve(PENDING_REVIEW) 显式置空 takedown 字段 ----------

    @Test
    void restore_usesVersionOptimisticLockWrapper_withExplicitNullTakedownSets() {
        Article takedown = takedownArticle(AUTHOR_ID);
        when(articleMapper.selectById(1L)).thenReturn(takedown);
        when(articleMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1);
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        service.restore(1L);

        verify(articleMapper).update(org.mockito.ArgumentMatchers.isNull(), updateWrapperCaptor.capture());
        LambdaUpdateWrapper<Article> wrapper = updateWrapperCaptor.getValue();
        String sqlSet = wrapper.getSqlSet();
        assertTrue(sqlSet.contains("takedown_reason"));
        assertTrue(sqlSet.contains("takedown_at"));
        assertTrue(sqlSet.contains("takedown_by"));
        assertTrue(sqlSet.contains("status"));
        assertTrue(sqlSet.contains("review_status"));
        // MP 惰性求值：先渲染 WHERE 片段才会登记条件参数
        String where = wrapper.getSqlSegment();
        assertTrue(where.contains("version"));
        Map<String, Object> params = ((AbstractWrapper<Article, ?, ?>) wrapper).getParamNameValuePairs();
        assertTrue(params.containsValue(null)); // takedown_* 显式置空
        assertTrue(params.containsValue(0));    // eq(version, 0)
        assertTrue(params.containsValue(1));    // set(version, 1)
        verify(articleMapper, never()).updateById(any(Article.class));
    }

    @Test
    void approve_pendingReview_usesWrapperAndExplicitlyClearsTakedownFields() {
        Article pending = draft(AUTHOR_ID);
        pending.setStatus(Article.STATUS_PENDING_REVIEW);
        pending.setTakedownReason("历史违规");
        pending.setTakedownAt(UPDATED_AT);
        pending.setTakedownBy(ADMIN_ID);
        when(articleMapper.selectById(1L)).thenReturn(pending);
        when(articleMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1);
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleDetailDTO detail = service.approve(1L);

        assertEquals(Article.STATUS_PUBLISHED, detail.getStatus());
        assertEquals(Article.REVIEW_APPROVED, detail.getReviewStatus());
        assertNull(detail.getTakedownReason());
        assertNull(detail.getTakedownAt());

        verify(articleMapper).update(org.mockito.ArgumentMatchers.isNull(), updateWrapperCaptor.capture());
        LambdaUpdateWrapper<Article> wrapper = updateWrapperCaptor.getValue();
        String sqlSet = wrapper.getSqlSet();
        assertTrue(sqlSet.contains("takedown_reason"));
        assertTrue(sqlSet.contains("published_at"));
        Map<String, Object> params = ((AbstractWrapper<Article, ?, ?>) wrapper).getParamNameValuePairs();
        assertTrue(params.containsValue(null));
        verify(articleMapper, never()).updateById(any(Article.class));
        verify(eventPublisher, times(1)).send(eq("article.published"), any(ArticleEvent.class));
    }

    // ---------- P1-8：标签大小写去重与并发建标签冲突 ----------

    @Test
    void update_tagsDifferOnlyByCase_dedupedToOneTagKeepingFirstCasing() {
        loginAsUser();
        when(articleMapper.selectById(1L)).thenReturn(draft(AUTHOR_ID));
        when(articleMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1);
        when(tagRelMapper.delete(any())).thenReturn(1);
        when(tagMapper.selectOne(any())).thenReturn(tag(11L, "Java"));
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleSaveRequest request = request("新标题");
        request.setTags(List.of("Java", "java", "  JAVA  ", "Java"));

        service.update(1L, request);

        // ["Java","java","JAVA"] 大小写归一后仅一次 upsert，保留首次写法 Java
        verify(tagMapper, times(1)).selectOne(any());
        ArgumentCaptor<com.blog.article.entity.ArticleTagRel> relCaptor =
                ArgumentCaptor.forClass(com.blog.article.entity.ArticleTagRel.class);
        verify(tagRelMapper, times(1)).insert(relCaptor.capture());
        assertEquals(11L, relCaptor.getValue().getTagId());
    }

    @Test
    void update_upsertTagDuplicateKeyRace_fallsBackToExistingTagWithout500() {
        loginAsUser();
        when(articleMapper.selectById(1L)).thenReturn(draft(AUTHOR_ID));
        when(articleMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1);
        // 并发场景：首次查询为空 → insert 撞唯一键 → 回查命中他人抢先写入的同名标签
        when(tagMapper.selectOne(any())).thenReturn(null).thenReturn(tag(11L, "Spring"));
        org.mockito.Mockito.doThrow(new DuplicateKeyException("uk_name"))
                .when(tagMapper).insert(any(com.blog.article.entity.ArticleTag.class));
        when(tagRelMapper.delete(any())).thenReturn(1);
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleSaveRequest request = request("新标题");
        request.setTags(List.of("Spring"));

        service.update(1L, request);

        ArgumentCaptor<com.blog.article.entity.ArticleTagRel> relCaptor =
                ArgumentCaptor.forClass(com.blog.article.entity.ArticleTagRel.class);
        verify(tagRelMapper, times(1)).insert(relCaptor.capture());
        assertEquals(11L, relCaptor.getValue().getTagId());
    }

    // ---------- P1-14：ArticleEvent 唯一 eventId ----------

    @Test
    void publish_eventCarriesUniqueEventId() {
        Article first = draft(AUTHOR_ID);
        Article second = draft(AUTHOR_ID);
        when(articleMapper.selectById(1L)).thenReturn(first);
        when(articleMapper.selectById(2L)).thenReturn(second);
        when(articleMapper.updateById(any(Article.class))).thenReturn(1);
        when(categoryMapper.selectById(2L)).thenReturn(category(2L, "技术"));
        when(categoryMapper.selectByIds(anyCollection())).thenReturn(List.of(category(2L, "技术")));
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        service.publish(1L);
        service.publish(2L);

        ArgumentCaptor<ArticleEvent> captor = ArgumentCaptor.forClass(ArticleEvent.class);
        verify(eventPublisher, times(2)).send(eq("article.published"), captor.capture());
        String firstId = captor.getAllValues().get(0).getEventId();
        String secondId = captor.getAllValues().get(1).getEventId();
        assertNotNull(firstId);
        assertNotNull(secondId);
        assertNotEquals(firstId, secondId);
        assertEquals(36, firstId.length()); // UUID
    }

    // ---------- 管理端动作 ----------

    @Test
    void adminApprove_pendingReview_restoresToPublished_andSendsEvent() {
        Article pending = draft(AUTHOR_ID);
        pending.setStatus(Article.STATUS_PENDING_REVIEW);
        when(articleMapper.selectById(1L)).thenReturn(pending);
        when(articleMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1);
        when(categoryMapper.selectByIds(anyCollection())).thenReturn(List.of());
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleDetailDTO detail = service.approve(1L);

        assertEquals(Article.REVIEW_APPROVED, detail.getReviewStatus());
        assertEquals(Article.STATUS_PUBLISHED, detail.getStatus());
        assertNotNull(detail.getPublishedAt());
        verify(eventPublisher, times(1)).send(eq("article.published"), any(ArticleEvent.class));
    }

    @Test
    void adminApprove_publishedUnreviewed_onlySetsReviewStatus_withoutEvent() {
        Article published = published(AUTHOR_ID);
        published.setReviewStatus(Article.REVIEW_UNREVIEWED);
        when(articleMapper.selectById(1L)).thenReturn(published);
        when(articleMapper.updateById(any(Article.class))).thenReturn(1);
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleDetailDTO detail = service.approve(1L);

        assertEquals(Article.REVIEW_APPROVED, detail.getReviewStatus());
        assertEquals(Article.STATUS_PUBLISHED, detail.getStatus());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void adminApprove_requiresAdmin() {
        loginAsUser();
        BizException ex = assertThrows(BizException.class, () -> service.approve(1L));
        assertEquals(ErrorCode.FORBIDDEN, ex.getCode());
        verifyNoInteractions(articleMapper, eventPublisher);
    }

    @Test
    void adminTakedown_requiresNonBlankReason() {
        BizException ex = assertThrows(BizException.class, () -> service.takedown(1L, "   "));
        assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
        verifyNoInteractions(articleMapper, eventPublisher);
    }

    @Test
    void adminTakedown_draftState_throws40901() {
        when(articleMapper.selectById(1L)).thenReturn(draft(AUTHOR_ID));

        BizException ex = assertThrows(BizException.class, () -> service.takedown(1L, "违规"));
        assertEquals(ErrorCode.CONFLICT, ex.getCode());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void adminTakedown_alreadyTakedown_isIdempotent() {
        when(articleMapper.selectById(1L)).thenReturn(takedownArticle(AUTHOR_ID));
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleDetailDTO detail = service.takedown(1L, "重试下架");
        assertEquals(Article.STATUS_TAKEDOWN, detail.getStatus());
        verify(articleMapper, never()).updateById(any(Article.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void adminTakedown_setsFields_andSendsEventWithReason() {
        when(articleMapper.selectById(1L)).thenReturn(published(AUTHOR_ID));
        when(articleMapper.updateById(any(Article.class))).thenReturn(1);
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleDetailDTO detail = service.takedown(1L, "涉敏感内容");

        assertEquals(Article.STATUS_TAKEDOWN, detail.getStatus());
        assertEquals(Article.REVIEW_REJECTED, detail.getReviewStatus());
        assertEquals("涉敏感内容", detail.getTakedownReason());
        assertNotNull(detail.getTakedownAt());

        verify(articleMapper).updateById(articleCaptor.capture());
        Article saved = articleCaptor.getValue();
        assertEquals(ADMIN_ID, saved.getTakedownBy());

        ArgumentCaptor<ArticleEvent> captor = ArgumentCaptor.forClass(ArticleEvent.class);
        verify(eventPublisher, times(1)).send(eq("article.takedown"), captor.capture());
        assertEquals(ArticleEvent.Action.TAKEDOWN, captor.getValue().getAction());
        assertEquals("涉敏感内容", captor.getValue().getReason());
    }

    @Test
    void adminRestore_takedownToPublished_clearsTakedownFields_andSendsEvent() {
        Article takedown = takedownArticle(AUTHOR_ID);
        when(articleMapper.selectById(1L)).thenReturn(takedown);
        when(articleMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1);
        when(categoryMapper.selectByIds(anyCollection())).thenReturn(List.of());
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleDetailDTO detail = service.restore(1L);

        assertEquals(Article.STATUS_PUBLISHED, detail.getStatus());
        assertEquals(Article.REVIEW_APPROVED, detail.getReviewStatus());
        assertNull(detail.getTakedownReason());
        assertNull(detail.getTakedownAt());
        verify(eventPublisher, times(1)).send(eq("article.published"), any(ArticleEvent.class));
    }

    @Test
    void adminRestore_draftState_throws40901() {
        when(articleMapper.selectById(1L)).thenReturn(draft(AUTHOR_ID));

        BizException ex = assertThrows(BizException.class, () -> service.restore(1L));

        assertEquals(ErrorCode.CONFLICT, ex.getCode());
        verify(articleMapper, never()).updateById(any(Article.class));
    }

    // ---------- 详情可见性与互动富化 ----------

    @Test
    void getDetail_hidesUnpublishedArticleFromGuest_with40401() {
        when(articleMapper.selectById(1L)).thenReturn(draft(AUTHOR_ID));
        UserContext.clear(); // 匿名访客

        BizException ex = assertThrows(BizException.class, () -> service.getDetail(1L));

        assertEquals(ErrorCode.NOT_FOUND, ex.getCode());
    }

    @Test
    void getDetail_loggedIn_enrichesLikedFavoritedFollowedAuthor() {
        loginAsUser();
        when(articleMapper.selectById(1L)).thenReturn(published(AUTHOR_ID));
        when(interactionClient.batchArticleStatus(AUTHOR_ID, List.of(1L))).thenReturn(Result.ok(Map.of(
                1L, new InteractionStatusDTO(true, false, 3L, 1L))));
        when(interactionClient.batchAuthorStats(AUTHOR_ID, List.of(AUTHOR_ID))).thenReturn(Result.ok(Map.of(
                AUTHOR_ID, new AuthorStatsDTO(AUTHOR_ID, 1L, 10L, 3L, 1L, 2L, 5L, 1L, true))));
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleDetailDTO detail = service.getDetail(1L);

        assertEquals(Boolean.TRUE, detail.getLiked());
        assertEquals(Boolean.FALSE, detail.getFavorited());
        assertEquals(Boolean.TRUE, detail.getFollowedAuthor());
    }

    @Test
    void getDetail_interactionServiceDown_degradesToFalse() {
        loginAsUser();
        when(articleMapper.selectById(1L)).thenReturn(published(AUTHOR_ID));
        when(interactionClient.batchArticleStatus(anyLong(), any())).thenThrow(new RuntimeException("down"));
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleDetailDTO detail = service.getDetail(1L);

        assertEquals(Boolean.FALSE, detail.getLiked());
        assertEquals(Boolean.FALSE, detail.getFavorited());
        assertEquals(Boolean.FALSE, detail.getFollowedAuthor());
    }

    @Test
    void getDetail_guest_fillsFalseInteractionFlags_withoutFeignCalls() {
        UserContext.clear();
        when(articleMapper.selectById(1L)).thenReturn(published(AUTHOR_ID));
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleDetailDTO detail = service.getDetail(1L);

        assertEquals(Boolean.FALSE, detail.getLiked());
        assertEquals(Boolean.FALSE, detail.getFavorited());
        assertEquals(Boolean.FALSE, detail.getFollowedAuthor());
        verifyNoInteractions(interactionClient);
    }

    @Test
    void getDetail_redisUnavailable_degradesWithoutFailing() {
        when(articleMapper.selectById(1L)).thenReturn(published(AUTHOR_ID));
        when(redisTemplate.opsForValue()).thenThrow(new RuntimeException("redis down"));
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleDetailDTO detail = service.getDetail(1L);

        assertEquals(1L, detail.getId());
        assertEquals(Article.STATUS_PUBLISHED, detail.getStatus());
        assertEquals(0L, detail.getViewCount());
    }

    @Test
    void getDetail_enrichesAuthorNicknameAndAvatar() {
        UserContext.clear();
        when(articleMapper.selectById(1L)).thenReturn(published(AUTHOR_ID));
        when(tagRelMapper.selectList(any())).thenReturn(List.of());
        when(userClient.batchGetByIds(List.of(AUTHOR_ID))).thenReturn(Result.ok(Map.of(
                AUTHOR_ID, new UserInfoDTO(AUTHOR_ID, "alice", "爱丽丝", "http://a/7.png", null, "USER", null))));

        ArticleDetailDTO detail = service.getDetail(1L);

        assertEquals("alice", detail.getAuthorName());
        assertEquals("爱丽丝", detail.getAuthorNickname());
        assertEquals("http://a/7.png", detail.getAuthorAvatar());
    }

    @Test
    void getDetail_userServiceDown_degradesAuthorFieldsToNull() {
        UserContext.clear();
        when(articleMapper.selectById(1L)).thenReturn(published(AUTHOR_ID));
        when(tagRelMapper.selectList(any())).thenReturn(List.of());
        when(userClient.batchGetByIds(any())).thenThrow(new RuntimeException("user down"));

        ArticleDetailDTO detail = service.getDetail(1L);

        assertEquals("alice", detail.getAuthorName());
        assertNull(detail.getAuthorNickname());
        assertNull(detail.getAuthorAvatar());
    }

    @Test
    void getDetail_blankAuthorNickname_fallsBackToUsernameAndKeepsAvatar() {
        UserContext.clear();
        when(articleMapper.selectById(1L)).thenReturn(published(AUTHOR_ID));
        when(tagRelMapper.selectList(any())).thenReturn(List.of());
        when(userClient.batchGetByIds(List.of(AUTHOR_ID))).thenReturn(Result.ok(Map.of(
                AUTHOR_ID, new UserInfoDTO(AUTHOR_ID, "alice", "   ", "http://a/7.png", null, "USER", null))));

        ArticleDetailDTO detail = service.getDetail(1L);

        assertEquals("alice", detail.getAuthorNickname());
        assertEquals("http://a/7.png", detail.getAuthorAvatar());
    }

    @Test
    void getDetail_blankAvatarUrl_normalizesToNull() {
        UserContext.clear();
        when(articleMapper.selectById(1L)).thenReturn(published(AUTHOR_ID));
        when(tagRelMapper.selectList(any())).thenReturn(List.of());
        when(userClient.batchGetByIds(List.of(AUTHOR_ID))).thenReturn(Result.ok(Map.of(
                AUTHOR_ID, new UserInfoDTO(AUTHOR_ID, "alice", "爱丽丝", "   ", null, "USER", null))));

        ArticleDetailDTO detail = service.getDetail(1L);

        assertEquals("爱丽丝", detail.getAuthorNickname());
        assertNull(detail.getAuthorAvatar());
    }

    @Test
    void getDetail_nullAuthorId_skipsUserLookupWithoutNpe() {
        UserContext.clear();
        Article article = published(AUTHOR_ID);
        article.setAuthorId(null);
        when(articleMapper.selectById(1L)).thenReturn(article);
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        ArticleDetailDTO detail = service.getDetail(1L);

        assertNull(detail.getAuthorNickname());
        assertNull(detail.getAuthorAvatar());
        verifyNoInteractions(userClient);
    }

    @Test
    void listAdmin_batchEnrichesAuthorNicknameAndAvatar() {
        Article first = published(AUTHOR_ID);
        Article second = published(OTHER_ID);
        second.setId(2L);
        second.setAuthorName("bob");
        when(articleMapper.selectAdminList(0L, 10, null, null, null, null)).thenReturn(List.of(first, second));
        when(articleMapper.countAdminList(null, null, null, null)).thenReturn(2L);
        when(tagRelMapper.selectList(any())).thenReturn(List.of());
        when(userClient.batchGetByIds(List.of(AUTHOR_ID, OTHER_ID))).thenReturn(Result.ok(Map.of(
                AUTHOR_ID, new UserInfoDTO(AUTHOR_ID, "alice", "爱丽丝", "http://a/7.png", null, "USER", null),
                OTHER_ID, new UserInfoDTO(OTHER_ID, "bob", "鲍勃", "http://a/8.png", null, "USER", null))));

        PageResult<ArticleDetailDTO> result = service.listAdmin(1, 10, null, null, null, null);

        assertEquals(2L, result.getTotal());
        assertEquals("爱丽丝", result.getList().get(0).getAuthorNickname());
        assertEquals("http://a/7.png", result.getList().get(0).getAuthorAvatar());
        assertEquals("鲍勃", result.getList().get(1).getAuthorNickname());
        assertEquals("http://a/8.png", result.getList().get(1).getAuthorAvatar());
        verify(userClient, times(1)).batchGetByIds(List.of(AUTHOR_ID, OTHER_ID));
    }

    // ---------- 公开列表与作者富化 ----------

    @Test
    void listPublic_hotSort_passesSortKeyToMapper() {
        when(articleMapper.selectPublicList(0L, 10, null, null, null, null, "hot")).thenReturn(List.of());
        when(articleMapper.countPublicList(null, null, null, null)).thenReturn(0L);

        PageResult<ArticleCardDTO> result = service.listPublic(1, 10, null, null, null, null, "hot");

        assertEquals(0L, result.getTotal());
        verify(articleMapper).selectPublicList(0L, 10, null, null, null, null, "hot");
    }

    @Test
    void listPublic_enrichesAuthorNicknameAndAvatar_withFallbackToAuthorName() {
        Article row = published(AUTHOR_ID);
        when(articleMapper.selectPublicList(0L, 10, null, null, null, AUTHOR_ID, "latest")).thenReturn(List.of(row));
        when(articleMapper.countPublicList(null, null, null, AUTHOR_ID)).thenReturn(1L);
        when(tagRelMapper.selectList(any())).thenReturn(List.of());
        when(userClient.batchGetByIds(List.of(AUTHOR_ID))).thenReturn(Result.ok(Map.of(
                AUTHOR_ID, new UserInfoDTO(AUTHOR_ID, "alice", "爱丽丝", "http://a/7.png", null, "USER", null))));

        PageResult<ArticleCardDTO> result = service.listPublic(1, 10, null, null, null, AUTHOR_ID, "latest");

        assertEquals(1, result.getList().size());
        assertEquals("爱丽丝", result.getList().get(0).getAuthorNickname());
        assertEquals("http://a/7.png", result.getList().get(0).getAuthorAvatar());
    }

    @Test
    void listPublic_userServiceDown_degradesToAuthorName() {
        Article row = published(AUTHOR_ID);
        when(articleMapper.selectPublicList(0L, 10, null, null, null, AUTHOR_ID, "latest")).thenReturn(List.of(row));
        when(articleMapper.countPublicList(null, null, null, AUTHOR_ID)).thenReturn(1L);
        when(tagRelMapper.selectList(any())).thenReturn(List.of());
        when(userClient.batchGetByIds(any())).thenThrow(new RuntimeException("down"));

        PageResult<ArticleCardDTO> result = service.listPublic(1, 10, null, null, null, AUTHOR_ID, "latest");

        assertEquals(1, result.getList().size());
        assertNull(result.getList().get(0).getAuthorNickname());
        assertEquals("alice", result.getList().get(0).getAuthorName());
    }

    // ---------- 创作者中心 ----------

    @Test
    void listMy_queriesCurrentUserAcrossStatuses() {
        loginAsUser();
        when(articleMapper.selectMyList(0L, 10, AUTHOR_ID, null, null)).thenReturn(List.of());
        when(articleMapper.countMyList(AUTHOR_ID, null, null)).thenReturn(0L);

        PageResult<ArticleCardDTO> result = service.listMy(1, 10, null, null);

        assertEquals(0L, result.getTotal());
        verify(articleMapper).selectMyList(0L, 10, AUTHOR_ID, null, null);
    }

    @Test
    void myStats_aggregatesCreatorStats_withFollowerCount() {
        loginAsUser();
        ArticleAuthorAggregateRow row = new ArticleAuthorAggregateRow();
        row.setArticleCount(4L);
        row.setPublishedCount(2L);
        row.setDraftCount(1L);
        row.setOfflineCount(1L);
        row.setTakedownCount(0L);
        row.setPendingReviewCount(0L);
        row.setTotalViews(100L);
        row.setTotalLikes(20L);
        row.setTotalFavorites(5L);
        row.setTotalComments(8L);
        when(articleMapper.selectAuthorAllStats(AUTHOR_ID)).thenReturn(row);
        when(interactionClient.batchAuthorStats(null, List.of(AUTHOR_ID))).thenReturn(Result.ok(Map.of(
                AUTHOR_ID, new AuthorStatsDTO(AUTHOR_ID, 2L, 100L, 20L, 5L, 8L, 12L, 3L, false))));

        CreatorStatsDTO stats = service.myStats();

        assertEquals(4L, stats.getTotalArticles());
        assertEquals(2L, stats.getPublishedCount());
        assertEquals(1L, stats.getDraftCount());
        assertEquals(1L, stats.getOfflineCount());
        assertEquals(0L, stats.getTakedownCount());
        assertEquals(100L, stats.getTotalViews());
        assertEquals(20L, stats.getTotalLikes());
        assertEquals(5L, stats.getTotalFavorites());
        assertEquals(8L, stats.getTotalComments());
        assertEquals(12L, stats.getFollowerCount());
    }

    @Test
    void myStats_noArticles_returnsZeros() {
        loginAsUser();
        when(articleMapper.selectAuthorAllStats(AUTHOR_ID)).thenReturn(null);
        when(interactionClient.batchAuthorStats(null, List.of(AUTHOR_ID))).thenReturn(Result.ok(Map.of()));

        CreatorStatsDTO stats = service.myStats();

        assertEquals(0L, stats.getTotalArticles());
        assertEquals(0L, stats.getTotalViews());
        assertEquals(0L, stats.getFollowerCount());
    }

    @Test
    void myStats_interactionServiceDown_degradesFollowerCountToZero() {
        loginAsUser();
        when(articleMapper.selectAuthorAllStats(AUTHOR_ID)).thenReturn(null);
        when(interactionClient.batchAuthorStats(null, List.of(AUTHOR_ID))).thenThrow(new RuntimeException("down"));

        CreatorStatsDTO stats = service.myStats();

        assertEquals(0L, stats.getFollowerCount());
    }

    // ---------- 关注动态 ----------

    @Test
    void listFollowing_emptyFollowingIds_returnsEmptyPage_withoutDbQuery() {
        loginAsUser();
        when(interactionClient.listFollowingIds(AUTHOR_ID)).thenReturn(Result.ok(List.of()));

        PageResult<ArticleCardDTO> result = service.listFollowing(1, 10);

        assertEquals(0L, result.getTotal());
        verify(articleMapper, never()).selectFollowingList(anyLong(), org.mockito.ArgumentMatchers.anyInt(), any());
    }

    @Test
    void listFollowing_interactionServiceDown_degradesToEmptyPage() {
        loginAsUser();
        when(interactionClient.listFollowingIds(AUTHOR_ID)).thenThrow(new RuntimeException("down"));

        PageResult<ArticleCardDTO> result = service.listFollowing(1, 10);

        assertEquals(0L, result.getTotal());
    }

    @Test
    void listFollowing_withFollowingIds_returnsCards() {
        loginAsUser();
        when(interactionClient.listFollowingIds(AUTHOR_ID)).thenReturn(Result.ok(List.of(OTHER_ID)));
        when(articleMapper.selectFollowingList(0L, 10, List.of(OTHER_ID))).thenReturn(List.of(published(OTHER_ID)));
        when(articleMapper.countFollowingList(List.of(OTHER_ID))).thenReturn(1L);
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        PageResult<ArticleCardDTO> result = service.listFollowing(1, 10);

        assertEquals(1L, result.getTotal());
        assertEquals(OTHER_ID, result.getList().get(0).getAuthorId());
    }

    // ---------- 热门作者 ----------

    @Test
    void hotAuthors_enrichesUsers_filtersBannedAndFillsFollowerCount() {
        ArticleAuthorAggregateRow r1 = aggregate(AUTHOR_ID, 5L, 300L, 20L);
        ArticleAuthorAggregateRow r2 = aggregate(OTHER_ID, 2L, 50L, 3L);
        when(articleMapper.selectHotAuthorAggregates(5)).thenReturn(List.of(r1, r2));
        when(userClient.batchGetByIds(List.of(AUTHOR_ID, OTHER_ID))).thenReturn(Result.ok(Map.of(
                AUTHOR_ID, new UserInfoDTO(AUTHOR_ID, "alice", "爱丽丝", "http://a/7.png", "简介", "USER", null),
                OTHER_ID, bannedUser())));
        when(interactionClient.batchAuthorStats(ADMIN_ID, List.of(AUTHOR_ID, OTHER_ID))).thenReturn(Result.ok(Map.of(
                AUTHOR_ID, new AuthorStatsDTO(AUTHOR_ID, 5L, 300L, 20L, 0L, 0L, 42L, 0L, false))));

        List<com.blog.contract.dto.HotAuthorDTO> authors = service.hotAuthors(5);

        assertEquals(1, authors.size());
        assertEquals(AUTHOR_ID, authors.get(0).getUserId());
        assertEquals("爱丽丝", authors.get(0).getNickname());
        assertEquals(42L, authors.get(0).getFollowerCount());
        assertEquals(Boolean.FALSE, authors.get(0).getFollowed());
        assertEquals(20L, authors.get(0).getTotalLikes());
    }

    @Test
    void hotAuthors_missingUserEntry_skipsAuthor() {
        ArticleAuthorAggregateRow r1 = aggregate(AUTHOR_ID, 5L, 300L, 20L);
        when(articleMapper.selectHotAuthorAggregates(5)).thenReturn(List.of(r1));
        when(userClient.batchGetByIds(List.of(AUTHOR_ID))).thenReturn(Result.ok(Map.of()));
        when(interactionClient.batchAuthorStats(ADMIN_ID, List.of(AUTHOR_ID))).thenReturn(Result.ok(Map.of()));

        List<com.blog.contract.dto.HotAuthorDTO> authors = service.hotAuthors(5);

        assertTrue(authors.isEmpty());
    }

    // ---------- internal 接口 ----------

    @Test
    void getInternalById_fillsAuthorIdAndIndexFields() {
        when(articleMapper.selectById(1L)).thenReturn(published(AUTHOR_ID));
        when(userClient.batchGetByIds(List.of(AUTHOR_ID))).thenReturn(Result.ok(Map.of(
                AUTHOR_ID, new UserInfoDTO(AUTHOR_ID, "alice", "爱丽丝", "http://a/7.png", null, "USER", null))));

        ArticleIndexDTO dto = service.getInternalById(1L);

        assertEquals(1L, dto.getId());
        assertEquals(AUTHOR_ID, dto.getAuthorId());
        assertEquals("alice", dto.getAuthorName());
        assertEquals("爱丽丝", dto.getAuthorNickname());
        assertEquals("http://a/7.png", dto.getAuthorAvatar());
        assertEquals(0L, dto.getViewCount());
        assertNotNull(dto.getUpdatedAt());
    }

    @Test
    void listPublishedInternal_fillsAuthorIdOnEveryRow() {
        when(articleMapper.selectPublishedForIndex(0, 10)).thenReturn(List.of(published(AUTHOR_ID)));
        when(articleMapper.countPublishedForIndex()).thenReturn(1L);
        when(userClient.batchGetByIds(List.of(AUTHOR_ID))).thenReturn(Result.ok(Map.of()));

        PageResult<ArticleIndexDTO> result = service.listPublishedInternal(1, 10);

        assertEquals(1L, result.getTotal());
        assertEquals(1, result.getList().size());
        assertEquals(AUTHOR_ID, result.getList().get(0).getAuthorId());
    }

    @Test
    void batchCards_returnsOnlyPublishedCards() {
        when(articleMapper.selectPublishedByIds(List.of(1L, 2L))).thenReturn(List.of(published(AUTHOR_ID)));
        when(tagRelMapper.selectList(any())).thenReturn(List.of());

        List<ArticleCardDTO> cards = service.batchCards(List.of(1L, 2L));

        assertEquals(1, cards.size());
        assertEquals(1L, cards.get(0).getId());
    }

    @Test
    void batchCards_emptyInput_returnsEmptyList_withoutQuery() {
        assertTrue(service.batchCards(List.of()).isEmpty());
        verify(articleMapper, never()).selectPublishedByIds(any());
    }

    @Test
    void authorStats_returnsPublishedAggregates() {
        ArticleAuthorAggregateRow row = aggregate(AUTHOR_ID, 5L, 300L, 20L);
        row.setTotalFavorites(7L);
        row.setTotalComments(9L);
        when(articleMapper.selectAuthorPublishedStats(AUTHOR_ID)).thenReturn(row);

        com.blog.contract.dto.AuthorStatsDTO stats = service.authorStats(AUTHOR_ID);

        assertEquals(AUTHOR_ID, stats.getUserId());
        assertEquals(5L, stats.getArticleCount());
        assertEquals(300L, stats.getTotalViews());
        assertEquals(20L, stats.getTotalLikes());
        assertEquals(7L, stats.getTotalFavorites());
        assertEquals(9L, stats.getTotalComments());
    }

    @Test
    void authorStats_noPublishedArticles_returnsZeros() {
        when(articleMapper.selectAuthorPublishedStats(AUTHOR_ID)).thenReturn(null);

        com.blog.contract.dto.AuthorStatsDTO stats = service.authorStats(AUTHOR_ID);

        assertEquals(0L, stats.getArticleCount());
        assertEquals(0L, stats.getTotalViews());
    }

    @Test
    void platformStats_returnsStatusAggregates() {
        ArticleStatusStatsRow row = new ArticleStatusStatsRow();
        row.setArticleTotal(10L);
        row.setPublishedTotal(6L);
        row.setDraftTotal(2L);
        row.setOfflineTotal(1L);
        row.setTakedownTotal(1L);
        row.setPendingReviewTotal(1L);
        row.setUnreviewedTotal(2L);
        row.setTotalViews(1000L);
        when(articleMapper.selectStatusStats()).thenReturn(row);

        com.blog.contract.dto.ArticlePlatformStatsDTO stats = service.platformStats();

        assertEquals(10L, stats.getArticleTotal());
        assertEquals(6L, stats.getPublishedTotal());
        assertEquals(2L, stats.getDraftTotal());
        assertEquals(1L, stats.getOfflineTotal());
        assertEquals(1L, stats.getTakedownTotal());
        assertEquals(1L, stats.getPendingReviewTotal());
        assertEquals(2L, stats.getUnreviewedTotal());
        assertEquals(1000L, stats.getTotalViews());
    }

    // ---------- 测试数据 ----------

    private Article draft(Long authorId) {
        Article article = new Article();
        article.setId(1L);
        article.setTitle("第一篇文章");
        article.setSummary("这是摘要");
        article.setContent("# 正文");
        article.setCoverUrl("http://img/1.png");
        article.setAuthorId(authorId);
        article.setAuthorName("alice");
        article.setCategoryId(2L);
        article.setStatus(Article.STATUS_DRAFT);
        article.setReviewStatus(Article.REVIEW_UNREVIEWED);
        article.setTop(0);
        article.setViewCount(5L);
        article.setLikeCount(0L);
        article.setFavoriteCount(0L);
        article.setCommentCount(0L);
        article.setDeleted(0);
        article.setVersion(0);
        article.setCreatedAt(UPDATED_AT.minusDays(1));
        article.setUpdatedAt(UPDATED_AT);
        return article;
    }

    private Article published(Long authorId) {
        Article article = new Article();
        article.setId(1L);
        article.setTitle("已发布文章");
        article.setContent("正文");
        article.setAuthorId(authorId);
        article.setAuthorName("alice");
        article.setStatus(Article.STATUS_PUBLISHED);
        article.setReviewStatus(Article.REVIEW_UNREVIEWED);
        article.setTop(0);
        article.setViewCount(0L);
        article.setLikeCount(0L);
        article.setFavoriteCount(0L);
        article.setCommentCount(0L);
        article.setDeleted(0);
        article.setVersion(0);
        article.setPublishedAt(UPDATED_AT);
        article.setUpdatedAt(UPDATED_AT);
        return article;
    }

    private Article takedownArticle(Long authorId) {
        Article article = draft(authorId);
        article.setStatus(Article.STATUS_TAKEDOWN);
        article.setReviewStatus(Article.REVIEW_REJECTED);
        article.setTakedownReason("违规内容");
        article.setTakedownAt(UPDATED_AT);
        article.setTakedownBy(ADMIN_ID);
        return article;
    }

    private ArticleAuthorAggregateRow aggregate(Long authorId, long articleCount, long views, long likes) {
        ArticleAuthorAggregateRow row = new ArticleAuthorAggregateRow();
        row.setAuthorId(authorId);
        row.setArticleCount(articleCount);
        row.setTotalViews(views);
        row.setTotalLikes(likes);
        return row;
    }

    private UserInfoDTO bannedUser() {
        UserInfoDTO user = new UserInfoDTO(OTHER_ID, "mallory", "坏人", null, null, "USER", null);
        user.setStatus("BANNED");
        return user;
    }

    private ArticleCategory category(long id, String name) {
        ArticleCategory category = new ArticleCategory();
        category.setId(id);
        category.setName(name);
        return category;
    }

    private ArticleTagRel rel(long tagId) {
        ArticleTagRel rel = new ArticleTagRel();
        rel.setTagId(tagId);
        rel.setArticleId(1L);
        return rel;
    }

    private ArticleTag tag(long id, String name) {
        ArticleTag tag = new ArticleTag();
        tag.setId(id);
        tag.setName(name);
        return tag;
    }

    private ArticleSaveRequest request(String title) {
        ArticleSaveRequest request = new ArticleSaveRequest();
        request.setTitle(title);
        request.setContent("新正文");
        return request;
    }

    private com.blog.article.dto.ArticleAutosaveRequest autosaveRequest(String title, String summary, String content) {
        com.blog.article.dto.ArticleAutosaveRequest request = new com.blog.article.dto.ArticleAutosaveRequest();
        request.setTitle(title);
        request.setSummary(summary);
        request.setContent(content);
        return request;
    }
}
