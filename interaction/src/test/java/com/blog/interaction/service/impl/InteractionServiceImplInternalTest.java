package com.blog.interaction.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.blog.common.core.Result;
import com.blog.contract.dto.AuthorStatsDTO;
import com.blog.contract.dto.InteractionPlatformStatsDTO;
import com.blog.contract.dto.InteractionStatusDTO;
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
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 内部 Feign 端点（关注 ID 列表/批量互动态/批量作者统计/平台汇总）的纯 Mockito 单测。 */
@ExtendWith(MockitoExtension.class)
class InteractionServiceImplInternalTest {

    private static final long VIEWER_ID = 7L;
    private static final long AUTHOR_ID = 5L;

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

    private InteractionServiceImpl interactionService;

    @BeforeAll
    static void initMybatisPlusLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        assistant.setCurrentNamespace("com.blog.interaction.mapper.UserFollowMapper");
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

    private static UserFollow followRow(long followerId, long followingId) {
        UserFollow row = new UserFollow();
        row.setFollowerId(followerId);
        row.setFollowingId(followingId);
        row.setCreatedAt(LocalDateTime.now());
        return row;
    }

    private static ArticleLike likeRow(long userId, long articleId, long authorId) {
        ArticleLike row = new ArticleLike();
        row.setUserId(userId);
        row.setArticleId(articleId);
        row.setAuthorId(authorId);
        return row;
    }

    private static Map<String, Object> countRow(String idColumn, long id, long cnt) {
        Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put(idColumn, id);
        row.put("cnt", cnt);
        return row;
    }

    // ------------------------------------------------------------ 关注 ID 列表

    @Test
    void followingIds_returnsFollowedAuthorIds() {
        when(userFollowMapper.selectList(any()))
                .thenReturn(List.of(followRow(VIEWER_ID, 11L), followRow(VIEWER_ID, 12L)));

        assertThat(interactionService.followingIds(VIEWER_ID)).containsExactly(11L, 12L);
    }

    @Test
    void followerIds_returnsFollowerIds() {
        when(userFollowMapper.selectList(any()))
                .thenReturn(List.of(followRow(21L, AUTHOR_ID), followRow(22L, AUTHOR_ID)));

        assertThat(interactionService.followerIds(AUTHOR_ID)).containsExactly(21L, 22L);
    }

    // ------------------------------------------------------------ 批量互动态

    @Test
    void batchArticleStatus_combinesCountsAndViewerStates() {
        when(articleLikeMapper.selectMaps(any()))
                .thenReturn(List.of(countRow("article_id", 100L, 3L), countRow("article_id", 101L, 1L)));
        when(articleFavoriteMapper.selectMaps(any()))
                .thenReturn(List.of(countRow("article_id", 100L, 1L)));
        when(articleLikeMapper.selectList(any()))
                .thenReturn(List.of(likeRow(VIEWER_ID, 100L, AUTHOR_ID)));
        when(articleFavoriteMapper.selectList(any())).thenReturn(List.of());

        Map<Long, InteractionStatusDTO> result = interactionService.batchArticleStatus(VIEWER_ID, List.of(100L, 101L));

        assertThat(result).hasSize(2);
        InteractionStatusDTO s100 = result.get(100L);
        assertThat(s100.getLiked()).isTrue();
        assertThat(s100.getFavorited()).isFalse();
        assertThat(s100.getLikeCount()).isEqualTo(3L);
        assertThat(s100.getFavoriteCount()).isEqualTo(1L);
        InteractionStatusDTO s101 = result.get(101L);
        assertThat(s101.getLiked()).isFalse();
        assertThat(s101.getLikeCount()).isEqualTo(1L);
        assertThat(s101.getFavoriteCount()).isEqualTo(0L);
    }

    @Test
    void batchArticleStatus_anonymousViewerStatesFalse() {
        when(articleLikeMapper.selectMaps(any())).thenReturn(List.of(countRow("article_id", 100L, 3L)));
        when(articleFavoriteMapper.selectMaps(any())).thenReturn(List.of());
        // 匿名查看者不触发"我是否点过赞"查询：如有调用即失败
        org.mockito.Mockito.lenient().when(articleLikeMapper.selectList(any()))
                .thenThrow(new IllegalStateException("viewer query should be skipped"));
        org.mockito.Mockito.lenient().when(articleFavoriteMapper.selectList(any()))
                .thenThrow(new IllegalStateException("viewer query should be skipped"));

        Map<Long, InteractionStatusDTO> result = interactionService.batchArticleStatus(null, List.of(100L));

        assertThat(result.get(100L).getLiked()).isFalse();
        assertThat(result.get(100L).getFavorited()).isFalse();
        assertThat(result.get(100L).getLikeCount()).isEqualTo(3L);
        assertThat(result.get(100L).getFavoriteCount()).isEqualTo(0L);
    }

    @Test
    void batchArticleStatus_emptyInputSkipsAllQueries() {
        assertThat(interactionService.batchArticleStatus(VIEWER_ID, List.of())).isEmpty();
        assertThat(interactionService.batchArticleStatus(VIEWER_ID, null)).isEmpty();
        verifyNoInteractions(articleLikeMapper, articleFavoriteMapper);
    }

    @Test
    void batchArticleStatus_dedupsAndPreservesEntryOrder() {
        when(articleLikeMapper.selectMaps(any())).thenReturn(List.of());
        when(articleFavoriteMapper.selectMaps(any())).thenReturn(List.of());
        when(articleLikeMapper.selectList(any())).thenReturn(List.of());
        when(articleFavoriteMapper.selectList(any())).thenReturn(List.of());

        Map<Long, InteractionStatusDTO> result =
                interactionService.batchArticleStatus(VIEWER_ID, List.of(102L, 100L, 102L, 101L));

        assertThat(result.keySet()).containsExactly(102L, 100L, 101L);
        // 零点赞文章也返回条目，计数为 0 而非缺失
        assertThat(result.get(102L).getLikeCount()).isEqualTo(0L);
    }

    // ------------------------------------------------------------ 批量作者统计

    @Test
    void batchAuthorStats_combinesFollowerFollowingAndViewerFollowed() {
        // 第一次 selectMaps：按 following_id 分组（各作者粉丝数）；第二次：按 follower_id 分组（各作者关注数）
        when(userFollowMapper.selectMaps(any())).thenReturn(
                List.of(countRow("following_id", AUTHOR_ID, 12L), countRow("following_id", 6L, 2L)),
                List.of(countRow("follower_id", AUTHOR_ID, 3L)));
        when(userFollowMapper.selectList(any()))
                .thenReturn(List.of(followRow(VIEWER_ID, AUTHOR_ID)));

        Map<Long, AuthorStatsDTO> result = interactionService.batchAuthorStats(VIEWER_ID, List.of(AUTHOR_ID, 6L));

        AuthorStatsDTO author5 = result.get(AUTHOR_ID);
        assertThat(author5.getUserId()).isEqualTo(AUTHOR_ID);
        assertThat(author5.getFollowerCount()).isEqualTo(12L);
        assertThat(author5.getFollowingCount()).isEqualTo(3L);
        assertThat(author5.getFollowed()).isTrue();
        AuthorStatsDTO author6 = result.get(6L);
        assertThat(author6.getFollowerCount()).isEqualTo(2L);
        assertThat(author6.getFollowed()).isFalse();
    }

    @Test
    void batchAuthorStats_anonymousFollowedFalse() {
        when(userFollowMapper.selectMaps(any())).thenReturn(
                List.of(countRow("following_id", AUTHOR_ID, 12L)),
                List.of(countRow("follower_id", AUTHOR_ID, 3L)));

        Map<Long, AuthorStatsDTO> result = interactionService.batchAuthorStats(null, List.of(AUTHOR_ID));

        assertThat(result.get(AUTHOR_ID).getFollowed()).isFalse();
    }

    @Test
    void batchAuthorStats_emptyInputSkipsAllQueries() {
        assertThat(interactionService.batchAuthorStats(VIEWER_ID, List.of())).isEmpty();
        assertThat(interactionService.batchAuthorStats(VIEWER_ID, null)).isEmpty();
        verifyNoInteractions(userFollowMapper);
    }

    // ------------------------------------------------------------ 平台汇总

    @Test
    void platformStats_countsAllInteractionTotals() {
        when(articleLikeMapper.selectCount(nullable(com.baomidou.mybatisplus.core.conditions.Wrapper.class)))
                .thenReturn(10L);
        when(articleFavoriteMapper.selectCount(nullable(com.baomidou.mybatisplus.core.conditions.Wrapper.class)))
                .thenReturn(20L);
        when(userFollowMapper.selectCount(nullable(com.baomidou.mybatisplus.core.conditions.Wrapper.class)))
                .thenReturn(30L);
        when(contentReportMapper.selectCount(any())).thenReturn(4L);

        InteractionPlatformStatsDTO stats = interactionService.platformStats();

        assertThat(stats.getTotalLikes()).isEqualTo(10L);
        assertThat(stats.getTotalFavorites()).isEqualTo(20L);
        assertThat(stats.getTotalFollows()).isEqualTo(30L);
        assertThat(stats.getPendingReports()).isEqualTo(4L);
    }
}
