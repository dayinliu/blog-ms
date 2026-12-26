package com.blog.article.service.impl;

import com.blog.article.dto.TagDTO;
import com.blog.article.mapper.ArticleTagMapper;
import com.blog.article.service.TagService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/** 标签服务实现（契约 v1.0）：标签由文章保存时按名 upsert，本服务仅提供列表。 */
@Service
@RequiredArgsConstructor
public class TagServiceImpl implements TagService {

    private final ArticleTagMapper tagMapper;

    @Override
    public List<TagDTO> list() {
        return tagMapper.selectListWithCount();
    }

    @Override
    public List<TagDTO> hotTags(int limit) {
        int capped = Math.max(1, Math.min(limit, 50));
        return tagMapper.selectHotWithCount(capped);
    }
}
