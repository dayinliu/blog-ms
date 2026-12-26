package com.blog.comment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 发表评论请求（契约 v2.0：content ≤1000 字，parentId/replyToUserId 可选）。 */
@Data
public class CommentCreateRequest {

    @NotNull(message = "articleId 不能为空")
    private Long articleId;

    /** 可选；必须存在且属于同一文章。 */
    @Positive(message = "parentId 必须为正整数")
    private Long parentId;

    /** 可选；被回复的用户 ID（楼中楼 @昵称）；未填且有父评论时默认取父评论作者。 */
    @Positive(message = "replyToUserId 必须为正整数")
    private Long replyToUserId;

    @NotBlank(message = "评论内容不能为空")
    @Size(max = 1000, message = "评论内容不能超过 1000 字")
    private String content;
}
