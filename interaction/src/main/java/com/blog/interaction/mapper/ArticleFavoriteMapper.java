package com.blog.interaction.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.interaction.entity.ArticleFavorite;

/** 文章收藏 Mapper：通用 CRUD 走 BaseMapper（唯一键 uk_user_article 保证幂等）。 */
public interface ArticleFavoriteMapper extends BaseMapper<ArticleFavorite> {
}
