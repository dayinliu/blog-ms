package com.blog.article.service;

import com.blog.article.dto.CategoryDTO;

import java.util.List;

/** 分类服务（契约 v1.0）。 */
public interface CategoryService {

    /** → List&lt;CategoryDTO{id,name,count}&gt;，count 为已发布文章数。 */
    List<CategoryDTO> list();

    /** [ADMIN] 创建分类，重名 40901。 */
    CategoryDTO create(String name);
}
