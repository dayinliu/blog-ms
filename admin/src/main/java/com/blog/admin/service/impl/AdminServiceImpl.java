package com.blog.admin.service.impl;

import com.blog.admin.dto.DashboardDTO;
import com.blog.admin.service.AdminService;
import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * admin-service 实现（契约 v2.0）。
 *
 * <p>鉴权：每个方法先 {@code UserContext.requireAdmin()} —— 未登录 40101、非 ADMIN 40301。
 * 仪表盘：在 v1.0 六次 Feign 基础上扩展 article/user/interaction 运营统计与待处理举报列表
 * （共 10 次），任一统计信封缺失 → 50001（全局异常处理器兜底）。
 * 举报一站式处置：action 白名单校验 → 举报单查与 PENDING 状态校验（已处置 40901）→
 * 按 action 联动 article takedown / comment reject / user ban → 更新举报单并发 report.handled。
 * 联动子动作失败时中止处置并原样透传下游错误信封（举报单保持 PENDING 可重试）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminServiceImpl implements AdminService {

    private static final int DASHBOARD_LIST_SIZE = 5;

    /** 举报处置 action 白名单（契约 v2.0 §3.7）。 */
    private static final Set<String> HANDLE_ACTIONS = Set.of(
            "DISMISS", "NONE", "TAKEDOWN_ARTICLE", "HIDE_COMMENT",
            "BAN_USER", "TAKEDOWN_AND_BAN", "HIDE_AND_BAN");

    private static final String REPORT_STATUS_PENDING = "PENDING";

    private final ArticleAdminClient articleAdminClient;
    private final ArticleInternalClient articleInternalClient;
    private final CommentAdminClient commentAdminClient;
    private final UserAdminClient userAdminClient;
    private final UserClient userClient;
    private final InteractionAdminClient interactionAdminClient;
    private final InteractionInternalClient interactionInternalClient;
    private final MediaClient mediaClient;

    @Override
    public DashboardDTO dashboard() {
        UserContext.requireAdmin();

        // v1.0 既有聚合：最近文章 / 发布数 / 评论计数 / 待审评论 / 用户总数 / 媒体总数
        PageResult<ArticleDetailDTO> allArticles =
                requirePage(articleAdminClient.list(1, DASHBOARD_LIST_SIZE, null, null), "article");
        PageResult<ArticleDetailDTO> published =
                requirePage(articleAdminClient.list(1, 1, "PUBLISHED", null), "article");
        PageResult<CommentNodeDTO> allComments =
                requirePage(commentAdminClient.list(1, 1, null), "comment");
        PageResult<CommentNodeDTO> pending =
                requirePage(commentAdminClient.list(1, DASHBOARD_LIST_SIZE, "PENDING"), "comment");
        PageResult<UserInfoDTO> users =
                requirePage(userAdminClient.list(1, 1, null), "user");
        PageResult<MediaDTO> media =
                requirePage(mediaClient.list(1, 1), "media");

        // v2.0 扩展聚合：文章运营统计 / 用户运营统计 / 互动运营统计 / 待处理举报列表
        ArticlePlatformStatsDTO articleStats =
                requireData(articleInternalClient.platformStats(), "article");
        UserStatsDTO userStats = requireData(userClient.stats(), "user");
        InteractionPlatformStatsDTO interactionStats =
                requireData(interactionInternalClient.platformStats(), "interaction");
        PageResult<ReportDTO> pendingReports =
                requirePage(interactionAdminClient.listReports(1, DASHBOARD_LIST_SIZE, "PENDING", null), "interaction");

        DashboardDTO dto = new DashboardDTO();
        dto.setArticleTotal(articleStats.getArticleTotal() == null
                ? allArticles.getTotal() : articleStats.getArticleTotal());
        dto.setPublishedTotal(articleStats.getPublishedTotal() == null
                ? published.getTotal() : articleStats.getPublishedTotal());
        dto.setCommentTotal(allComments.getTotal());
        dto.setPendingComments(pending.getTotal());
        dto.setUserTotal(users.getTotal());
        dto.setMediaTotal(media.getTotal());
        // 契约：recentArticles 为 ArticleCardDTO 列表 —— 显式降级映射，避免把 content/status 带给前端
        List<ArticleDetailDTO> recentRows = allArticles.getList() == null ? List.of() : allArticles.getList();
        List<CommentNodeDTO> pendingRows = pending.getList() == null ? List.of() : pending.getList();
        dto.setRecentArticles(recentRows.stream()
                .limit(DASHBOARD_LIST_SIZE).map(AdminServiceImpl::toCard).toList());
        dto.setPendingList(pendingRows.stream().limit(DASHBOARD_LIST_SIZE).toList());

        // v2.0 运营统计字段
        dto.setBannedUsers(nvl(userStats.getBannedUsers()));
        dto.setNewUsers7d(nvl(userStats.getNewUsers7d()));
        dto.setDraftTotal(nvl(articleStats.getDraftTotal()));
        dto.setOfflineTotal(nvl(articleStats.getOfflineTotal()));
        dto.setTakedownArticles(nvl(articleStats.getTakedownTotal()));
        dto.setPendingReviewArticles(nvl(articleStats.getPendingReviewTotal()));
        dto.setUnreviewedArticles(nvl(articleStats.getUnreviewedTotal()));
        dto.setTotalViews(nvl(articleStats.getTotalViews()));
        dto.setPendingReports(nvl(interactionStats.getPendingReports()));
        dto.setTotalLikes(nvl(interactionStats.getTotalLikes()));
        dto.setTotalFavorites(nvl(interactionStats.getTotalFavorites()));
        dto.setTotalFollows(nvl(interactionStats.getTotalFollows()));
        dto.setRecentReports(pendingReports.getList() == null
                ? List.of() : pendingReports.getList().stream().limit(DASHBOARD_LIST_SIZE).toList());
        return dto;
    }

    // ---------- 文章管理 ----------

    @Override
    public Result<PageResult<ArticleDetailDTO>> listArticles(int page, int size, String status,
                                                             String reviewStatus, String keyword, Long authorId) {
        UserContext.requireAdmin();
        return articleAdminClient.listFiltered(page, size, status, reviewStatus, keyword, authorId);
    }

    @Override
    public Result<ArticleDetailDTO> createArticle(Object body) {
        UserContext.requireAdmin();
        return articleAdminClient.create(body);
    }

    @Override
    public Result<ArticleDetailDTO> updateArticle(Long id, Object body) {
        UserContext.requireAdmin();
        return articleAdminClient.update(id, body);
    }

    @Override
    public Result<ArticleDetailDTO> publishArticle(Long id) {
        UserContext.requireAdmin();
        return articleAdminClient.publish(id);
    }

    @Override
    public Result<ArticleDetailDTO> withdrawArticle(Long id) {
        UserContext.requireAdmin();
        return articleAdminClient.withdraw(id);
    }

    @Override
    public Result<Void> deleteArticle(Long id) {
        UserContext.requireAdmin();
        return articleAdminClient.delete(id);
    }

    @Override
    public Result<ArticleDetailDTO> approveArticle(Long id) {
        UserContext.requireAdmin();
        return articleAdminClient.approve(id);
    }

    @Override
    public Result<ArticleDetailDTO> takedownArticle(Long id, Object body) {
        UserContext.requireAdmin();
        return articleAdminClient.takedown(id, body);
    }

    @Override
    public Result<ArticleDetailDTO> restoreArticle(Long id) {
        UserContext.requireAdmin();
        return articleAdminClient.restore(id);
    }

    // ---------- 评论管理 ----------

    @Override
    public Result<PageResult<CommentNodeDTO>> listComments(int page, int size, String status, String keyword) {
        UserContext.requireAdmin();
        return commentAdminClient.listWithKeyword(page, size, status, keyword);
    }

    @Override
    public Result<Void> approveComment(Long id) {
        UserContext.requireAdmin();
        return commentAdminClient.approve(id);
    }

    @Override
    public Result<Void> rejectComment(Long id) {
        UserContext.requireAdmin();
        return commentAdminClient.reject(id);
    }

    @Override
    public Result<Void> deleteComment(Long id) {
        UserContext.requireAdmin();
        return commentAdminClient.delete(id);
    }

    // ---------- 用户管理 ----------

    @Override
    public Result<PageResult<UserInfoDTO>> listUsers(int page, int size, String keyword, String status) {
        UserContext.requireAdmin();
        return userAdminClient.listByStatus(page, size, keyword, status);
    }

    @Override
    public Result<Void> updateUserRole(Long id, Object body) {
        UserContext.requireAdmin();
        return userAdminClient.updateRole(id, body);
    }

    @Override
    public Result<UserInfoDTO> banUser(Long id, Object body) {
        UserContext.requireAdmin();
        return userAdminClient.ban(id, body);
    }

    @Override
    public Result<UserInfoDTO> unbanUser(Long id) {
        UserContext.requireAdmin();
        return userAdminClient.unban(id);
    }

    // ---------- 媒体管理 ----------

    @Override
    public Result<PageResult<MediaDTO>> listMedia(int page, int size) {
        UserContext.requireAdmin();
        return mediaClient.list(page, size);
    }

    // ---------- 举报管理 ----------

    @Override
    public Result<PageResult<ReportDTO>> listReports(int page, int size, String status, String targetType) {
        UserContext.requireAdmin();
        return interactionAdminClient.listReports(page, size, status, targetType);
    }

    @Override
    @SuppressWarnings("unchecked")
    public Result<ReportDTO> handleReport(Long id, Object body) {
        UserContext.requireAdmin();

        // 1. 解析请求体 {action, note}
        if (!(body instanceof Map)) {
            throw BizException.badRequest("请求体必须为 JSON 对象 {action, note}");
        }
        Map<String, Object> request = (Map<String, Object>) body;
        String action = str(request.get("action"));
        String note = str(request.get("note"));
        if (action == null || !HANDLE_ACTIONS.contains(action)) {
            throw BizException.badRequest("非法处置 action: " + action
                    + "，允许值：DISMISS/NONE/TAKEDOWN_ARTICLE/HIDE_COMMENT/BAN_USER/TAKEDOWN_AND_BAN/HIDE_AND_BAN");
        }

        // 2. B1：先在 interaction-service 携带唯一抢占令牌原子抢占举报单（PENDING 或超时租约 PROCESSING → PROCESSING）
        String claimToken = UUID.randomUUID().toString();
        Result<ReportDTO> claimResp = interactionAdminClient.claimReport(id, claimToken);
        if (claimResp == null || claimResp.getCode() != Result.OK || claimResp.getData() == null) {
            if (claimResp != null && claimResp.getCode() == ErrorCode.NOT_FOUND) {
                throw BizException.notFound("举报不存在");
            }
            if (claimResp != null && claimResp.getCode() == ErrorCode.CONFLICT) {
                throw BizException.conflict(claimResp.getMessage() == null ? "该举报已处置，请勿重复操作" : claimResp.getMessage());
            }
            throw new BizException(ErrorCode.SERVER_ERROR, "interaction-service 举报抢占失败");
        }
        ReportDTO report = claimResp.getData();

        // 3. 按 action 联动执行幂等处罚（下游业务拒绝或异常时按令牌回退抢占，避免迟到请求误释他人租约）
        String reason = note == null || note.isBlank() ? "举报核实违规" : note;
        try {
            Result<?> sideActionResult = executeSideActions(action, report, reason);
            if (sideActionResult != null && sideActionResult.getCode() != Result.OK) {
                log.warn("举报联动处置失败，回退抢占状态 reportId={} action={} code={}",
                        id, action, sideActionResult.getCode());
                releaseReportQuietly(id, claimToken);
                @SuppressWarnings("unchecked")
                Result<ReportDTO> failed = (Result<ReportDTO>) sideActionResult;
                return failed;
            }
        } catch (RuntimeException ex) {
            releaseReportQuietly(id, claimToken);
            throw ex;
        }

        // 4. 校验令牌一致并原子结单（PROCESSING + claimToken → RESOLVED/DISMISSED）并发 report.handled
        Map<String, Object> handleBody = new HashMap<>();
        handleBody.put("status", "DISMISS".equals(action) ? "DISMISSED" : "RESOLVED");
        handleBody.put("handleAction", action);
        handleBody.put("handleNote", note);
        handleBody.put("claimToken", claimToken);
        return interactionAdminClient.handleReport(id, handleBody);
    }

    @Override
    public Result<Void> releaseReport(Long id) {
        UserContext.requireAdmin();
        return interactionAdminClient.releaseReport(id, null);
    }

    private void releaseReportQuietly(Long id, String claimToken) {
        try {
            interactionAdminClient.releaseReport(id, claimToken);
        } catch (Exception e) {
            log.warn("回退举报抢占状态失败 reportId={}: {}", id, e.getMessage());
        }
    }

    /** 按白名单 action 联动执行领域处罚；无需处罚（DISMISS/NONE）返回 null。 */
    private Result<?> executeSideActions(String action, ReportDTO report, String reason) {
        switch (action) {
            case "TAKEDOWN_ARTICLE", "TAKEDOWN_AND_BAN" -> {
                requireTargetType(report, "ARTICLE", action);
                Result<ArticleDetailDTO> r = articleAdminClient.takedown(report.getTargetId(),
                        Map.of("reason", reason));
                if (r == null || r.getCode() != Result.OK) {
                    return r;
                }
            }
            default -> { /* 无文章侧动作 */ }
        }
        switch (action) {
            case "HIDE_COMMENT", "HIDE_AND_BAN" -> {
                requireTargetType(report, "COMMENT", action);
                Result<Void> r = commentAdminClient.reject(report.getTargetId());
                if (r == null || r.getCode() != Result.OK) {
                    return r;
                }
            }
            default -> { /* 无评论侧动作 */ }
        }
        switch (action) {
            case "BAN_USER", "TAKEDOWN_AND_BAN", "HIDE_AND_BAN" -> {
                if (report.getTargetAuthorId() == null) {
                    throw BizException.badRequest("举报单缺少被举报作者信息，无法执行 " + action);
                }
                Result<UserInfoDTO> r = userAdminClient.ban(report.getTargetAuthorId(),
                        Map.of("reason", reason));
                if (r == null || r.getCode() != Result.OK) {
                    return r;
                }
            }
            default -> { /* 无用户侧动作 */ }
        }
        return null;
    }

    /** action 与举报目标类型一致性防御校验：避免把评论 id 当文章 id 下架。 */
    private static void requireTargetType(ReportDTO report, String expected, String action) {
        if (!expected.equalsIgnoreCase(report.getTargetType())) {
            throw BizException.badRequest("处置动作 " + action + " 仅适用于 " + expected
                    + " 类型举报，当前举报目标为 " + report.getTargetType());
        }
    }

    // ---------- 内部工具 ----------

    /** 下游分页聚合结果校验：信封缺失/code!=0/data 为空一律视为下游聚合失败（50001）。 */
    private static <T> PageResult<T> requirePage(Result<PageResult<T>> result, String downstream) {
        if (result == null || result.getCode() != Result.OK || result.getData() == null) {
            throw new BizException(ErrorCode.SERVER_ERROR, downstream + "-service 数据聚合失败");
        }
        return result.getData();
    }

    /** 下游单对象统计校验：信封缺失/code!=0/data 为空一律视为下游聚合失败（50001）。 */
    private static <T> T requireData(Result<T> result, String downstream) {
        if (result == null || result.getCode() != Result.OK || result.getData() == null) {
            throw new BizException(ErrorCode.SERVER_ERROR, downstream + "-service 数据聚合失败");
        }
        return result.getData();
    }

    private static long nvl(Long value) {
        return value == null ? 0L : value;
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }

    /** ArticleDetailDTO → ArticleCardDTO：契约要求看板只带卡片字段（含 v2 扩展字段）。 */
    private static ArticleCardDTO toCard(ArticleDetailDTO detail) {
        ArticleCardDTO card = new ArticleCardDTO();
        card.setId(detail.getId());
        card.setTitle(detail.getTitle());
        card.setSummary(detail.getSummary());
        card.setCoverUrl(detail.getCoverUrl());
        card.setAuthorId(detail.getAuthorId());
        card.setAuthorName(detail.getAuthorName());
        card.setAuthorNickname(detail.getAuthorNickname());
        card.setAuthorAvatar(detail.getAuthorAvatar());
        card.setCategoryId(detail.getCategoryId());
        card.setCategoryName(detail.getCategoryName());
        card.setTags(detail.getTags());
        card.setViewCount(detail.getViewCount());
        card.setLikeCount(detail.getLikeCount());
        card.setFavoriteCount(detail.getFavoriteCount());
        card.setCommentCount(detail.getCommentCount());
        card.setStatus(detail.getStatus());
        card.setReviewStatus(detail.getReviewStatus());
        card.setPublishedAt(detail.getPublishedAt());
        card.setCreatedAt(detail.getCreatedAt());
        return card;
    }
}
