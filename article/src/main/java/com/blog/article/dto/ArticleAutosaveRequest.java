package com.blog.article.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 草稿自动保存请求体（契约 v2.0：PUT /api/v1/article/{id}/autosave）。
 * 标题/摘要/正文均可空，仅更新非空字段；标题为空时服务端回退「无标题草稿」。
 */
@Data
public class ArticleAutosaveRequest {

    @Size(max = 120, message = "最长 120 字")
    private String title;

    @Size(max = 255, message = "最长 255 字")
    private String summary;

    private String content;

    @Size(max = 255, message = "最长 255 字")
    private String coverUrl;

    private Long categoryId;
}
