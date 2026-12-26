package com.blog.article.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/** 文章创建/更新请求体（契约 v1.0：{title,summary,content(md),categoryId?,tags:[name],coverUrl?}）。 */
@Data
public class ArticleSaveRequest {

    @NotBlank(message = "不能为空")
    @Size(max = 120, message = "最长 120 字")
    private String title;

    @Size(max = 255, message = "最长 255 字")
    private String summary;

    @NotBlank(message = "不能为空")
    private String content;

    private Long categoryId;

    private List<String> tags;

    @Size(max = 255, message = "最长 255 字")
    private String coverUrl;
}
