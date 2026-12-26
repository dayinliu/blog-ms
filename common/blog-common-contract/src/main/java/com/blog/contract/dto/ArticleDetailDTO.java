package com.blog.contract.dto;

import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 文章详情（契约 v2.0）：卡片字段 + 正文、违规下架原因与当前用户互动态。 */
@Data
@EqualsAndHashCode(callSuper = true)
public class ArticleDetailDTO extends ArticleCardDTO {

    private String content;
    private String takedownReason;
    private LocalDateTime takedownAt;
    private LocalDateTime updatedAt;
    private Boolean liked;
    private Boolean favorited;
    private Boolean followedAuthor;
}
