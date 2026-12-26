package com.blog.article.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 违规下架请求体（契约 v2.0：POST /api/v1/article/admin/{id}/takedown，{reason} 必填）。 */
@Data
public class ArticleTakedownRequest {

    @NotBlank(message = "下架原因不能为空")
    @Size(max = 255, message = "最长 255 字")
    private String reason;
}
