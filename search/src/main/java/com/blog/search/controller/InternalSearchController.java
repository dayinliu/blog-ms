package com.blog.search.controller;

import com.blog.common.core.Result;
import com.blog.search.service.ArticleIndexService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 内部接口（仅 Gateway/其他服务 Feign 调用，不走 /api/v1 前缀）。 */
@RestController
@RequestMapping("/internal/search")
@RequiredArgsConstructor
@Tag(name = "search-internal", description = "搜索服务内部接口")
public class InternalSearchController {

    private final ArticleIndexService articleIndexService;

    @PostMapping("/reindex")
    @Operation(summary = "全量重建索引", description = "Feign 分页(size=50)拉取 article-service 已发布文章，清空后重建；返回重建条数")
    public Result<Integer> reindex() {
        return Result.ok(articleIndexService.reindex());
    }
}
