package com.blog.contract.feign;

import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.contract.dto.ArticleDetailDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

/** 管理端 → 文章服务透传（契约 v2.0）。 */
@FeignClient(name = "article-service", contextId = "articleAdmin")
public interface ArticleAdminClient {

    @GetMapping("/api/v1/article/admin/list")
    Result<PageResult<ArticleDetailDTO>> list(@RequestParam("page") int page, @RequestParam("size") int size,
                                              @RequestParam(value = "status", required = false) String status,
                                              @RequestParam(value = "keyword", required = false) String keyword);

    @GetMapping("/api/v1/article/admin/list")
    Result<PageResult<ArticleDetailDTO>> listFiltered(@RequestParam("page") int page, @RequestParam("size") int size,
                                                      @RequestParam(value = "status", required = false) String status,
                                                      @RequestParam(value = "reviewStatus", required = false) String reviewStatus,
                                                      @RequestParam(value = "keyword", required = false) String keyword,
                                                      @RequestParam(value = "authorId", required = false) Long authorId);

    @PostMapping("/api/v1/article")
    Result<ArticleDetailDTO> create(@RequestBody Object body);

    @PutMapping("/api/v1/article/{id}")
    Result<ArticleDetailDTO> update(@PathVariable("id") Long id, @RequestBody Object body);

    @PostMapping("/api/v1/article/{id}/publish")
    Result<ArticleDetailDTO> publish(@PathVariable("id") Long id);

    @PostMapping("/api/v1/article/{id}/withdraw")
    Result<ArticleDetailDTO> withdraw(@PathVariable("id") Long id);

    @DeleteMapping("/api/v1/article/{id}")
    Result<Void> delete(@PathVariable("id") Long id);

    /** 事后审核合规（或复审上架）。 */
    @PutMapping("/api/v1/article/admin/{id}/approve")
    Result<ArticleDetailDTO> approve(@PathVariable("id") Long id);

    /** 管理员违规下架（附原因）。 */
    @PostMapping("/api/v1/article/admin/{id}/takedown")
    Result<ArticleDetailDTO> takedown(@PathVariable("id") Long id, @RequestBody Object body);

    /** 管理员恢复上架。 */
    @PostMapping("/api/v1/article/admin/{id}/restore")
    Result<ArticleDetailDTO> restore(@PathVariable("id") Long id);
}
