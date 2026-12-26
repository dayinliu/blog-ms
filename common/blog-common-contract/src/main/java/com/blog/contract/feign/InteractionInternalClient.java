package com.blog.contract.feign;

import com.blog.common.core.Result;
import com.blog.contract.dto.AuthorStatsDTO;
import com.blog.contract.dto.InteractionPlatformStatsDTO;
import com.blog.contract.dto.InteractionStatusDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Map;

/** 互动服务内部接口（契约 v2.0）。 */
@FeignClient(name = "interaction-service", contextId = "interactionInternal")
public interface InteractionInternalClient {

    /** 返回某用户关注的所有作者 ID。 */
    @GetMapping("/internal/interaction/following-ids/{userId}")
    Result<List<Long>> listFollowingIds(@PathVariable("userId") Long userId);

    /** 返回某作者的所有粉丝 ID（用于发文章通知粉丝）。 */
    @GetMapping("/internal/interaction/follower-ids/{userId}")
    Result<List<Long>> listFollowerIds(@PathVariable("userId") Long userId);

    /** 批量查询某用户对多篇文章的点赞/收藏态（key = articleId）。 */
    @PostMapping("/internal/interaction/article/status-batch")
    Result<Map<Long, InteractionStatusDTO>> batchArticleStatus(@RequestParam(value = "viewerId", required = false) Long viewerId,
                                                               @RequestBody List<Long> articleIds);

    /** 批量查询多位作者的粉丝数、关注数与当前查看者是否已关注（key = authorId）。 */
    @PostMapping("/internal/interaction/author/stats-batch")
    Result<Map<Long, AuthorStatsDTO>> batchAuthorStats(@RequestParam(value = "viewerId", required = false) Long viewerId,
                                                       @RequestBody List<Long> authorIds);

    /** 平台互动与待处理举报运营汇总。 */
    @GetMapping("/internal/interaction/stats")
    Result<InteractionPlatformStatsDTO> platformStats();
}
