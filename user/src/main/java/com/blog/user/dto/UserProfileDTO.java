package com.blog.user.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 用户公开主页聚合 DTO（契约 v2.0 §3.1 GET /api/v1/user/{id}/profile）。
 *
 * <p>平铺结构 = 用户公开资料字段 + 聚合统计字段，清晰直观：
 * 用户资料来自 user_db；文章/阅读统计来自 ArticleInternalClient.authorStats，
 * 关注/粉丝/获赞态来自 InteractionInternalClient.batchAuthorStats，
 * 任一下游异常均降级为 0/false，不影响主页基础资料展示。</p>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class UserProfileDTO {

    // ---------- 用户公开资料（不含 password / banReason / bannedAt） ----------

    private Long id;
    private String username;
    private String nickname;
    private String avatarUrl;
    private String bio;
    private String role;
    private LocalDateTime createdAt;

    // ---------- 聚合统计（下游异常降级 0/false） ----------

    /** 已发布文章数。 */
    private Long articleCount;
    /** 总阅读量。 */
    private Long totalViews;
    /** 总获赞。 */
    private Long totalLikes;
    /** 总收藏（文章被收藏总数）。 */
    private Long totalFavorites;
    /** 总评论（文章被评论总数）。 */
    private Long totalComments;
    /** 粉丝数。 */
    private Long followerCount;
    /** 关注数。 */
    private Long followingCount;
    /** 当前登录用户是否已关注该作者（匿名恒为 false）。 */
    private Boolean followed;
}
