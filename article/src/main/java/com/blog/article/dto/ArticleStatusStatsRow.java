package com.blog.article.dto;

import lombok.Data;

/** article 表全平台状态聚合行（internal 平台运营统计）。 */
@Data
public class ArticleStatusStatsRow {

    private Long articleTotal;

    private Long publishedTotal;

    private Long draftTotal;

    private Long offlineTotal;

    private Long takedownTotal;

    private Long pendingReviewTotal;

    private Long unreviewedTotal;

    private Long totalViews;
}
