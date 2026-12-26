package com.blog.article.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.article.dto.CategoryDTO;
import com.blog.article.entity.ArticleCategory;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 分类 Mapper（契约 v1.0）：列表带已发布文章计数。 */
public interface ArticleCategoryMapper extends BaseMapper<ArticleCategory> {

    @Select("SELECT c.id, c.name, COUNT(a.id) AS `count` FROM article_category c "
            + "LEFT JOIN article a ON a.category_id = c.id AND a.status = 'PUBLISHED' AND a.deleted = 0 "
            + "GROUP BY c.id, c.name ORDER BY c.id")
    List<CategoryDTO> selectListWithCount();
}
