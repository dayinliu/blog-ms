package com.blog.admin.dto;

import com.blog.contract.dto.ArticleCardDTO;
import com.blog.contract.dto.CommentNodeDTO;
import com.blog.contract.dto.ReportDTO;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * 管理端仪表盘聚合结果（契约 v2.0 运营统计看板）：BFF 聚合六个下游服务的统计与列表。
 * v1.0 全部字段保留，v2.0 扩展封禁/新增用户、草稿/自主下架/违规下架/待巡检文章、
 * 待处理举报、平台互动总量与最近举报列表。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DashboardDTO {

    // ---------- v1.0 既有字段 ----------

    /** 文章总数（全状态）。 */
    private long articleTotal;
    /** 已发布文章数。 */
    private long publishedTotal;
    /** 评论总数（全状态）。 */
    private long commentTotal;
    /** 待审核评论数（PENDING）。 */
    private long pendingComments;
    /** 用户总数。 */
    private long userTotal;
    /** 媒体文件总数。 */
    private long mediaTotal;
    /** 最近 5 篇文章（全状态）。 */
    private List<ArticleCardDTO> recentArticles = new ArrayList<>();
    /** 待审核评论前 5 条。 */
    private List<CommentNodeDTO> pendingList = new ArrayList<>();

    // ---------- 契约 v2.0 扩展 ----------

    /** 封禁用户数（user-service）。 */
    private long bannedUsers;
    /** 近 7 天新增用户数（user-service）。 */
    private long newUsers7d;
    /** 草稿文章数（article-service）。 */
    private long draftTotal;
    /** 作者自主下架（OFFLINE）文章数（article-service）。 */
    private long offlineTotal;
    /** 违规下架（TAKEDOWN）文章数（article-service）。 */
    private long takedownArticles;
    /** 申诉待复审（PENDING_REVIEW）文章数（article-service）。 */
    private long pendingReviewArticles;
    /** 待巡检（UNREVIEWED）文章数（article-service）。 */
    private long unreviewedArticles;
    /** 待处理举报数（interaction-service）。 */
    private long pendingReports;
    /** 平台总阅读量（article-service）。 */
    private long totalViews;
    /** 平台总点赞数（interaction-service）。 */
    private long totalLikes;
    /** 平台总收藏数（interaction-service）。 */
    private long totalFavorites;
    /** 平台总关注数（interaction-service）。 */
    private long totalFollows;
    /** 待处理举报前 5 条。 */
    private List<ReportDTO> recentReports = new ArrayList<>();
}
