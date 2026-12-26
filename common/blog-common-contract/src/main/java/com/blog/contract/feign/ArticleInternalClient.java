package com.blog.contract.feign;

import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.contract.dto.ArticleCardDTO;
import com.blog.contract.dto.ArticleIndexDTO;
import com.blog.contract.dto.ArticlePlatformStatsDTO;
import com.blog.contract.dto.AuthorStatsDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/** 文章服务内部接口（契约 v2.0）。 */
@FeignClient(name = "article-service", contextId = "articleInternal")
public interface ArticleInternalClient {

    @GetMapping("/internal/article/published")
    Result<PageResult<ArticleIndexDTO>> listPublished(@RequestParam("page") int page, @RequestParam("size") int size);

    /** 单篇详情（不校验状态）：comment-service / interaction-service 校验文章存在并取标题和作者。 */
    @GetMapping("/internal/article/{id}")
    Result<ArticleIndexDTO> getById(@PathVariable("id") Long id);

    /** 批量按 ID 查询已发布文章卡片（收藏列表回填）。 */
    @PostMapping("/internal/article/batch-cards")
    Result<List<ArticleCardDTO>> batchCards(@RequestBody List<Long> ids);

    /** 指定作者的已发布文章数、总阅读量、总获赞、总收藏、总评论统计。 */
    @GetMapping("/internal/article/author/{authorId}/stats")
    Result<AuthorStatsDTO> authorStats(@PathVariable("authorId") Long authorId);

    /** 平台文章运营统计。 */
    @GetMapping("/internal/article/stats")
    Result<ArticlePlatformStatsDTO> platformStats();
}
