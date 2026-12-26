package com.blog.contract.dto;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/** 文章卡片（列表/看板，契约 v2.0，向下兼容 v1.0）。 */
@Data
@NoArgsConstructor
public class ArticleCardDTO {

    private Long id;
    private String title;
    private String summary;
    private String coverUrl;
    private Long authorId;
    private String authorName;
    private String authorNickname;
    private String authorAvatar;
    private Long categoryId;
    private String categoryName;
    private List<String> tags;
    private Long viewCount;
    private Long likeCount;
    private Long favoriteCount;
    private Long commentCount;
    private String status;
    private String reviewStatus;
    private LocalDateTime publishedAt;
    private LocalDateTime createdAt;

    /** 兼容 v1.0 11 参构造。 */
    public ArticleCardDTO(Long id, String title, String summary, String coverUrl,
                          Long authorId, String authorName, Long categoryId, String categoryName,
                          List<String> tags, Long viewCount, LocalDateTime createdAt) {
        this.id = id;
        this.title = title;
        this.summary = summary;
        this.coverUrl = coverUrl;
        this.authorId = authorId;
        this.authorName = authorName;
        this.categoryId = categoryId;
        this.categoryName = categoryName;
        this.tags = tags;
        this.viewCount = viewCount;
        this.createdAt = createdAt;
    }
}
