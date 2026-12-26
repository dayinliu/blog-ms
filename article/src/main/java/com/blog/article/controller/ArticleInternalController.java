package com.blog.article.controller;

import com.blog.article.service.ArticleService;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.contract.dto.ArticleCardDTO;
import com.blog.contract.dto.ArticleIndexDTO;
import com.blog.contract.dto.ArticlePlatformStatsDTO;
import com.blog.contract.dto.AuthorStatsDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 内部 Feign 接口（契约 v2.0）：仅限网关之后的内部调用（gateway 不路由 /internal/**）。
 * 路径/签名与 contract 的 ArticleInternalClient 一一对应。
 */
@RestController
@RequestMapping("/internal/article")
@RequiredArgsConstructor
public class ArticleInternalController {

    private final ArticleService articleService;

    /** search-service 全量重建索引：?page&size → PageResult&lt;ArticleIndexDTO&gt;。 */
    @GetMapping("/published")
    public Result<PageResult<ArticleIndexDTO>> published(@RequestParam(defaultValue = "1") int page,
                                                         @RequestParam(defaultValue = "10") int size) {
        return Result.ok(articleService.listPublishedInternal(page, size));
    }

    /** comment-service / interaction-service 校验文章存在/取标题与作者：不校验状态。 */
    @GetMapping("/{id}")
    public Result<ArticleIndexDTO> byId(@PathVariable Long id) {
        return Result.ok(articleService.getInternalById(id));
    }

    /** 批量按 ID 查询已发布文章卡片（interaction-service 收藏列表回填，仅 PUBLISHED）。 */
    @PostMapping("/batch-cards")
    public Result<List<ArticleCardDTO>> batchCards(@RequestBody List<Long> ids) {
        return Result.ok(articleService.batchCards(ids));
    }

    /** 指定作者的已发布文章数、总阅读、总获赞、总收藏、总统计（user-service 主页 / article 侧聚合）。 */
    @GetMapping("/author/{authorId}/stats")
    public Result<AuthorStatsDTO> authorStats(@PathVariable Long authorId) {
        return Result.ok(articleService.authorStats(authorId));
    }

    /** 平台文章运营统计（admin-service 看板）。 */
    @GetMapping("/stats")
    public Result<ArticlePlatformStatsDTO> stats() {
        return Result.ok(articleService.platformStats());
    }
}
