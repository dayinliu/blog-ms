package com.blog.article.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 分类创建请求体（契约 v1.0：POST /api/v1/category {name}）。 */
@Data
public class CategoryCreateRequest {

    @NotBlank(message = "不能为空")
    @Size(max = 30, message = "最长 30 字")
    private String name;
}
