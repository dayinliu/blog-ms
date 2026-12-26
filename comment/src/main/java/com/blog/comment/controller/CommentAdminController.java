package com.blog.comment.controller;

import com.blog.comment.service.CommentService;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.contract.dto.CommentNodeDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 评论管理端接口（契约 v1.0，前缀 /api/v1/comment/admin），供 admin-service 透传。 */
@RestController
@RequestMapping("/api/v1/comment/admin")
@RequiredArgsConstructor
public class CommentAdminController {

    private final CommentService commentService;

    /** 分页 + 状态筛选 + 内容关键词模糊搜索 [ADMIN]。 */
    @GetMapping("/list")
    public Result<PageResult<CommentNodeDTO>> list(@RequestParam(defaultValue = "1") int page,
                                                   @RequestParam(defaultValue = "10") int size,
                                                   @RequestParam(required = false) String status,
                                                   @RequestParam(required = false) String keyword) {
        return Result.ok(commentService.adminList(page, size, status, keyword));
    }

    /** 审核通过 [ADMIN]：APPROVED + 发 comment.approved。 */
    @PutMapping("/{id}/approve")
    public Result<Void> approve(@PathVariable Long id) {
        commentService.approve(id);
        return Result.ok();
    }

    /** 审核拒绝 [ADMIN]：REJECTED。 */
    @PutMapping("/{id}/reject")
    public Result<Void> reject(@PathVariable Long id) {
        commentService.reject(id);
        return Result.ok();
    }
}
