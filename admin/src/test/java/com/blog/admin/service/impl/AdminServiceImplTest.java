package com.blog.admin.service.impl;

import com.blog.admin.dto.DashboardDTO;
import com.blog.admin.service.AdminService;
import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.common.core.Roles;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.ArticleCardDTO;
import com.blog.contract.dto.ArticleDetailDTO;
import com.blog.contract.dto.ArticlePlatformStatsDTO;
import com.blog.contract.dto.CommentNodeDTO;
import com.blog.contract.dto.InteractionPlatformStatsDTO;
import com.blog.contract.dto.MediaDTO;
import com.blog.contract.dto.ReportDTO;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.dto.UserStatsDTO;
import com.blog.contract.feign.ArticleAdminClient;
import com.blog.contract.feign.ArticleInternalClient;
import com.blog.contract.feign.CommentAdminClient;
import com.blog.contract.feign.InteractionAdminClient;
import com.blog.contract.feign.InteractionInternalClient;
import com.blog.contract.feign.MediaClient;
import com.blog.contract.feign.UserAdminClient;
import com.blog.contract.feign.UserClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * admin-service 纯 Mockito 单测（契约 v2.0，不连 Nacos/下游服务）：
 * ADMIN 鉴权拦截（全部接口逐一覆盖 40101/40301）、dashboard 十路 Feign 聚合运营统计、
 * 文章/评论/用户/媒体/举报透传、举报一站式联动处置（action 白名单、40901 防重复、
 * 联动 takedown/reject/ban、目标类型校验、子动作失败中止）。
 */
@ExtendWith(MockitoExtension.class)
class AdminServiceImplTest {

    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 26, 10, 0, 0);

    private static final long ADMIN_ID = 1L;
    private static final long USER_ID = 5L;

    @Mock
    private ArticleAdminClient articleAdminClient;
    @Mock
    private ArticleInternalClient articleInternalClient;
    @Mock
    private CommentAdminClient commentAdminClient;
    @Mock
    private UserAdminClient userAdminClient;
    @Mock
    private UserClient userClient;
    @Mock
    private InteractionAdminClient interactionAdminClient;
    @Mock
    private InteractionInternalClient interactionInternalClient;
    @Mock
    private MediaClient mediaClient;

    private AdminService service;

    @BeforeEach
    void setUp() {
        service = new AdminServiceImpl(articleAdminClient, articleInternalClient, commentAdminClient,
                userAdminClient, userClient, interactionAdminClient, interactionInternalClient, mediaClient);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    // ---------- 鉴权拦截：全部接口逐一覆盖 ----------

    @Nested
    @DisplayName("ADMIN 鉴权拦截")
    class AuthGuard {

        @Test
        void allEndpoints_withoutLogin_throw40101() {
            UserContext.clear();

            assertThrows40101(() -> service.dashboard());
            assertThrows40101(() -> service.listArticles(1, 10, null, null, null, null));
            assertThrows40101(() -> service.createArticle(Map.of()));
            assertThrows40101(() -> service.updateArticle(1L, Map.of()));
            assertThrows40101(() -> service.publishArticle(1L));
            assertThrows40101(() -> service.withdrawArticle(1L));
            assertThrows40101(() -> service.deleteArticle(1L));
            assertThrows40101(() -> service.approveArticle(1L));
            assertThrows40101(() -> service.takedownArticle(1L, Map.of()));
            assertThrows40101(() -> service.restoreArticle(1L));
            assertThrows40101(() -> service.listComments(1, 10, null, null));
            assertThrows40101(() -> service.approveComment(1L));
            assertThrows40101(() -> service.rejectComment(1L));
            assertThrows40101(() -> service.deleteComment(1L));
            assertThrows40101(() -> service.listUsers(1, 10, null, null));
            assertThrows40101(() -> service.updateUserRole(1L, Map.of()));
            assertThrows40101(() -> service.banUser(1L, Map.of()));
            assertThrows40101(() -> service.unbanUser(1L));
            assertThrows40101(() -> service.listMedia(1, 10));
            assertThrows40101(() -> service.listReports(1, 10, null, null));
            assertThrows40101(() -> service.handleReport(1L, Map.of("action", "DISMISS")));
        }

        @Test
        void allEndpoints_withUserRole_throw40301() {
            loginAs(USER_ID, Roles.USER);

            assertThrows40301(() -> service.dashboard());
            assertThrows40301(() -> service.listArticles(1, 10, null, null, null, null));
            assertThrows40301(() -> service.createArticle(Map.of()));
            assertThrows40301(() -> service.updateArticle(1L, Map.of()));
            assertThrows40301(() -> service.publishArticle(1L));
            assertThrows40301(() -> service.withdrawArticle(1L));
            assertThrows40301(() -> service.deleteArticle(1L));
            assertThrows40301(() -> service.approveArticle(1L));
            assertThrows40301(() -> service.takedownArticle(1L, Map.of()));
            assertThrows40301(() -> service.restoreArticle(1L));
            assertThrows40301(() -> service.listComments(1, 10, null, null));
            assertThrows40301(() -> service.approveComment(1L));
            assertThrows40301(() -> service.rejectComment(1L));
            assertThrows40301(() -> service.deleteComment(1L));
            assertThrows40301(() -> service.listUsers(1, 10, null, null));
            assertThrows40301(() -> service.updateUserRole(1L, Map.of()));
            assertThrows40301(() -> service.banUser(1L, Map.of()));
            assertThrows40301(() -> service.unbanUser(1L));
            assertThrows40301(() -> service.listMedia(1, 10));
            assertThrows40301(() -> service.listReports(1, 10, null, null));
            assertThrows40301(() -> service.handleReport(1L, Map.of("action", "DISMISS")));
        }

        @Test
        void guard_blocked_before_any_downstream_call() {
            loginAs(USER_ID, Roles.USER);

            assertThrows40301(() -> service.dashboard());

            verifyNoInteractions(articleAdminClient, articleInternalClient, commentAdminClient,
                    userAdminClient, userClient, interactionAdminClient, interactionInternalClient, mediaClient);
        }

        private void assertThrows40101(Runnable call) {
            BizException ex = assertThrows(BizException.class, call::run);
            assertEquals(ErrorCode.UNAUTHORIZED, ex.getCode());
        }

        private void assertThrows40301(Runnable call) {
            BizException ex = assertThrows(BizException.class, call::run);
            assertEquals(ErrorCode.FORBIDDEN, ex.getCode());
        }
    }

    // ---------- dashboard 聚合 ----------

    @Nested
    @DisplayName("运营统计看板聚合")
    class Dashboard {

        @BeforeEach
        void login() {
            loginAs(ADMIN_ID, Roles.ADMIN);
        }

        @Test
        void aggregates_v1_fields_as_before() {
            stubDashboard(pageOf(42L, articleList(42L, 5)), pageOf(6L, List.of()),
                    pageOf(87L, commentList(1)), pageOf(6L, commentList(2)),
                    pageOf(30L, List.of()), pageOf(9L, List.of()));

            DashboardDTO dto = service.dashboard();

            assertEquals(42L, dto.getArticleTotal());
            assertEquals(6L, dto.getPublishedTotal());
            assertEquals(87L, dto.getCommentTotal());
            assertEquals(6L, dto.getPendingComments());
            assertEquals(30L, dto.getUserTotal());
            assertEquals(9L, dto.getMediaTotal());
            assertEquals(5, dto.getRecentArticles().size());
            assertEquals(2, dto.getPendingList().size());
            verify(articleAdminClient).list(1, 5, null, null);
            verify(articleAdminClient).list(1, 1, "PUBLISHED", null);
            verify(commentAdminClient).list(1, 1, null);
            verify(commentAdminClient).list(1, 5, "PENDING");
            verify(userAdminClient).list(1, 1, null);
            verify(mediaClient).list(1, 1);
        }

        @Test
        void aggregates_v2_operationStats_fromThreeServices_andPendingReports() {
            stubDashboard(pageOf(42L, articleList(42L, 5)), pageOf(6L, List.of()),
                    pageOf(87L, commentList(1)), pageOf(6L, commentList(2)),
                    pageOf(30L, List.of()), pageOf(9L, List.of()));
            when(articleInternalClient.platformStats()).thenReturn(Result.ok(new ArticlePlatformStatsDTO(
                    42L, 6L, 3L, 2L, 1L, 2L, 4L, 123456L)));
            when(userClient.stats()).thenReturn(Result.ok(new UserStatsDTO(30L, 2L, 5L)));
            when(interactionInternalClient.platformStats())
                    .thenReturn(Result.ok(new InteractionPlatformStatsDTO(321L, 65L, 42L, 7L)));
            when(interactionAdminClient.listReports(1, 5, "PENDING", null))
                    .thenReturn(pageOf(7L, List.of(report(1L), report(2L), report(3L), report(4L),
                            report(5L), report(6L))));

            DashboardDTO dto = service.dashboard();

            assertEquals(2L, dto.getBannedUsers());
            assertEquals(5L, dto.getNewUsers7d());
            assertEquals(3L, dto.getDraftTotal());
            assertEquals(2L, dto.getOfflineTotal());
            assertEquals(1L, dto.getTakedownArticles());
            assertEquals(2L, dto.getPendingReviewArticles());
            assertEquals(4L, dto.getUnreviewedArticles());
            assertEquals(123456L, dto.getTotalViews());
            assertEquals(7L, dto.getPendingReports());
            assertEquals(321L, dto.getTotalLikes());
            assertEquals(65L, dto.getTotalFavorites());
            assertEquals(42L, dto.getTotalFollows());
            // 待处理举报列表截断为前 5 条
            assertEquals(5, dto.getRecentReports().size());
            assertEquals(1L, dto.getRecentReports().get(0).getId());
            verify(articleInternalClient).platformStats();
            verify(userClient).stats();
            verify(interactionInternalClient).platformStats();
            verify(interactionAdminClient).listReports(1, 5, "PENDING", null);
        }

        @Test
        void nullPlatformStatsFields_fallBackToV1CountsOrZero() {
            stubDashboard(pageOf(42L, articleList(42L, 5)), pageOf(6L, List.of()),
                    pageOf(87L, commentList(1)), pageOf(6L, commentList(2)),
                    pageOf(30L, List.of()), pageOf(9L, List.of()));
            when(articleInternalClient.platformStats())
                    .thenReturn(Result.ok(new ArticlePlatformStatsDTO(null, null, null, null, null, null, null, null)));
            when(userClient.stats()).thenReturn(Result.ok(new UserStatsDTO(30L, null, null)));
            when(interactionInternalClient.platformStats())
                    .thenReturn(Result.ok(new InteractionPlatformStatsDTO(null, null, null, null)));
            when(interactionAdminClient.listReports(1, 5, "PENDING", null)).thenReturn(pageOf(0L, List.of()));

            DashboardDTO dto = service.dashboard();

            assertEquals(42L, dto.getArticleTotal());
            assertEquals(6L, dto.getPublishedTotal());
            assertEquals(0L, dto.getBannedUsers());
            assertEquals(0L, dto.getNewUsers7d());
            assertEquals(0L, dto.getTotalLikes());
            assertTrue(dto.getRecentReports().isEmpty());
        }

        @Test
        void recentArticles_downgraded_to_card_without_detail_fields() {
            stubDashboard(pageOf(1L, List.of(articleDetail(11L, "Spring 入门"))), pageOf(0L, List.of()),
                    pageOf(0L, List.of()), pageOf(0L, List.of()),
                    pageOf(0L, List.of()), pageOf(0L, List.of()));

            DashboardDTO dto = service.dashboard();

            assertEquals(1, dto.getRecentArticles().size());
            ArticleCardDTO card = dto.getRecentArticles().get(0);
            assertEquals(ArticleCardDTO.class, card.getClass());
            assertEquals(11L, card.getId());
            assertEquals("Spring 入门", card.getTitle());
            assertEquals("这是摘要", card.getSummary());
            assertEquals("alice", card.getAuthorName());
            assertEquals(3L, card.getCategoryId());
        }

        @Test
        void downstream_stats_error_code_becomes_server_error_50001() {
            // v1 六路正常 + 文章运营统计失败：聚合即中止并转 50001（后续统计不再调用）
            when(articleAdminClient.list(1, 5, null, null)).thenReturn(pageOf(1L, List.of()));
            when(articleAdminClient.list(1, 1, "PUBLISHED", null)).thenReturn(pageOf(0L, List.of()));
            when(commentAdminClient.list(1, 1, null)).thenReturn(pageOf(0L, List.of()));
            when(commentAdminClient.list(1, 5, "PENDING")).thenReturn(pageOf(0L, List.of()));
            when(userAdminClient.list(1, 1, null)).thenReturn(pageOf(0L, List.of()));
            when(mediaClient.list(1, 1)).thenReturn(pageOf(0L, List.of()));
            when(articleInternalClient.platformStats()).thenReturn(Result.fail(50001, "article down"));

            BizException ex = assertThrows(BizException.class, () -> service.dashboard());

            assertEquals(ErrorCode.SERVER_ERROR, ex.getCode());
            verifyNoInteractions(userClient, interactionInternalClient, interactionAdminClient);
        }

        @Test
        void downstream_reports_error_code_becomes_server_error_50001() {
            stubDashboard(pageOf(1L, List.of()), pageOf(0L, List.of()),
                    pageOf(0L, List.of()), pageOf(0L, List.of()),
                    pageOf(0L, List.of()), pageOf(0L, List.of()));
            when(articleInternalClient.platformStats())
                    .thenReturn(Result.ok(new ArticlePlatformStatsDTO(1L, 1L, 0L, 0L, 0L, 0L, 0L, 0L)));
            when(userClient.stats()).thenReturn(Result.ok(new UserStatsDTO(1L, 0L, 0L)));
            when(interactionInternalClient.platformStats())
                    .thenReturn(Result.ok(new InteractionPlatformStatsDTO(0L, 0L, 0L, 0L)));
            when(interactionAdminClient.listReports(1, 5, "PENDING", null))
                    .thenReturn(Result.fail(50001, "interaction down"));

            BizException ex = assertThrows(BizException.class, () -> service.dashboard());

            assertEquals(ErrorCode.SERVER_ERROR, ex.getCode());
        }

        @Test
        void empty_downstream_yields_zero_counts_and_empty_lists() {
            stubDashboard(pageOf(0L, List.of()), pageOf(0L, List.of()), pageOf(0L, List.of()),
                    pageOf(0L, List.of()), pageOf(0L, List.of()), pageOf(0L, List.of()));
            when(articleInternalClient.platformStats())
                    .thenReturn(Result.ok(new ArticlePlatformStatsDTO(0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L)));
            when(userClient.stats()).thenReturn(Result.ok(new UserStatsDTO(0L, 0L, 0L)));
            when(interactionInternalClient.platformStats())
                    .thenReturn(Result.ok(new InteractionPlatformStatsDTO(0L, 0L, 0L, 0L)));
            when(interactionAdminClient.listReports(1, 5, "PENDING", null)).thenReturn(pageOf(0L, List.of()));

            DashboardDTO dto = service.dashboard();

            assertEquals(0L, dto.getArticleTotal());
            assertEquals(0L, dto.getPublishedTotal());
            assertEquals(0L, dto.getCommentTotal());
            assertEquals(0L, dto.getPendingComments());
            assertEquals(0L, dto.getUserTotal());
            assertEquals(0L, dto.getMediaTotal());
            assertTrue(dto.getRecentArticles().isEmpty());
            assertTrue(dto.getPendingList().isEmpty());
            assertTrue(dto.getRecentReports().isEmpty());
        }

        private void stubDashboard(Result<PageResult<ArticleDetailDTO>> allArticles,
                                   Result<PageResult<ArticleDetailDTO>> published,
                                   Result<PageResult<CommentNodeDTO>> allComments,
                                   Result<PageResult<CommentNodeDTO>> pending,
                                   Result<PageResult<UserInfoDTO>> users,
                                   Result<PageResult<MediaDTO>> media) {
            when(articleAdminClient.list(1, 5, null, null)).thenReturn(allArticles);
            when(articleAdminClient.list(1, 1, "PUBLISHED", null)).thenReturn(published);
            when(commentAdminClient.list(1, 1, null)).thenReturn(allComments);
            when(commentAdminClient.list(1, 5, "PENDING")).thenReturn(pending);
            when(userAdminClient.list(1, 1, null)).thenReturn(users);
            when(mediaClient.list(1, 1)).thenReturn(media);
            // v2.0 扩展聚合默认桩：统计字段为 null（回落 v1 计数/0）、举报列表为空
            when(articleInternalClient.platformStats()).thenReturn(Result.ok(
                    new ArticlePlatformStatsDTO(null, null, null, null, null, null, null, null)));
            when(userClient.stats()).thenReturn(Result.ok(new UserStatsDTO(null, null, null)));
            when(interactionInternalClient.platformStats())
                    .thenReturn(Result.ok(new InteractionPlatformStatsDTO(null, null, null, null)));
            when(interactionAdminClient.listReports(1, 5, "PENDING", null)).thenReturn(pageOf(0L, List.of()));
        }
    }

    // ---------- 举报一站式联动处置 ----------

    @Nested
    @DisplayName("举报一站式处置")
    class HandleReport {

        private final ReportDTO articleReport = reportOf("ARTICLE", 42L, 9L);
        private final ReportDTO commentReport = reportOf("COMMENT", 77L, 9L);
        private final ReportDTO messageReport = reportOf("MESSAGE", 55L, 9L);

        @BeforeEach
        void login() {
            loginAs(ADMIN_ID, Roles.ADMIN);
        }

        @Test
        void dismiss_noSideActions_marksDismissed() {
            when(interactionAdminClient.claimReport(eq(1L), any())).thenReturn(Result.ok(articleReport));
            when(interactionAdminClient.handleReport(eq(1L), any())).thenReturn(Result.ok(articleReport));

            Result<ReportDTO> result = service.handleReport(1L, Map.of("action", "DISMISS", "note", "内容无问题"));

            assertEquals(0, result.getCode());
            ArgumentCaptor<String> tokenCaptor = ArgumentCaptor.forClass(String.class);
            verify(interactionAdminClient).claimReport(eq(1L), tokenCaptor.capture());
            @SuppressWarnings("unchecked")
            ArgumentCaptor<Map<String, Object>> captor =
                    (ArgumentCaptor<Map<String, Object>>) (ArgumentCaptor<?>) ArgumentCaptor.forClass(Map.class);
            verify(interactionAdminClient).handleReport(eq(1L), captor.capture());
            assertEquals("DISMISSED", captor.getValue().get("status"));
            assertEquals("DISMISS", captor.getValue().get("handleAction"));
            assertEquals("内容无问题", captor.getValue().get("handleNote"));
            assertEquals(tokenCaptor.getValue(), captor.getValue().get("claimToken"));
            verifyNoInteractions(articleAdminClient, commentAdminClient, userAdminClient);
        }

        @Test
        void none_noSideActions_marksResolved() {
            when(interactionAdminClient.claimReport(eq(1L), any())).thenReturn(Result.ok(articleReport));
            when(interactionAdminClient.handleReport(eq(1L), any())).thenReturn(Result.ok(articleReport));

            service.handleReport(1L, Map.of("action", "NONE"));

            @SuppressWarnings("unchecked")
            ArgumentCaptor<Map<String, Object>> captor =
                    (ArgumentCaptor<Map<String, Object>>) (ArgumentCaptor<?>) ArgumentCaptor.forClass(Map.class);
            verify(interactionAdminClient).handleReport(eq(1L), captor.capture());
            assertEquals("RESOLVED", captor.getValue().get("status"));
            assertEquals("NONE", captor.getValue().get("handleAction"));
            verifyNoInteractions(articleAdminClient, commentAdminClient, userAdminClient);
        }

        @Test
        void takedownArticle_callsArticleTakedown_withReasonNote() {
            when(interactionAdminClient.claimReport(eq(1L), any())).thenReturn(Result.ok(articleReport));
            when(articleAdminClient.takedown(eq(42L), any())).thenReturn(Result.ok(new ArticleDetailDTO()));
            when(interactionAdminClient.handleReport(eq(1L), any())).thenReturn(Result.ok(articleReport));

            service.handleReport(1L, Map.of("action", "TAKEDOWN_ARTICLE", "note", "涉政违规"));

            @SuppressWarnings("unchecked")
            ArgumentCaptor<Map<String, Object>> bodyCaptor =
                    (ArgumentCaptor<Map<String, Object>>) (ArgumentCaptor<?>) ArgumentCaptor.forClass(Map.class);
            verify(articleAdminClient).takedown(eq(42L), bodyCaptor.capture());
            assertEquals("涉政违规", bodyCaptor.getValue().get("reason"));
            verify(interactionAdminClient).handleReport(eq(1L), any());
            verifyNoInteractions(commentAdminClient, userAdminClient);
        }

        @Test
        void hideComment_callsCommentReject() {
            when(interactionAdminClient.claimReport(eq(2L), any())).thenReturn(Result.ok(commentReport));
            when(commentAdminClient.reject(77L)).thenReturn(Result.ok());
            when(interactionAdminClient.handleReport(eq(2L), any())).thenReturn(Result.ok(commentReport));

            service.handleReport(2L, Map.of("action", "HIDE_COMMENT"));

            verify(commentAdminClient).reject(77L);
            verify(interactionAdminClient).handleReport(eq(2L), any());
            verifyNoInteractions(articleAdminClient, userAdminClient);
        }

        @Test
        void banUser_callsUserBan_withReasonFallback() {
            when(interactionAdminClient.claimReport(eq(3L), any())).thenReturn(Result.ok(articleReport));
            when(userClient.getById(9L)).thenReturn(Result.ok(userOf(9L, "USER")));
            when(userAdminClient.ban(eq(9L), any())).thenReturn(Result.ok(new UserInfoDTO()));
            when(interactionAdminClient.handleReport(eq(3L), any())).thenReturn(Result.ok(articleReport));

            // note 缺失 → reason 默认“举报核实违规”
            service.handleReport(3L, Map.of("action", "BAN_USER"));

            @SuppressWarnings("unchecked")
            ArgumentCaptor<Map<String, Object>> bodyCaptor =
                    (ArgumentCaptor<Map<String, Object>>) (ArgumentCaptor<?>) ArgumentCaptor.forClass(Map.class);
            verify(userAdminClient).ban(eq(9L), bodyCaptor.capture());
            assertEquals("举报核实违规", bodyCaptor.getValue().get("reason"));
            verifyNoInteractions(articleAdminClient, commentAdminClient);
        }

        @Test
        void takedownAndBan_callsBoth() {
            when(interactionAdminClient.claimReport(eq(4L), any())).thenReturn(Result.ok(articleReport));
            when(userClient.getById(9L)).thenReturn(Result.ok(userOf(9L, "USER")));
            when(articleAdminClient.takedown(eq(42L), any())).thenReturn(Result.ok(new ArticleDetailDTO()));
            when(userAdminClient.ban(eq(9L), any())).thenReturn(Result.ok(new UserInfoDTO()));
            when(interactionAdminClient.handleReport(eq(4L), any())).thenReturn(Result.ok(articleReport));

            service.handleReport(4L, Map.of("action", "TAKEDOWN_AND_BAN", "note", "屡次违规"));

            verify(articleAdminClient).takedown(eq(42L), any());
            verify(userAdminClient).ban(eq(9L), any());
            verifyNoInteractions(commentAdminClient);
        }

        @Test
        void hideAndBan_callsRejectAndBan() {
            when(interactionAdminClient.claimReport(eq(5L), any())).thenReturn(Result.ok(commentReport));
            when(userClient.getById(9L)).thenReturn(Result.ok(userOf(9L, "USER")));
            when(commentAdminClient.reject(77L)).thenReturn(Result.ok());
            when(userAdminClient.ban(eq(9L), any())).thenReturn(Result.ok(new UserInfoDTO()));
            when(interactionAdminClient.handleReport(eq(5L), any())).thenReturn(Result.ok(commentReport));

            service.handleReport(5L, Map.of("action", "HIDE_AND_BAN"));

            verify(commentAdminClient).reject(77L);
            verify(userAdminClient).ban(eq(9L), any());
            verifyNoInteractions(articleAdminClient);
        }

        // ---------- P1-4：入口预检与结单保护 ----------

        @Test
        void noteOver255Chars_rejectedBeforeClaim() {
            BizException ex = assertThrows(BizException.class,
                    () -> service.handleReport(1L, Map.of("action", "DISMISS", "note", "长".repeat(256))));

            assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
            verifyNoInteractions(interactionAdminClient, articleAdminClient, commentAdminClient, userAdminClient);
        }

        @Test
        void noteExactly255Chars_accepted() {
            when(interactionAdminClient.claimReport(eq(1L), any())).thenReturn(Result.ok(articleReport));
            when(interactionAdminClient.handleReport(eq(1L), any())).thenReturn(Result.ok(articleReport));

            Result<ReportDTO> result = service.handleReport(1L,
                    Map.of("action", "DISMISS", "note", "记".repeat(255)));

            assertEquals(0, result.getCode());
        }

        @Test
        void downstreamNullResponse_throwsServerError_andReleasesClaim() {
            when(interactionAdminClient.claimReport(eq(10L), any())).thenReturn(Result.ok(articleReport));
            when(articleAdminClient.takedown(eq(42L), any())).thenReturn(null);

            BizException ex = assertThrows(BizException.class,
                    () -> service.handleReport(10L, Map.of("action", "TAKEDOWN_ARTICLE")));

            assertEquals(ErrorCode.SERVER_ERROR, ex.getCode());
            ArgumentCaptor<String> claimTok = ArgumentCaptor.forClass(String.class);
            verify(interactionAdminClient).claimReport(eq(10L), claimTok.capture());
            verify(interactionAdminClient).releaseReport(10L, claimTok.getValue());
            verify(userAdminClient, never()).ban(any(), any());
            verify(interactionAdminClient, never()).handleReport(eq(10L), any());
        }

        @Test
        void banTargetIsAdmin_precheckRejects_beforeAnySideAction() {
            when(interactionAdminClient.claimReport(eq(11L), any())).thenReturn(Result.ok(articleReport));
            when(userClient.getById(9L)).thenReturn(Result.ok(userOf(9L, "ADMIN")));

            BizException ex = assertThrows(BizException.class,
                    () -> service.handleReport(11L, Map.of("action", "TAKEDOWN_AND_BAN")));

            assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
            verify(interactionAdminClient).releaseReport(eq(11L), any());
            verifyNoInteractions(articleAdminClient, userAdminClient);
            verify(interactionAdminClient, never()).handleReport(eq(11L), any());
        }

        @Test
        void banTargetIsOperatorSelf_precheckRejects() {
            ReportDTO selfReport = reportOf("ARTICLE", 42L, ADMIN_ID);
            when(interactionAdminClient.claimReport(eq(12L), any())).thenReturn(Result.ok(selfReport));

            BizException ex = assertThrows(BizException.class,
                    () -> service.handleReport(12L, Map.of("action", "BAN_USER")));

            assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
            verify(interactionAdminClient).releaseReport(eq(12L), any());
            verifyNoInteractions(userClient, userAdminClient);
            verify(interactionAdminClient, never()).handleReport(eq(12L), any());
        }

        @Test
        void messageReport_banActionAllowed_hideCommentRejected() {
            // V3 私信举报：BAN_USER 合法（目标为普通用户）
            when(interactionAdminClient.claimReport(eq(13L), any())).thenReturn(Result.ok(messageReport));
            when(userClient.getById(9L)).thenReturn(Result.ok(userOf(9L, "USER")));
            when(userAdminClient.ban(eq(9L), any())).thenReturn(Result.ok(new UserInfoDTO()));
            when(interactionAdminClient.handleReport(eq(13L), any())).thenReturn(Result.ok(messageReport));

            Result<ReportDTO> ok = service.handleReport(13L, Map.of("action", "BAN_USER"));
            assertEquals(0, ok.getCode());
            verify(userAdminClient).ban(eq(9L), any());

            // MESSAGE 举报执行 HIDE_COMMENT → 兼容矩阵预检拒绝
            when(interactionAdminClient.claimReport(eq(14L), any())).thenReturn(Result.ok(messageReport));
            BizException ex = assertThrows(BizException.class,
                    () -> service.handleReport(14L, Map.of("action", "HIDE_COMMENT")));
            assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
            verify(interactionAdminClient).releaseReport(eq(14L), any());
            verify(commentAdminClient, never()).reject(any());
        }

        @Test
        void banTargetLookupFails_precheckRejects_withoutTouchingUserBan() {
            when(interactionAdminClient.claimReport(eq(15L), any())).thenReturn(Result.ok(articleReport));
            when(userClient.getById(9L)).thenThrow(new RuntimeException("user-service timeout"));

            BizException ex = assertThrows(BizException.class,
                    () -> service.handleReport(15L, Map.of("action", "BAN_USER")));

            assertEquals(ErrorCode.SERVER_ERROR, ex.getCode());
            verify(interactionAdminClient).releaseReport(eq(15L), any());
            verify(userAdminClient, never()).ban(any(), any());
        }

        @Test
        void finalizeStepThrows_releasesClaim() {
            when(interactionAdminClient.claimReport(eq(16L), any())).thenReturn(Result.ok(articleReport));
            when(interactionAdminClient.handleReport(eq(16L), any()))
                    .thenThrow(new RuntimeException("interaction-service timeout"));

            assertThrows(RuntimeException.class,
                    () -> service.handleReport(16L, Map.of("action", "DISMISS")));

            verify(interactionAdminClient).releaseReport(eq(16L), any());
        }

        @Test
        void messageReport_targetTypeUnknownActionCombination_rejected() {
            // ARTICLE 举报不允许 HIDE_COMMENT
            when(interactionAdminClient.claimReport(eq(17L), any())).thenReturn(Result.ok(articleReport));

            BizException ex = assertThrows(BizException.class,
                    () -> service.handleReport(17L, Map.of("action", "HIDE_COMMENT")));

            assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
            verify(interactionAdminClient).releaseReport(eq(17L), any());
            verify(commentAdminClient, never()).reject(any());
        }

        @Test
        void illegalAction_throws40001_withoutTouchingReport() {
            BizException ex = assertThrows(BizException.class,
                    () -> service.handleReport(1L, Map.of("action", "DELETE_ALL")));

            assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
            verifyNoInteractions(interactionAdminClient, articleAdminClient, commentAdminClient, userAdminClient);
        }

        @Test
        void missingAction_throws40001() {
            BizException ex = assertThrows(BizException.class,
                    () -> service.handleReport(1L, Map.of("note", "无动作")));

            assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
            verifyNoInteractions(interactionAdminClient);
        }

        @Test
        void nonMapBody_throws40001() {
            BizException ex = assertThrows(BizException.class, () -> service.handleReport(1L, "not-a-map"));

            assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
            verifyNoInteractions(interactionAdminClient);
        }

        @Test
        void reportMissing_throws40401() {
            when(interactionAdminClient.claimReport(eq(99L), any())).thenReturn(Result.fail(ErrorCode.NOT_FOUND, "举报不存在"));

            BizException ex = assertThrows(BizException.class,
                    () -> service.handleReport(99L, Map.of("action", "DISMISS")));

            assertEquals(ErrorCode.NOT_FOUND, ex.getCode());
            verify(interactionAdminClient, never()).handleReport(eq(99L), any());
        }

        @Test
        void reportQueryDown_throws50001() {
            when(interactionAdminClient.claimReport(eq(1L), any())).thenReturn(Result.fail(ErrorCode.SERVER_ERROR, "interaction down"));

            BizException ex = assertThrows(BizException.class,
                    () -> service.handleReport(1L, Map.of("action", "DISMISS")));

            assertEquals(ErrorCode.SERVER_ERROR, ex.getCode());
            verify(interactionAdminClient, never()).handleReport(eq(1L), any());
        }

        @Test
        void alreadyHandledReport_throws40901() {
            when(interactionAdminClient.claimReport(eq(1L), any())).thenReturn(Result.fail(ErrorCode.CONFLICT, "该举报已处置"));

            BizException ex = assertThrows(BizException.class,
                    () -> service.handleReport(1L, Map.of("action", "DISMISS")));

            assertEquals(ErrorCode.CONFLICT, ex.getCode());
            verify(interactionAdminClient, never()).handleReport(eq(1L), any());
            verifyNoInteractions(articleAdminClient, commentAdminClient, userAdminClient);
        }

        @Test
        void targetTypeMismatch_throws40001() {
            // 对 COMMENT 举报执行 TAKEDOWN_ARTICLE：类型不匹配直接拒绝并按令牌释放抢占
            when(interactionAdminClient.claimReport(eq(6L), any())).thenReturn(Result.ok(commentReport));

            BizException ex = assertThrows(BizException.class,
                    () -> service.handleReport(6L, Map.of("action", "TAKEDOWN_ARTICLE")));

            assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
            ArgumentCaptor<String> claimTok = ArgumentCaptor.forClass(String.class);
            verify(interactionAdminClient).claimReport(eq(6L), claimTok.capture());
            verify(interactionAdminClient).releaseReport(6L, claimTok.getValue());
            verifyNoInteractions(articleAdminClient);
            verify(interactionAdminClient, never()).handleReport(eq(6L), any());
        }

        @Test
        void banWithoutTargetAuthor_throws40001() {
            ReportDTO noAuthor = reportOf("ARTICLE", 42L, null);
            when(interactionAdminClient.claimReport(eq(7L), any())).thenReturn(Result.ok(noAuthor));

            BizException ex = assertThrows(BizException.class,
                    () -> service.handleReport(7L, Map.of("action", "BAN_USER")));

            assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
            verify(interactionAdminClient).releaseReport(eq(7L), any());
            verifyNoInteractions(userAdminClient);
            verify(interactionAdminClient, never()).handleReport(eq(7L), any());
        }

        @Test
        void sideActionFails_abortsAndReturnsDownstreamError_withoutMarkingHandled() {
            when(interactionAdminClient.claimReport(eq(8L), any())).thenReturn(Result.ok(articleReport));
            when(articleAdminClient.takedown(eq(42L), any()))
                    .thenReturn(Result.fail(ErrorCode.CONFLICT, "文章状态不允许下架"));

            Result<ReportDTO> result = service.handleReport(8L, Map.of("action", "TAKEDOWN_ARTICLE", "note", "违规"));

            assertEquals(ErrorCode.CONFLICT, result.getCode());
            verify(interactionAdminClient).releaseReport(eq(8L), any());
            verify(interactionAdminClient, never()).handleReport(eq(8L), any());
            verifyNoInteractions(userAdminClient);
        }

        @Test
        void handleReportDownstreamError_envelopeReturnedAsIs() {
            when(interactionAdminClient.claimReport(eq(9L), any())).thenReturn(Result.ok(articleReport));
            when(interactionAdminClient.handleReport(eq(9L), any()))
                    .thenReturn(Result.fail(ErrorCode.CONFLICT, "举报状态已变更"));

            Result<ReportDTO> result = service.handleReport(9L, Map.of("action", "DISMISS"));

            assertEquals(ErrorCode.CONFLICT, result.getCode());
            // P1-4：结单未确认成功 → 按令牌释放抢占租约便于重试
            verify(interactionAdminClient).releaseReport(eq(9L), any());
        }
    }

    // ---------- 文章透传 ----------

    @Nested
    @DisplayName("文章接口透传")
    class ArticlePassThrough {

        @BeforeEach
        void login() {
            loginAs(ADMIN_ID, Roles.ADMIN);
        }

        @Test
        void list_passes_page_size_status_reviewStatus_keyword_authorId_through() {
            Result<PageResult<ArticleDetailDTO>> downstream = pageOf(3L, List.of(articleDetail(1L, "A")));
            when(articleAdminClient.listFiltered(2, 20, "TAKEDOWN", "REJECTED", "spring", 9L))
                    .thenReturn(downstream);

            assertSame(downstream, service.listArticles(2, 20, "TAKEDOWN", "REJECTED", "spring", 9L));
            verify(articleAdminClient).listFiltered(2, 20, "TAKEDOWN", "REJECTED", "spring", 9L);
        }

        @Test
        void approve_takedown_restore_pass_through() {
            Result<ArticleDetailDTO> approved = Result.ok(articleDetail(7L, "A"));
            when(articleAdminClient.approve(7L)).thenReturn(approved);
            Result<ArticleDetailDTO> takenDown = Result.ok(articleDetail(8L, "B"));
            when(articleAdminClient.takedown(eq(8L), any())).thenReturn(takenDown);
            Result<ArticleDetailDTO> restored = Result.ok(articleDetail(9L, "C"));
            when(articleAdminClient.restore(9L)).thenReturn(restored);

            assertSame(approved, service.approveArticle(7L));
            assertSame(takenDown, service.takedownArticle(8L, Map.of("reason", "违规")));
            assertSame(restored, service.restoreArticle(9L));
        }

        @Test
        void create_update_publish_withdraw_delete_pass_through() {
            Map<String, Object> body = Map.of("title", "新文章");
            when(articleAdminClient.create(body)).thenReturn(Result.ok(articleDetail(7L, "新文章")));
            when(articleAdminClient.update(7L, body)).thenReturn(Result.ok(articleDetail(7L, "改")));
            when(articleAdminClient.publish(7L)).thenReturn(Result.ok(articleDetail(7L, "发布")));
            when(articleAdminClient.withdraw(7L)).thenReturn(Result.ok(articleDetail(7L, "下架")));
            when(articleAdminClient.delete(7L)).thenReturn(Result.ok());

            service.createArticle(body);
            service.updateArticle(7L, body);
            service.publishArticle(7L);
            service.withdrawArticle(7L);
            service.deleteArticle(7L);

            verify(articleAdminClient).create(body);
            verify(articleAdminClient).update(7L, body);
            verify(articleAdminClient).publish(7L);
            verify(articleAdminClient).withdraw(7L);
            verify(articleAdminClient).delete(7L);
        }

        @Test
        void downstream_error_envelope_is_returned_as_is_for_frontend() {
            Result<ArticleDetailDTO> conflict = Result.fail(ErrorCode.CONFLICT, "文章状态不允许发布");
            when(articleAdminClient.publish(9L)).thenReturn(conflict);

            assertSame(conflict, service.publishArticle(9L));
        }
    }

    // ---------- 评论/用户/媒体/举报透传 ----------

    @Nested
    @DisplayName("评论/用户/媒体/举报透传")
    class OtherPassThrough {

        @BeforeEach
        void login() {
            loginAs(ADMIN_ID, Roles.ADMIN);
        }

        @Test
        void comments_listWithKeyword_andLifecycle() {
            Result<PageResult<CommentNodeDTO>> downstream = pageOf(6L, commentList(2));
            when(commentAdminClient.listWithKeyword(1, 10, "PENDING", "广告")).thenReturn(downstream);
            when(commentAdminClient.listWithKeyword(1, 10, null, null)).thenReturn(downstream);
            when(commentAdminClient.approve(12L)).thenReturn(Result.ok());
            when(commentAdminClient.reject(13L)).thenReturn(Result.ok());
            when(commentAdminClient.delete(14L)).thenReturn(Result.ok());

            assertSame(downstream, service.listComments(1, 10, "PENDING", "广告"));
            assertSame(downstream, service.listComments(1, 10, null, null));
            service.approveComment(12L);
            service.rejectComment(13L);
            service.deleteComment(14L);

            verify(commentAdminClient).listWithKeyword(1, 10, "PENDING", "广告");
            verify(commentAdminClient).listWithKeyword(1, 10, null, null);
            verify(commentAdminClient).approve(12L);
            verify(commentAdminClient).reject(13L);
            verify(commentAdminClient).delete(14L);
        }

        @Test
        void users_listByStatus_ban_unban_role() {
            Result<PageResult<UserInfoDTO>> downstream = Result.ok(
                    PageResult.of(1L, List.of(new UserInfoDTO(5L, "alice", "Alice", null, null, "USER", CREATED_AT))));
            when(userAdminClient.listByStatus(1, 10, "ali", "BANNED")).thenReturn(downstream);
            when(userAdminClient.ban(eq(5L), any())).thenReturn(Result.ok(new UserInfoDTO()));
            when(userAdminClient.unban(5L)).thenReturn(Result.ok(new UserInfoDTO()));
            Map<String, Object> roleBody = Map.of("role", "ADMIN");
            when(userAdminClient.updateRole(5L, roleBody)).thenReturn(Result.ok());

            assertSame(downstream, service.listUsers(1, 10, "ali", "BANNED"));
            service.banUser(5L, Map.of("reason", "刷屏"));
            service.unbanUser(5L);
            service.updateUserRole(5L, roleBody);

            verify(userAdminClient).listByStatus(1, 10, "ali", "BANNED");
            verify(userAdminClient).ban(eq(5L), any());
            verify(userAdminClient).unban(5L);
            verify(userAdminClient).updateRole(5L, roleBody);
        }

        @Test
        void media_passes_page_size_through() {
            Result<PageResult<MediaDTO>> downstream = Result.ok(PageResult.of(2L, List.of()));
            when(mediaClient.list(3, 15)).thenReturn(downstream);

            assertSame(downstream, service.listMedia(3, 15));
            verify(mediaClient).list(3, 15);
        }

        @Test
        void reports_passes_page_size_status_targetType_through() {
            Result<PageResult<ReportDTO>> downstream =
                    pageOf(2L, List.of(report(1L), report(2L)));
            when(interactionAdminClient.listReports(2, 15, "RESOLVED", "ARTICLE")).thenReturn(downstream);

            assertSame(downstream, service.listReports(2, 15, "RESOLVED", "ARTICLE"));
            verify(interactionAdminClient).listReports(2, 15, "RESOLVED", "ARTICLE");
        }
    }

    // ---------- 测试数据 ----------

    private static void loginAs(long id, String role) {
        UserContext.set(new UserContext.UserPrincipal(id, "admin", role));
    }

    private static <T> Result<PageResult<T>> pageOf(long total, List<T> list) {
        return Result.ok(PageResult.of(total, list));
    }

    private static List<ArticleDetailDTO> articleList(long totalIdSeed, int count) {
        return java.util.stream.IntStream.rangeClosed(1, count)
                .mapToObj(i -> articleDetail(totalIdSeed + i, "文章" + i))
                .toList();
    }

    private static ArticleDetailDTO articleDetail(long id, String title) {
        ArticleDetailDTO dto = new ArticleDetailDTO();
        dto.setId(id);
        dto.setTitle(title);
        dto.setSummary("这是摘要");
        dto.setAuthorId(ADMIN_ID);
        dto.setAuthorName("alice");
        dto.setCategoryId(3L);
        dto.setCategoryName("后端");
        dto.setTags(List.of("spring"));
        dto.setViewCount(10L);
        dto.setCreatedAt(CREATED_AT);
        dto.setContent("# 正文");
        dto.setStatus("DRAFT");
        return dto;
    }

    private static List<CommentNodeDTO> commentList(int count) {
        return java.util.stream.IntStream.rangeClosed(1, count)
                .mapToObj(i -> {
                    CommentNodeDTO node = new CommentNodeDTO();
                    node.setId((long) i);
                    node.setArticleId(100L);
                    node.setUserId(USER_ID);
                    node.setUsername("bob");
                    node.setContent("评论" + i);
                    node.setStatus("PENDING");
                    node.setCreatedAt(CREATED_AT);
                    return node;
                })
                .toList();
    }

    private static ReportDTO report(long id) {
        ReportDTO dto = reportOf("ARTICLE", 42L, 9L);
        dto.setId(id);
        return dto;
    }

    private static ReportDTO reportOf(String targetType, long targetId, Long targetAuthorId) {
        ReportDTO dto = new ReportDTO();
        dto.setId(1L);
        dto.setReporterId(USER_ID);
        dto.setReporterName("bob");
        dto.setTargetType(targetType);
        dto.setTargetId(targetId);
        dto.setTargetAuthorId(targetAuthorId);
        dto.setReasonType("SPAM");
        dto.setStatus("PENDING");
        dto.setCreatedAt(CREATED_AT);
        return dto;
    }

    private static UserInfoDTO userOf(long id, String role) {
        return new UserInfoDTO(id, "bob", "Bob", null, null, role, CREATED_AT);
    }
}
