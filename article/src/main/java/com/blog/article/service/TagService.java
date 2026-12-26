package com.blog.article.service;

import com.blog.article.dto.TagDTO;

import java.util.List;

/** 标签服务（契约 v2.0）。 */
public interface TagService {

    /** → List&lt;TagDTO{name,count}&gt;，count 为关联已发布文章数。 */
    List<TagDTO> list();

    /** 热门标签榜：按已发布文章数倒序 ?limit。 */
    List<TagDTO> hotTags(int limit);
}
