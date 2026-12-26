package com.blog.admin.service;

import com.blog.admin.dto.DashboardDTO;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.contract.dto.ArticleDetailDTO;
import com.blog.contract.dto.CommentNodeDTO;
import com.blog.contract.dto.MediaDTO;
import com.blog.contract.dto.ReportDTO;
import com.blog.contract.dto.UserInfoDTO;

/**
 * admin-service BFF（契约 v2.0）：运营统计看板 + 管理接口透传 + 举报一站式联动处置。
 *
 * <p>全部接口要求 ADMIN 角色（service 层 {@code UserContext.requireAdmin()} 校验：
 * 未登录 40101、非 ADMIN 40301）。透传方法原样返回下游 Result 信封，
 * 下游返回的 code!=0 错误（如 40001/40901）由前端直接消费。</p>
 */
public interface AdminService {

    /** GET /api/v1/admin/dashboard：聚合 article/user/interaction 运营统计 + 评论/媒体计数 + 最近列表。 */
    DashboardDTO dashboard();

    // ---------- 文章管理 ----------

    /** GET /api/v1/admin/articles：透传 article/admin/list（全状态分页，支持 status/reviewStatus/keyword/authorId）。 */
    Result<PageResult<ArticleDetailDTO>> listArticles(int page, int size, String status,
                                                      String reviewStatus, String keyword, Long authorId);

    /** POST /api/v1/admin/articles：透传创建文章。 */
    Result<ArticleDetailDTO> createArticle(Object body);

    /** PUT /api/v1/admin/articles/{id}：透传更新文章。 */
    Result<ArticleDetailDTO> updateArticle(Long id, Object body);

    /** POST /api/v1/admin/articles/{id}/publish：透传发布。 */
    Result<ArticleDetailDTO> publishArticle(Long id);

    /** POST /api/v1/admin/articles/{id}/withdraw：透传下架。 */
    Result<ArticleDetailDTO> withdrawArticle(Long id);

    /** DELETE /api/v1/admin/articles/{id}：透传删除。 */
    Result<Void> deleteArticle(Long id);

    /** PUT /api/v1/admin/articles/{id}/approve：透传事后审核合规（PENDING_REVIEW 同时复审上架）。 */
    Result<ArticleDetailDTO> approveArticle(Long id);

    /** POST /api/v1/admin/articles/{id}/takedown：透传违规下架（{reason}）。 */
    Result<ArticleDetailDTO> takedownArticle(Long id, Object body);

    /** POST /api/v1/admin/articles/{id}/restore：透传恢复上架。 */
    Result<ArticleDetailDTO> restoreArticle(Long id);

    // ---------- 评论管理 ----------

    /** GET /api/v1/admin/comments：透传 comment/admin/list（按状态与关键字分页）。 */
    Result<PageResult<CommentNodeDTO>> listComments(int page, int size, String status, String keyword);

    /** PUT /api/v1/admin/comments/{id}/approve：透传审核通过/恢复展示。 */
    Result<Void> approveComment(Long id);

    /** PUT /api/v1/admin/comments/{id}/reject：透传审核拒绝/隐藏。 */
    Result<Void> rejectComment(Long id);

    /** DELETE /api/v1/admin/comments/{id}：透传删除评论。 */
    Result<Void> deleteComment(Long id);

    // ---------- 用户管理 ----------

    /** GET /api/v1/admin/users：透传 user/list（关键字与状态分页）。 */
    Result<PageResult<UserInfoDTO>> listUsers(int page, int size, String keyword, String status);

    /** PUT /api/v1/admin/users/{id}/role：透传角色调整。 */
    Result<Void> updateUserRole(Long id, Object body);

    /** PUT /api/v1/admin/users/{id}/ban：透传封禁（{reason}）。 */
    Result<UserInfoDTO> banUser(Long id, Object body);

    /** PUT /api/v1/admin/users/{id}/unban：透传解封。 */
    Result<UserInfoDTO> unbanUser(Long id);

    // ---------- 媒体管理 ----------

    /** GET /api/v1/admin/media：透传 media/list。 */
    Result<PageResult<MediaDTO>> listMedia(int page, int size);

    // ---------- 举报管理 ----------

    /** GET /api/v1/admin/reports：透传 interaction 举报分页 ?page&size&status&targetType。 */
    Result<PageResult<ReportDTO>> listReports(int page, int size, String status, String targetType);

    /**
     * PUT /api/v1/admin/reports/{id}/handle：一站式联动处置 {action, note}。
     * 校验 action 白名单；举报已非 PENDING 抛 40901；按 action 先联动
     * article takedown / comment reject / user ban，最后更新举报单并发 report.handled。
     */
    Result<ReportDTO> handleReport(Long id, Object body);

    /** POST /api/v1/admin/reports/{id}/release：释放超时滞留的 PROCESSING 举报单回 PENDING。 */
    Result<Void> releaseReport(Long id);
}
