package com.blog.contract.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 创作者个人数据统计（创作者中心，契约 v2.0）。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class CreatorStatsDTO {

    private Long totalArticles;
    private Long publishedCount;
    private Long draftCount;
    private Long offlineCount;
    private Long takedownCount;
    private Long pendingReviewCount;
    private Long totalViews;
    private Long totalLikes;
    private Long totalFavorites;
    private Long totalComments;
    private Long followerCount;
}
