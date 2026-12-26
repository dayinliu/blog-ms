package com.blog.contract.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/** 搜索索引条目（契约 v2.0）：article-service 内部接口返回，search-service 消费。 */
@Data
public class ArticleIndexDTO {

    private Long id;
    private Long authorId;
    private String title;
    private String summary;
    private String content;
    private String coverUrl;
    private String authorName;
    private String authorNickname;
    private String authorAvatar;
    private Long categoryId;
    private String categoryName;
    private List<String> tags;
    private Long viewCount;
    private Long likeCount;
    /** 当前文章权威状态（PUBLISHED/OFFLINE/TAKEDOWN 等），供 search-service 防止迟到事件回写已下架文章。 */
    private String status;
    private LocalDateTime publishedAt;
    private LocalDateTime updatedAt;
}
