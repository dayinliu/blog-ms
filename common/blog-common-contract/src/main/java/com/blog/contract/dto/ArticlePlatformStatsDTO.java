package com.blog.contract.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 文章运营统计（article-service → admin-service，契约 v2.0）。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ArticlePlatformStatsDTO {

    private Long articleTotal;
    private Long publishedTotal;
    private Long draftTotal;
    private Long offlineTotal;
    private Long takedownTotal;
    private Long pendingReviewTotal;
    private Long unreviewedTotal;
    private Long totalViews;
}
