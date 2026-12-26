package com.blog.admin.controller;

import com.blog.admin.dto.DashboardDTO;
import com.blog.admin.service.AdminService;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.contract.dto.ArticleDetailDTO;
import com.blog.contract.dto.CommentNodeDTO;
import com.blog.contract.dto.MediaDTO;
import com.blog.contract.dto.ReportDTO;
import com.blog.contract.dto.UserInfoDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台接口（契约 v2.0 §3.7，前缀 /api/v1/admin）。全部 [ADMIN]，
 * 鉴权在 service 层统一 {@code UserContext.requireAdmin()}（未登录 40101、非 ADMIN 40301）。
 * 透传接口原样返回下游服务的 Result 信封，Controller 保持契约路径不变。
 */
@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
public class AdminController {

    private final AdminService adminService;

    /** 运营统计看板 [ADMIN]：六服务聚合（含封禁/新增用户、草稿/下架/待巡检文章、待处理举报、互动总量）。 */
    @GetMapping("/dashboard")
    public Result<DashboardDTO> dashboard() {
        return Result.ok(adminService.dashboard());
    }

    // ---------- 文章管理 ----------

    /** 文章分页（全状态）[ADMIN]：?page&size&status&reviewStatus&keyword&authorId，透传 article-service。 */
    @GetMapping("/articles")
    public Result<PageResult<ArticleDetailDTO>> listArticles(@RequestParam(defaultValue = "1") int page,
                                                             @RequestParam(defaultValue = "10") int size,
                                                             @RequestParam(required = false) String status,
                                                             @RequestParam(required = false) String reviewStatus,
                                                             @RequestParam(required = false) String keyword,
                                                             @RequestParam(required = false) Long authorId) {
        return adminService.listArticles(page, size, status, reviewStatus, keyword, authorId);
    }

    /** 创建文章 [ADMIN]：透传，下游落库 status=DRAFT。 */
    @PostMapping("/articles")
    public Result<ArticleDetailDTO> createArticle(@RequestBody Object body) {
        return adminService.createArticle(body);
    }

    /** 更新文章 [ADMIN]。 */
    @PutMapping("/articles/{id}")
    public Result<ArticleDetailDTO> updateArticle(@PathVariable Long id, @RequestBody Object body) {
        return adminService.updateArticle(id, body);
    }

    /** 发布文章 [ADMIN]：DRAFT→PUBLISHED。 */
    @PostMapping("/articles/{id}/publish")
    public Result<ArticleDetailDTO> publishArticle(@PathVariable Long id) {
        return adminService.publishArticle(id);
    }

    /** 下架文章 [ADMIN]：PUBLISHED→DRAFT。 */
    @PostMapping("/articles/{id}/withdraw")
    public Result<ArticleDetailDTO> withdrawArticle(@PathVariable Long id) {
        return adminService.withdrawArticle(id);
    }

    /** 删除文章 [ADMIN]：下游逻辑删除 + 发 article.deleted。 */
    @DeleteMapping("/articles/{id}")
    public Result<Void> deleteArticle(@PathVariable Long id) {
        return adminService.deleteArticle(id);
    }

    /** 事后审核合规 [ADMIN]：reviewStatus=APPROVED；PENDING_REVIEW 同时复审上架并重入索引。 */
    @PutMapping("/articles/{id}/approve")
    public Result<ArticleDetailDTO> approveArticle(@PathVariable Long id) {
        return adminService.approveArticle(id);
    }

    /** 违规下架 [ADMIN]：{reason} → status=TAKEDOWN + 发 article.takedown（移出 ES 并通知作者）。 */
    @PostMapping("/articles/{id}/takedown")
    public Result<ArticleDetailDTO> takedownArticle(@PathVariable Long id, @RequestBody Object body) {
        return adminService.takedownArticle(id, body);
    }

    /** 恢复上架 [ADMIN]：TAKEDOWN/OFFLINE → PUBLISHED + 发 article.published。 */
    @PostMapping("/articles/{id}/restore")
    public Result<ArticleDetailDTO> restoreArticle(@PathVariable Long id) {
        return adminService.restoreArticle(id);
    }

    // ---------- 评论管理 ----------

    /** 评论审核分页 [ADMIN]：?page&size&status(APPROVED/REJECTED/PENDING)&keyword。 */
    @GetMapping("/comments")
    public Result<PageResult<CommentNodeDTO>> listComments(@RequestParam(defaultValue = "1") int page,
                                                           @RequestParam(defaultValue = "10") int size,
                                                           @RequestParam(required = false) String status,
                                                           @RequestParam(required = false) String keyword) {
        return adminService.listComments(page, size, status, keyword);
    }

    /** 审核通过/恢复展示 [ADMIN]：下游 APPROVED + 发 comment.approved。 */
    @PutMapping("/comments/{id}/approve")
    public Result<Void> approveComment(@PathVariable Long id) {
        return adminService.approveComment(id);
    }

    /** 审核拒绝/隐藏 [ADMIN]：下游 REJECTED + 发 comment.hidden。 */
    @PutMapping("/comments/{id}/reject")
    public Result<Void> rejectComment(@PathVariable Long id) {
        return adminService.rejectComment(id);
    }

    /** 删除评论 [ADMIN]：下游逻辑删除 + 发 comment.deleted。 */
    @DeleteMapping("/comments/{id}")
    public Result<Void> deleteComment(@PathVariable Long id) {
        return adminService.deleteComment(id);
    }

    // ---------- 用户管理 ----------

    /** 用户分页 [ADMIN]：?page&size&keyword&status(ACTIVE/BANNED)。 */
    @GetMapping("/users")
    public Result<PageResult<UserInfoDTO>> listUsers(@RequestParam(defaultValue = "1") int page,
                                                     @RequestParam(defaultValue = "10") int size,
                                                     @RequestParam(required = false) String keyword,
                                                     @RequestParam(required = false) String status) {
        return adminService.listUsers(page, size, keyword, status);
    }

    /** 角色调整 [ADMIN]：{role} USER/ADMIN。 */
    @PutMapping("/users/{id}/role")
    public Result<Void> updateUserRole(@PathVariable Long id, @RequestBody Object body) {
        return adminService.updateUserRole(id, body);
    }

    /** 封禁用户 [ADMIN]：{reason} → 下游落库 + 写 Redis 封禁态（登录/网关双重拦截）。 */
    @PutMapping("/users/{id}/ban")
    public Result<UserInfoDTO> banUser(@PathVariable Long id, @RequestBody Object body) {
        return adminService.banUser(id, body);
    }

    /** 解封用户 [ADMIN]：下游落库 + 删 Redis 封禁态。 */
    @PutMapping("/users/{id}/unban")
    public Result<UserInfoDTO> unbanUser(@PathVariable Long id) {
        return adminService.unbanUser(id);
    }

    // ---------- 媒体管理 ----------

    /** 媒体分页 [ADMIN]：?page&size。 */
    @GetMapping("/media")
    public Result<PageResult<MediaDTO>> listMedia(@RequestParam(defaultValue = "1") int page,
                                                  @RequestParam(defaultValue = "10") int size) {
        return adminService.listMedia(page, size);
    }

    // ---------- 举报管理 ----------

    /** 举报分页 [ADMIN]：?page&size&status(PENDING/RESOLVED/DISMISSED)&targetType(ARTICLE/COMMENT)。 */
    @GetMapping("/reports")
    public Result<PageResult<ReportDTO>> listReports(@RequestParam(defaultValue = "1") int page,
                                                     @RequestParam(defaultValue = "10") int size,
                                                     @RequestParam(required = false) String status,
                                                     @RequestParam(required = false) String targetType) {
        return adminService.listReports(page, size, status, targetType);
    }

    /**
     * 一站式处置举报 [ADMIN]：{action(DISMISS|NONE|TAKEDOWN_ARTICLE|HIDE_COMMENT|BAN_USER|TAKEDOWN_AND_BAN|HIDE_AND_BAN), note}。
     * 按 action 联动 article takedown / comment reject / user ban 后更新举报单并发 report.handled；
     * 非法 action 40001，已处置 40901，目标类型不匹配 40001。
     */
    @PutMapping("/reports/{id}/handle")
    public Result<ReportDTO> handleReport(@PathVariable Long id, @RequestBody Object body) {
        return adminService.handleReport(id, body);
    }

    /** 释放超时滞留的 PROCESSING 举报单回 PENDING，供管理员手动恢复并重新处置 [ADMIN]。 */
    @PostMapping("/reports/{id}/release")
    public Result<Void> releaseReport(@PathVariable Long id) {
        return adminService.releaseReport(id);
    }
}
