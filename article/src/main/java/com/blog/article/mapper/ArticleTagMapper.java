package com.blog.article.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.article.dto.TagDTO;
import com.blog.article.entity.ArticleTag;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 标签 Mapper（契约 v2.0）：列表带已发布文章计数。 */
public interface ArticleTagMapper extends BaseMapper<ArticleTag> {

    @Select("SELECT t.name AS `name`, COUNT(a.id) AS `count` FROM article_tag t "
            + "LEFT JOIN article_tag_rel r ON r.tag_id = t.id "
            + "LEFT JOIN article a ON a.id = r.article_id AND a.status = 'PUBLISHED' AND a.deleted = 0 "
            + "GROUP BY t.id, t.name ORDER BY t.id")
    List<TagDTO> selectListWithCount();

    /** 热门标签榜：按已发布文章数倒序（并列按名称稳定排序），只返回有关联已发布文章的标签。 */
    @Select("SELECT t.name AS `name`, COUNT(a.id) AS `count` FROM article_tag t "
            + "LEFT JOIN article_tag_rel r ON r.tag_id = t.id "
            + "LEFT JOIN article a ON a.id = r.article_id AND a.status = 'PUBLISHED' AND a.deleted = 0 "
            + "GROUP BY t.id, t.name HAVING COUNT(a.id) > 0 "
            + "ORDER BY COUNT(a.id) DESC, t.name ASC LIMIT #{limit}")
    List<TagDTO> selectHotWithCount(@Param("limit") int limit);
}
