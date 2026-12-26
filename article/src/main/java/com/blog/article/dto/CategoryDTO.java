package com.blog.article.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 分类（契约 v1.0：CategoryDTO{id,name,count}，count=已发布文章数）。
 * contract 模块未收录该 DTO 且仅 article-service 产出，故落地在本模块。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class CategoryDTO {

    private Long id;
    private String name;
    private Long count;
}
