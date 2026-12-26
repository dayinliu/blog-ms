package com.blog.contract.feign;

import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.contract.dto.CommentNodeDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** 管理端 → 评论服务透传（契约 v2.0）。 */
@FeignClient(name = "comment-service", contextId = "commentAdmin")
public interface CommentAdminClient {

    @GetMapping("/api/v1/comment/admin/list")
    Result<PageResult<CommentNodeDTO>> list(@RequestParam("page") int page, @RequestParam("size") int size,
                                            @RequestParam(value = "status", required = false) String status);

    @GetMapping("/api/v1/comment/admin/list")
    Result<PageResult<CommentNodeDTO>> listWithKeyword(@RequestParam("page") int page, @RequestParam("size") int size,
                                                       @RequestParam(value = "status", required = false) String status,
                                                       @RequestParam(value = "keyword", required = false) String keyword);

    @PutMapping("/api/v1/comment/admin/{id}/approve")
    Result<Void> approve(@PathVariable("id") Long id);

    @PutMapping("/api/v1/comment/admin/{id}/reject")
    Result<Void> reject(@PathVariable("id") Long id);

    @DeleteMapping("/api/v1/comment/{id}")
    Result<Void> delete(@PathVariable("id") Long id);
}
