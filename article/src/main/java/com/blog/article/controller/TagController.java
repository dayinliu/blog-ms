package com.blog.article.controller;

import com.blog.article.dto.TagDTO;
import com.blog.article.service.TagService;
import com.blog.common.core.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 标签接口（契约 v2.0）。 */
@RestController
@RequestMapping("/api/v1/tag")
@RequiredArgsConstructor
public class TagController {

    private final TagService tagService;

    /** 公开：→ List&lt;TagDTO{name,count}&gt;。 */
    @GetMapping("/list")
    public Result<List<TagDTO>> list() {
        return Result.ok(tagService.list());
    }

    /** 公开：热门标签榜 ?limit=12 → List&lt;TagDTO{name,count}&gt;（按已发布文章数倒序）。 */
    @GetMapping("/hot")
    public Result<List<TagDTO>> hot(@RequestParam(defaultValue = "12") int limit) {
        return Result.ok(tagService.hotTags(limit));
    }
}
