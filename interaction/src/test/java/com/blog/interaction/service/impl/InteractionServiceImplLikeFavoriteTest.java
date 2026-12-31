package com.blog.interaction.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.blog.common.core.BizException;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.ArticleCardDTO;
import com.blog.contract.dto.ArticleIndexDTO;
import com.blog.contract.dto.InteractionStatusDTO;
import com.blog.contract.event.InteractionEvent;
import com.blog.contract.feign.ArticleInternalClient;
import com.blog.contract.feign.CommentInternalClient;
import com.blog.contract.feign.UserClient;
import com.blog.interaction.entity.ArticleFavorite;
import com.blog.interaction.entity.ArticleLike;
import com.blog.interaction.entity.ContentReport;
import com.blog.interaction.entity.UserFollow;
import com.blog.interaction.mapper.ArticleFavoriteMapper;
import com.blog.interaction.mapper.ArticleLikeMapper;
import com.blog.interaction.mapper.ContentReportMapper;
import com.blog.interaction.mapper.UserFollowMapper;
import com.blog.interaction.mq.InteractionEventPublisher;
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

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 点赞/收藏/互动态/收藏列表的纯 Mockito 单测（不连 MySQL/MQ/Feign）。 */
@ExtendWith(MockitoExtension.class)
class InteractionServiceImplLikeFavoriteTest {

    private static final long USER_ID = 7L;
    private static final long AUTHOR_ID = 5L;
    private static final long ARTICLE_ID = 100L;

    @Mock
    private ArticleLikeMapper articleLikeMapper;
    @Mock
    private ArticleFavoriteMapper articleFavoriteMapper;
    @Mock
    private UserFollowMapper userFollowMapper;
    @Mock
    private ContentReportMapper contentReportMapper;
    @Mock
    private ArticleInternalClient articleInternalClient;
    @Mock
    private CommentInternalClient commentInternalClient;
    @Mock
    private UserClient userClient;
    @Mock
    private InteractionEventPublisher eventPublisher;

    @Captor
    private ArgumentCaptor<ArticleLike> likeCaptor;
    @Captor
    private ArgumentCaptor<ArticleFavorite> favoriteCaptor;
    @Captor
    private ArgumentCaptor<InteractionEvent> eventCaptor;

    private InteractionServiceImpl interactionService;

    @BeforeAll
    static void initMybatisPlusLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        assistant.setCurrentNamespace("com.blog.interaction.mapper.ArticleLikeMapper");
        TableInfoHelper.initTableInfo(assistant, ArticleLike.class);
        TableInfoHelper.initTableInfo(assistant, ArticleFavorite.class);
        TableInfoHelper.initTableInfo(assistant, UserFollow.class);
        TableInfoHelper.initTableInfo(assistant, ContentReport.class);
    }

    @BeforeEach
    void setUp() {
        interactionService = new InteractionServiceImpl(articleLikeMapper, articleFavoriteMapper,
                userFollowMapper, contentReportMapper, articleInternalClient, commentInternalClient,
                userClient, eventPublisher);
    }

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    private void loginAsUser() {
        UserContext.set(new UserContext.UserPrincipal(USER_ID, "bob", "USER"));
    }

    private static ArticleIndexDTO article(long id, long authorId, String title) {
        ArticleIndexDTO dto = new ArticleIndexDTO();
        dto.setId(id);
        dto.setAuthorId(authorId);
        dto.setTitle(title);
        dto.setStatus("PUBLISHED");
        return dto;
    }

    private static ArticleIndexDTO article(long id, long authorId, String title, String status) {
        ArticleIndexDTO dto = article(id, authorId, title);
        dto.setStatus(status);
        return dto;
    }

    /** 按条件区分 selectCount：含当前用户 ID 的 wrapper 是"我是否点过赞"查询，其余为文章总数。 */
    private void stubLikeCounts(long articleTotal, long mine) {
        when(articleLikeMapper.selectCount(any())).thenAnswer(inv -> {
            java.util.Collection<Object> values = wrapperValues(inv.getArgument(0));
            return values.contains(USER_ID) ? mine : articleTotal;
        });
    }

    private void stubFavoriteCounts(long articleTotal, long mine) {
        when(articleFavoriteMapper.selectCount(any())).thenAnswer(inv -> {
            java.util.Collection<Object> values = wrapperValues(inv.getArgument(0));
            return values.contains(USER_ID) ? mine : articleTotal;
        });
    }

    @SuppressWarnings("unchecked")
    private static java.util.Collection<Object> wrapperValues(Wrapper<?> wrapper) {
        if (wrapper == null) {
            return Set.of();
        }
        return ((AbstractWrapper<Object, ?, ?>) wrapper).getParamNameValuePairs().values();
    }

    // ------------------------------------------------------------ 点赞

    @Test
    void like_insertsLikeWithAuthorAndPublishesLikedEventWithExactCount() {
        loginAsUser();
        when(articleInternalClient.getById(ARTICLE_ID))
                .thenReturn(Result.ok(article(ARTICLE_ID, AUTHOR_ID, "Hello")));
        when(articleLikeMapper.insert(any(ArticleLike.class))).thenReturn(1);
        stubLikeCounts(1L, 1L);
        stubFavoriteCounts(0L, 0L);

        InteractionStatusDTO status = interactionService.likeArticle(ARTICLE_ID);

        verify(articleLikeMapper).insert(likeCaptor.capture());
        ArticleLike like = likeCaptor.getValue();
        assertThat(like.getUserId()).isEqualTo(USER_ID);
        assertThat(like.getArticleId()).isEqualTo(ARTICLE_ID);
        assertThat(like.getAuthorId()).isEqualTo(AUTHOR_ID);
        assertThat(like.getCreatedAt()).isNotNull();

        verify(eventPublisher).publish(eventCaptor.capture());
        InteractionEvent event = eventCaptor.getValue();
        assertThat(event.getAction()).isEqualTo(InteractionEvent.Action.LIKED);
        assertThat(event.getActorId()).isEqualTo(USER_ID);
        assertThat(event.getActorName()).isEqualTo("bob");
        assertThat(event.getTargetUserId()).isEqualTo(AUTHOR_ID);
        assertThat(event.getArticleId()).isEqualTo(ARTICLE_ID);
        assertThat(event.getArticleTitle()).isEqualTo("Hello");
        assertThat(event.getCurrentCount()).isEqualTo(1L);
        assertThat(event.getOccurredAt()).isNotNull();

        assertThat(status.getLiked()).isTrue();
        assertThat(status.getFavorited()).isFalse();
        assertThat(status.getLikeCount()).isEqualTo(1L);
        assertThat(status.getFavoriteCount()).isEqualTo(0L);
    }

    @Test
    void like_requiresLogin40101() {
        assertThatThrownBy(() -> interactionService.likeArticle(ARTICLE_ID))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40101);
        verifyNoInteractions(articleInternalClient, articleLikeMapper, eventPublisher);
    }

    @Test
    void like_missingArticle40401() {
        loginAsUser();
        when(articleInternalClient.getById(ARTICLE_ID)).thenReturn(Result.fail(40401, "文章不存在"));

        assertThatThrownBy(() -> interactionService.likeArticle(ARTICLE_ID))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40401);
        verify(articleLikeMapper, never()).insert(any(ArticleLike.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void like_articleServiceUnavailable40401() {
        loginAsUser();
        when(articleInternalClient.getById(ARTICLE_ID)).thenThrow(new RuntimeException("connection refused"));

        assertThatThrownBy(() -> interactionService.likeArticle(ARTICLE_ID))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40401);
        verify(articleLikeMapper, never()).insert(any(ArticleLike.class));
    }

    @Test
    void like_nonPublishedArticleBlocked_with40401() {
        // P1-5：非 PUBLISHED 文章全链路拦截写入互动，防 IDOR/存在性探测
        loginAsUser();
        for (String hidden : List.of("DRAFT", "OFFLINE", "TAKEDOWN", "PENDING_REVIEW")) {
            when(articleInternalClient.getById(ARTICLE_ID))
                    .thenReturn(Result.ok(article(ARTICLE_ID, AUTHOR_ID, "Hello", hidden)));

            assertThatThrownBy(() -> interactionService.likeArticle(ARTICLE_ID))
                    .as("文章状态 %s 必须禁止点赞", hidden)
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).getCode())
                    .isEqualTo(40401);
        }
        verify(articleLikeMapper, never()).insert(any(ArticleLike.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void favorite_nonPublishedArticleBlocked_with40401() {
        loginAsUser();
        when(articleInternalClient.getById(ARTICLE_ID))
                .thenReturn(Result.ok(article(ARTICLE_ID, AUTHOR_ID, "Hello", "TAKEDOWN")));

        assertThatThrownBy(() -> interactionService.favoriteArticle(ARTICLE_ID))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40401);
        verify(articleFavoriteMapper, never()).insert(any(ArticleFavorite.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void unlike_stillAllowedForNonPublishedArticle_historyInteractionCleanup() {
        // 取消互动保持允许：文章下架/删除后仍应可移除历史点赞
        loginAsUser();
        ArticleLike existing = new ArticleLike();
        existing.setUserId(USER_ID);
        existing.setArticleId(ARTICLE_ID);
        existing.setAuthorId(AUTHOR_ID);
        when(articleInternalClient.getById(ARTICLE_ID))
                .thenReturn(Result.ok(article(ARTICLE_ID, AUTHOR_ID, "Hello", "OFFLINE")));
        when(articleLikeMapper.selectOne(any())).thenReturn(existing);
        when(articleLikeMapper.delete(any())).thenReturn(1);
        stubLikeCounts(0L, 0L);
        stubFavoriteCounts(0L, 0L);

        InteractionStatusDTO status = interactionService.unlikeArticle(ARTICLE_ID);

        assertThat(status.getLiked()).isFalse();
        verify(eventPublisher).publish(eventCaptor.capture());
        assertThat(eventCaptor.getValue().getAction()).isEqualTo(InteractionEvent.Action.UNLIKED);
    }

    @Test
    void like_duplicateKeyIsIdempotentAndSkipsEvent() {
        loginAsUser();
        when(articleInternalClient.getById(ARTICLE_ID))
                .thenReturn(Result.ok(article(ARTICLE_ID, AUTHOR_ID, "Hello")));
        when(articleLikeMapper.insert(any(ArticleLike.class)))
                .thenThrow(new DuplicateKeyException("uk_user_article"));
        stubLikeCounts(1L, 1L);
        stubFavoriteCounts(0L, 0L);

        InteractionStatusDTO status = interactionService.likeArticle(ARTICLE_ID);

        verifyNoInteractions(eventPublisher);
        assertThat(status.getLiked()).isTrue();
        assertThat(status.getLikeCount()).isEqualTo(1L);
    }

    // ------------------------------------------------------------ 取消点赞

    @Test
    void unlike_deletesRowAndPublishesUnlikedEventWithExactCount() {
        loginAsUser();
        ArticleLike existing = new ArticleLike();
        existing.setUserId(USER_ID);
        existing.setArticleId(ARTICLE_ID);
        existing.setAuthorId(AUTHOR_ID);
        when(articleLikeMapper.selectOne(any())).thenReturn(existing);
        when(articleLikeMapper.delete(any())).thenReturn(1);
        stubLikeCounts(0L, 0L);
        stubFavoriteCounts(0L, 0L);

        InteractionStatusDTO status = interactionService.unlikeArticle(ARTICLE_ID);

        verify(eventPublisher).publish(eventCaptor.capture());
        InteractionEvent event = eventCaptor.getValue();
        assertThat(event.getAction()).isEqualTo(InteractionEvent.Action.UNLIKED);
        assertThat(event.getActorId()).isEqualTo(USER_ID);
        assertThat(event.getTargetUserId()).isEqualTo(AUTHOR_ID);
        assertThat(event.getArticleId()).isEqualTo(ARTICLE_ID);
        assertThat(event.getCurrentCount()).isEqualTo(0L);
        assertThat(status.getLiked()).isFalse();
    }

    @Test
    void unlike_withoutExistingRowIsSilentNoEvent() {
        loginAsUser();
        when(articleLikeMapper.selectOne(any())).thenReturn(null);
        when(articleLikeMapper.delete(any())).thenReturn(0);
        stubLikeCounts(0L, 0L);
        stubFavoriteCounts(0L, 0L);

        InteractionStatusDTO status = interactionService.unlikeArticle(ARTICLE_ID);

        verifyNoInteractions(eventPublisher);
        assertThat(status.getLiked()).isFalse();
    }

    @Test
    void unlike_worksEvenWhenArticleServiceIsDown() {
        loginAsUser();
        ArticleLike existing = new ArticleLike();
        existing.setUserId(USER_ID);
        existing.setArticleId(ARTICLE_ID);
        existing.setAuthorId(AUTHOR_ID);
        when(articleLikeMapper.selectOne(any())).thenReturn(existing);
        when(articleLikeMapper.delete(any())).thenReturn(1);
        when(articleInternalClient.getById(ARTICLE_ID)).thenThrow(new RuntimeException("down"));
        stubLikeCounts(0L, 0L);
        stubFavoriteCounts(0L, 0L);

        InteractionStatusDTO status = interactionService.unlikeArticle(ARTICLE_ID);

        verify(eventPublisher).publish(eventCaptor.capture());
        assertThat(eventCaptor.getValue().getAction()).isEqualTo(InteractionEvent.Action.UNLIKED);
        assertThat(eventCaptor.getValue().getArticleTitle()).isNull();
        assertThat(status.getLiked()).isFalse();
    }

    @Test
    void unlike_requiresLogin40101() {
        assertThatThrownBy(() -> interactionService.unlikeArticle(ARTICLE_ID))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40101);
        verifyNoInteractions(articleLikeMapper, eventPublisher);
    }

    // ------------------------------------------------------------ 收藏

    @Test
    void favorite_insertsWithAuthorAndPublishesFavoritedEvent() {
        loginAsUser();
        when(articleInternalClient.getById(ARTICLE_ID))
                .thenReturn(Result.ok(article(ARTICLE_ID, AUTHOR_ID, "Hello")));
        when(articleFavoriteMapper.insert(any(ArticleFavorite.class))).thenReturn(1);
        stubLikeCounts(0L, 0L);
        stubFavoriteCounts(2L, 1L);

        InteractionStatusDTO status = interactionService.favoriteArticle(ARTICLE_ID);

        verify(articleFavoriteMapper).insert(favoriteCaptor.capture());
        assertThat(favoriteCaptor.getValue().getUserId()).isEqualTo(USER_ID);
        assertThat(favoriteCaptor.getValue().getArticleId()).isEqualTo(ARTICLE_ID);
        assertThat(favoriteCaptor.getValue().getAuthorId()).isEqualTo(AUTHOR_ID);

        verify(eventPublisher).publish(eventCaptor.capture());
        InteractionEvent event = eventCaptor.getValue();
        assertThat(event.getAction()).isEqualTo(InteractionEvent.Action.FAVORITED);
        assertThat(event.getTargetUserId()).isEqualTo(AUTHOR_ID);
        assertThat(event.getArticleTitle()).isEqualTo("Hello");
        assertThat(event.getCurrentCount()).isEqualTo(2L);

        assertThat(status.getFavorited()).isTrue();
        assertThat(status.getFavoriteCount()).isEqualTo(2L);
    }

    @Test
    void favorite_missingArticle40401() {
        loginAsUser();
        when(articleInternalClient.getById(ARTICLE_ID)).thenReturn(Result.fail(40401, "文章不存在"));

        assertThatThrownBy(() -> interactionService.favoriteArticle(ARTICLE_ID))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40401);
        verify(articleFavoriteMapper, never()).insert(any(ArticleFavorite.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void favorite_duplicateKeyIsIdempotentAndSkipsEvent() {
        loginAsUser();
        when(articleInternalClient.getById(ARTICLE_ID))
                .thenReturn(Result.ok(article(ARTICLE_ID, AUTHOR_ID, "Hello")));
        when(articleFavoriteMapper.insert(any(ArticleFavorite.class)))
                .thenThrow(new DuplicateKeyException("uk_user_article"));
        stubLikeCounts(0L, 0L);
        stubFavoriteCounts(1L, 1L);

        InteractionStatusDTO status = interactionService.favoriteArticle(ARTICLE_ID);

        verifyNoInteractions(eventPublisher);
        assertThat(status.getFavorited()).isTrue();
        assertThat(status.getFavoriteCount()).isEqualTo(1L);
    }

    @Test
    void unfavorite_withoutExistingRowIsSilentNoEvent() {
        loginAsUser();
        when(articleFavoriteMapper.selectOne(any())).thenReturn(null);
        when(articleFavoriteMapper.delete(any())).thenReturn(0);
        stubLikeCounts(0L, 0L);
        stubFavoriteCounts(0L, 0L);

        InteractionStatusDTO status = interactionService.unfavoriteArticle(ARTICLE_ID);

        verifyNoInteractions(eventPublisher);
        assertThat(status.getFavorited()).isFalse();
    }

    // ------------------------------------------------------------ 单篇互动态

    @Test
    void status_anonymousVisitorSeesCountsButFalseStates() {
        stubLikeCounts(3L, 0L);
        stubFavoriteCounts(4L, 0L);

        InteractionStatusDTO status = interactionService.articleStatus(ARTICLE_ID);

        assertThat(status.getLiked()).isFalse();
        assertThat(status.getFavorited()).isFalse();
        assertThat(status.getLikeCount()).isEqualTo(3L);
        assertThat(status.getFavoriteCount()).isEqualTo(4L);
    }

    @Test
    void status_loggedInVisitorSeesOwnStates() {
        loginAsUser();
        stubLikeCounts(3L, 1L);
        stubFavoriteCounts(4L, 1L);

        InteractionStatusDTO status = interactionService.articleStatus(ARTICLE_ID);

        assertThat(status.getLiked()).isTrue();
        assertThat(status.getFavorited()).isTrue();
        assertThat(status.getLikeCount()).isEqualTo(3L);
        assertThat(status.getFavoriteCount()).isEqualTo(4L);
    }

    // ------------------------------------------------------------ 收藏列表

    @Test
    void userFavorites_backfillsCardsAndKeepsFavoriteOrder() {
        // 第 2 页（size=2）：收藏时间倒序为 [103, 102, 101]，本页应为 [103, 102]
        ArticleFavorite f1 = new ArticleFavorite();
        f1.setUserId(USER_ID);
        f1.setArticleId(103L);
        f1.setCreatedAt(LocalDateTime.of(2026, 1, 3, 0, 0));
        ArticleFavorite f2 = new ArticleFavorite();
        f2.setUserId(USER_ID);
        f2.setArticleId(102L);
        f2.setCreatedAt(LocalDateTime.of(2026, 1, 2, 0, 0));
        when(articleFavoriteMapper.selectCount(any())).thenReturn(3L);
        when(articleFavoriteMapper.selectList(any())).thenReturn(List.of(f1, f2));
        ArticleCardDTO card102 = new ArticleCardDTO();
        card102.setId(102L);
        card102.setTitle("Older");
        ArticleCardDTO card103 = new ArticleCardDTO();
        card103.setId(103L);
        card103.setTitle("Newer");
        when(articleInternalClient.batchCards(anyList())).thenReturn(Result.ok(List.of(card102, card103)));

        PageResult<ArticleCardDTO> result = interactionService.userFavorites(USER_ID, 2, 2);

        assertThat(result.getTotal()).isEqualTo(3L);
        assertThat(result.getList()).extracting(ArticleCardDTO::getId).containsExactly(103L, 102L);
    }

    @Test
    void userFavorites_dropsCardsMissingFromArticleService() {
        ArticleFavorite f1 = new ArticleFavorite();
        f1.setUserId(USER_ID);
        f1.setArticleId(103L);
        f1.setCreatedAt(LocalDateTime.now());
        when(articleFavoriteMapper.selectCount(any())).thenReturn(2L);
        when(articleFavoriteMapper.selectList(any())).thenReturn(List.of(f1));
        // 103 已下架未回填 → 列表为空，total 仍为收藏行数
        when(articleInternalClient.batchCards(anyList())).thenReturn(Result.ok(List.of()));

        PageResult<ArticleCardDTO> result = interactionService.userFavorites(USER_ID, 1, 10);

        assertThat(result.getTotal()).isEqualTo(2L);
        assertThat(result.getList()).isEmpty();
    }

    @Test
    void userFavorites_emptyFavoritesSkipsFeignCall() {
        when(articleFavoriteMapper.selectCount(any())).thenReturn(0L);
        when(articleFavoriteMapper.selectList(any())).thenReturn(List.of());

        PageResult<ArticleCardDTO> result = interactionService.userFavorites(USER_ID, 1, 10);

        assertThat(result.getTotal()).isEqualTo(0L);
        assertThat(result.getList()).isEmpty();
        verifyNoInteractions(articleInternalClient);
    }

    @Test
    void userFavorites_articleServiceDownDegradesToEmptyList() {
        ArticleFavorite f1 = new ArticleFavorite();
        f1.setUserId(USER_ID);
        f1.setArticleId(103L);
        f1.setCreatedAt(LocalDateTime.now());
        when(articleFavoriteMapper.selectCount(any())).thenReturn(1L);
        when(articleFavoriteMapper.selectList(any())).thenReturn(List.of(f1));
        when(articleInternalClient.batchCards(anyList())).thenThrow(new RuntimeException("down"));

        PageResult<ArticleCardDTO> result = interactionService.userFavorites(USER_ID, 1, 10);

        assertThat(result.getTotal()).isEqualTo(1L);
        assertThat(result.getList()).isEmpty();
    }
}
