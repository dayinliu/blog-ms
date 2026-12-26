package com.blog.comment.controller;

import com.blog.comment.dto.CommentCreateRequest;
import com.blog.comment.dto.CommentDTO;
import com.blog.comment.service.CommentService;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.contract.dto.CommentNodeDTO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 评论公开接口（契约 v1.0，前缀 /api/v1/comment）。鉴权由服务层读网关身份头执行。 */
@RestController
@RequestMapping("/api/v1/comment")
@RequiredArgsConstructor
public class CommentController {

    private final CommentService commentService;

    /** 发表评论 [AUTH]：默认 status=APPROVED 直显，发 comment.created。 */
    @PostMapping
    public Result<CommentDTO> create(@Valid @RequestBody CommentCreateRequest request) {
        return Result.ok(commentService.create(request));
    }

    /** 公开评论树：仅 APPROVED，顶级按 page/size 分页，children 每层时间正序。 */
    @GetMapping("/tree/{articleId}")
    public Result<PageResult<CommentNodeDTO>> tree(@PathVariable Long articleId,
                                                   @RequestParam(defaultValue = "1") int page,
                                                   @RequestParam(defaultValue = "10") int size) {
        return Result.ok(commentService.tree(articleId, page, size));
    }

    /** 删除评论 [AUTH]：本人或 ADMIN，逻辑删除。 */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        commentService.delete(id);
        return Result.ok();
    }
}
