package com.blog.comment.controller;

import com.blog.comment.service.CommentService;
import com.blog.common.core.BizException;
import com.blog.common.core.Result;
import com.blog.contract.dto.CommentMetaDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** 评论服务内部接口（契约 v2.0，供 admin-service / interaction-service 等经 Feign 调用）。 */
@RestController
@RequestMapping("/internal/comment")
@RequiredArgsConstructor
public class CommentInternalController {

    private final CommentService commentService;

    /** 已审核评论数（仅 APPROVED）：?articleIds=1,2 → {articleId: count}，JSON 键为字符串。 */
    @GetMapping("/count")
    public Result<Map<Long, Long>> count(@RequestParam(value = "articleIds", required = false) String articleIds) {
        return Result.ok(commentService.countByArticleIds(parseArticleIds(articleIds)));
    }

    /** 单条评论元信息（interaction-service 举报校验与 admin 后台展示摘要），不存在 40401。 */
    @GetMapping("/{id}")
    public Result<CommentMetaDTO> byId(@PathVariable Long id) {
        return Result.ok(commentService.getMetaById(id));
    }

    private List<Long> parseArticleIds(String articleIds) {
        if (articleIds == null || articleIds.isBlank()) {
            return List.of();
        }
        try {
            return Arrays.stream(articleIds.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .map(Long::valueOf)
                    .toList();
        } catch (NumberFormatException e) {
            throw BizException.badRequest("articleIds 参数非法，应为逗号分隔的数字");
        }
    }
}
