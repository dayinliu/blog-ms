package com.blog.article.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.blog.article.dto.CategoryDTO;
import com.blog.article.entity.ArticleCategory;
import com.blog.article.mapper.ArticleCategoryMapper;
import com.blog.article.service.CategoryService;
import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/** 分类服务实现（契约 v1.0）：分类名唯一（uk_name），重名 40901。 */
@Service
@RequiredArgsConstructor
public class CategoryServiceImpl implements CategoryService {

    private final ArticleCategoryMapper categoryMapper;

    @Override
    public List<CategoryDTO> list() {
        return categoryMapper.selectListWithCount();
    }

    @Override
    public CategoryDTO create(String name) {
        String trimmed = name.trim();
        ArticleCategory existing = categoryMapper.selectOne(
                new LambdaQueryWrapper<ArticleCategory>().eq(ArticleCategory::getName, trimmed));
        if (existing != null) {
            throw new BizException(ErrorCode.CONFLICT, "分类已存在：" + trimmed);
        }
        ArticleCategory category = new ArticleCategory();
        category.setName(trimmed);
        categoryMapper.insert(category);
        return new CategoryDTO(category.getId(), trimmed, 0L);
    }
}
