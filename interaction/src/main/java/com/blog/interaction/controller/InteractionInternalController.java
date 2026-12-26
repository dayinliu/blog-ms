package com.blog.interaction.controller;

import com.blog.common.core.Result;
import com.blog.contract.dto.AuthorStatsDTO;
import com.blog.contract.dto.InteractionPlatformStatsDTO;
import com.blog.contract.dto.InteractionStatusDTO;
import com.blog.interaction.service.InteractionService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 互动服务内部接口（契约 v2.0 §3.3，前缀 /internal/interaction，仅供服务间 Feign 调用）。 */
@RestController
@RequestMapping("/internal/interaction")
@RequiredArgsConstructor
public class InteractionInternalController {

    private final InteractionService interactionService;

    /** 某用户关注的所有作者 ID（关注动态流）。 */
    @GetMapping("/following-ids/{userId}")
    public Result<List<Long>> followingIds(@PathVariable Long userId) {
        return Result.ok(interactionService.followingIds(userId));
    }

    /** 某作者的所有粉丝 ID（供发文章通知粉丝）。 */
    @GetMapping("/follower-ids/{userId}")
    public Result<List<Long>> followerIds(@PathVariable Long userId) {
        return Result.ok(interactionService.followerIds(userId));
    }

    /** 批量查询某用户对多篇文章的点赞/收藏态（key = articleId）。 */
    @PostMapping("/article/status-batch")
    public Result<Map<Long, InteractionStatusDTO>> batchArticleStatus(
            @RequestParam(value = "viewerId", required = false) Long viewerId,
            @RequestBody List<Long> articleIds) {
        return Result.ok(interactionService.batchArticleStatus(viewerId, articleIds));
    }

    /** 批量查询多位作者的粉丝数/关注数与当前查看者 followed 态（key = authorId）。 */
    @PostMapping("/author/stats-batch")
    public Result<Map<Long, AuthorStatsDTO>> batchAuthorStats(
            @RequestParam(value = "viewerId", required = false) Long viewerId,
            @RequestBody List<Long> authorIds) {
        return Result.ok(interactionService.batchAuthorStats(viewerId, authorIds));
    }

    /** 平台互动与待处理举报运营汇总。 */
    @GetMapping("/stats")
    public Result<InteractionPlatformStatsDTO> platformStats() {
        return Result.ok(interactionService.platformStats());
    }
}
