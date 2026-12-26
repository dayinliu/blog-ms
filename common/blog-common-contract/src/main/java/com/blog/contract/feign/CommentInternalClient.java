package com.blog.contract.feign;

import com.blog.common.core.Result;
import com.blog.contract.dto.CommentMetaDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.Map;

/** 评论服务内部接口（契约 v2.0）。 */
@FeignClient(name = "comment-service", contextId = "commentInternal")
public interface CommentInternalClient {

    /** 已审核评论数：key=articleId。 */
    @GetMapping("/internal/comment/count")
    Result<Map<Long, Long>> countByArticleIds(@RequestParam("articleIds") String articleIds);

    /** 单条评论元信息（供举报校验与管理端展示摘要）。 */
    @GetMapping("/internal/comment/{id}")
    Result<CommentMetaDTO> getById(@PathVariable("id") Long id);
}
