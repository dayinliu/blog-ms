package com.blog.article.dto;

import lombok.Data;

/** article 表聚合行（按作者）：供热门作者榜 / 作者统计 / 创作者中心统计使用。 */
@Data
public class ArticleAuthorAggregateRow {

    private Long authorId;

    private Long articleCount;

    private Long publishedCount;

    private Long draftCount;

    private Long offlineCount;

    private Long takedownCount;

    private Long pendingReviewCount;

    private Long totalViews;

    private Long totalLikes;

    private Long totalFavorites;

    private Long totalComments;
}
