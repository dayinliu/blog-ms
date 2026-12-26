package com.blog.search.controller;

import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.search.dto.SearchHitDTO;
import com.blog.search.service.SearchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 搜索公开接口（Gateway 白名单 /api/v1/search/**，无需登录）。 */
@RestController
@RequestMapping("/api/v1/search")
@RequiredArgsConstructor
@Tag(name = "search-service", description = "搜索服务")
public class SearchController {

    private final SearchService searchService;

    @GetMapping
    @Operation(summary = "全文搜索", description = "multi_match(title^3, summary, content)，categoryId 可选过滤，title+summary 高亮")
    public Result<PageResult<SearchHitDTO>> search(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "1") Integer page,
            @RequestParam(defaultValue = "10") Integer size,
            @RequestParam(required = false) Long categoryId) {
        return Result.ok(searchService.search(q, page, size, categoryId));
    }

    @GetMapping("/suggest")
    @Operation(summary = "搜索联想", description = "title match 前 8 条标题")
    public Result<List<String>> suggest(@RequestParam(required = false) String q) {
        return Result.ok(searchService.suggest(q));
    }
}
