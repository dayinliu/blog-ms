package com.blog.interaction.controller;

import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.contract.dto.ArticleCardDTO;
import com.blog.contract.dto.AuthorStatsDTO;
import com.blog.contract.dto.InteractionStatusDTO;
import com.blog.contract.dto.ReportDTO;
import com.blog.interaction.dto.FollowUserDTO;
import com.blog.interaction.dto.ReportCreateRequest;
import com.blog.interaction.service.InteractionService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 社区互动接口（契约 v2.0 §3.3，前缀 /api/v1/interaction）。
 * 权限由网关白名单 + 服务内 UserContext.require() 双重保证：写接口需登录，
 * 公开读接口游客以匿名态访问（liked/favorited=false）。
 */
@RestController
@RequestMapping("/api/v1/interaction")
@RequiredArgsConstructor
public class InteractionController {

    private final InteractionService interactionService;

    /** 点赞（幂等）[AUTH]：返回最新态 + 发 interaction.liked。 */
    @PostMapping("/article/{articleId}/like")
    public Result<InteractionStatusDTO> like(@PathVariable Long articleId) {
        return Result.ok(interactionService.likeArticle(articleId));
    }

    /** 取消点赞（幂等）[AUTH]：返回最新态 + 发 interaction.unliked。 */
    @DeleteMapping("/article/{articleId}/like")
    public Result<InteractionStatusDTO> unlike(@PathVariable Long articleId) {
        return Result.ok(interactionService.unlikeArticle(articleId));
    }

    /** 收藏（幂等）[AUTH]：返回最新态 + 发 interaction.favorited。 */
    @PostMapping("/article/{articleId}/favorite")
    public Result<InteractionStatusDTO> favorite(@PathVariable Long articleId) {
        return Result.ok(interactionService.favoriteArticle(articleId));
    }

    /** 取消收藏（幂等）[AUTH]：返回最新态 + 发 interaction.unfavorited。 */
    @DeleteMapping("/article/{articleId}/favorite")
    public Result<InteractionStatusDTO> unfavorite(@PathVariable Long articleId) {
        return Result.ok(interactionService.unfavoriteArticle(articleId));
    }

    /** 单篇文章当前用户点赞/收藏态与实时计数 [OPT_AUTH]。 */
    @GetMapping("/article/{articleId}/status")
    public Result<InteractionStatusDTO> status(@PathVariable Long articleId) {
        return Result.ok(interactionService.articleStatus(articleId));
    }

    /** 指定用户收藏的文章列表（分页，Feign 回填 ArticleCardDTO）[OPT_AUTH]。 */
    @GetMapping("/user/{userId}/favorites")
    public Result<PageResult<ArticleCardDTO>> favorites(@PathVariable Long userId,
                                                        @RequestParam(defaultValue = "1") int page,
                                                        @RequestParam(defaultValue = "10") int size) {
        return Result.ok(interactionService.userFavorites(userId, page, size));
    }

    /** 关注作者 [AUTH]：禁止自关（40001），幂等 + 发 interaction.followed。 */
    @PostMapping("/follow/{targetUserId}")
    public Result<AuthorStatsDTO> follow(@PathVariable Long targetUserId) {
        return Result.ok(interactionService.follow(targetUserId));
    }

    /** 取消关注（幂等）[AUTH]。 */
    @DeleteMapping("/follow/{targetUserId}")
    public Result<AuthorStatsDTO> unfollow(@PathVariable Long targetUserId) {
        return Result.ok(interactionService.unfollow(targetUserId));
    }

    /** 粉丝分页列表（含用户资料与当前查看者 followed 态）[OPT_AUTH]。 */
    @GetMapping("/author/{userId}/followers")
    public Result<PageResult<FollowUserDTO>> followers(@PathVariable Long userId,
                                                       @RequestParam(defaultValue = "1") int page,
                                                       @RequestParam(defaultValue = "10") int size) {
        return Result.ok(interactionService.followers(userId, page, size));
    }

    /** 关注分页列表（含用户资料与当前查看者 followed 态）[OPT_AUTH]。 */
    @GetMapping("/author/{userId}/following")
    public Result<PageResult<FollowUserDTO>> following(@PathVariable Long userId,
                                                       @RequestParam(defaultValue = "1") int page,
                                                       @RequestParam(defaultValue = "10") int size) {
        return Result.ok(interactionService.following(userId, page, size));
    }

    /** 作者关注数、粉丝数、当前查看者是否已关注 [OPT_AUTH]。 */
    @GetMapping("/author/{userId}/stats")
    public Result<AuthorStatsDTO> authorStats(@PathVariable Long userId) {
        return Result.ok(interactionService.authorStats(userId));
    }

    /** 提交举报 [AUTH]：同一用户对同一目标存在 PENDING 举报返回 40901。 */
    @PostMapping("/report")
    public Result<ReportDTO> report(@RequestBody ReportCreateRequest request) {
        return Result.ok(interactionService.createReport(request));
    }
}
