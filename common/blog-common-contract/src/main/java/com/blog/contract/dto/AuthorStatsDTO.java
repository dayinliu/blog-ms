package com.blog.contract.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 作者统计（个人主页/作者卡片，契约 v2.0）。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class AuthorStatsDTO {

    private Long userId;
    private Long articleCount;
    private Long totalViews;
    private Long totalLikes;
    private Long totalFavorites;
    private Long totalComments;
    private Long followerCount;
    private Long followingCount;
    private Boolean followed;
}
