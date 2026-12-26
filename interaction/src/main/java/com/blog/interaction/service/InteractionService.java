package com.blog.interaction.service;

import com.blog.common.core.PageResult;
import com.blog.contract.dto.ArticleCardDTO;
import com.blog.contract.dto.AuthorStatsDTO;
import com.blog.contract.dto.InteractionPlatformStatsDTO;
import com.blog.contract.dto.InteractionStatusDTO;
import com.blog.contract.dto.ReportDTO;
import com.blog.interaction.dto.FollowUserDTO;
import com.blog.interaction.dto.ReportCreateRequest;
import com.blog.interaction.dto.ReportHandleRequest;

import java.util.List;
import java.util.Map;

/** 社区互动与举报服务（契约 v2.0 §3.3）。 */
public interface InteractionService {

    // ---------- 点赞/收藏（文章维度，AUTH） ----------

    InteractionStatusDTO likeArticle(Long articleId);

    InteractionStatusDTO unlikeArticle(Long articleId);

    InteractionStatusDTO favoriteArticle(Long articleId);

    InteractionStatusDTO unfavoriteArticle(Long articleId);

    /** 单篇文章当前用户点赞/收藏态与实时计数（OPT_AUTH，游客 liked/favorited=false）。 */
    InteractionStatusDTO articleStatus(Long articleId);

    /** 指定用户收藏的文章列表（OPT_AUTH，Feign 回填 ArticleCardDTO，仅 PUBLISHED）。 */
    PageResult<ArticleCardDTO> userFavorites(Long userId, int page, int size);

    // ---------- 关注（AUTH/OPT_AUTH） ----------

    /** 关注作者：禁止自关（40001），幂等防重；返回目标作者最新关注统计。 */
    AuthorStatsDTO follow(Long targetUserId);

    /** 取消关注（幂等）；返回目标作者最新关注统计。 */
    AuthorStatsDTO unfollow(Long targetUserId);

    /** 粉丝分页列表（OPT_AUTH，含用户资料与当前查看者 followed 态）。 */
    PageResult<FollowUserDTO> followers(Long userId, int page, int size);

    /** 关注分页列表（OPT_AUTH，含用户资料与当前查看者 followed 态）。 */
    PageResult<FollowUserDTO> following(Long userId, int page, int size);

    /** 作者关注数、粉丝数、当前查看者是否已关注（OPT_AUTH）。 */
    AuthorStatsDTO authorStats(Long userId);

    // ---------- 举报（AUTH/ADMIN） ----------

    /** 提交举报：目标存在校验 + 同一用户对同一目标 PENDING 防重（40901）。 */
    ReportDTO createReport(ReportCreateRequest request);

    /** 管理端举报分页 [ADMIN]。 */
    PageResult<ReportDTO> adminReports(int page, int size, String status, String targetType);

    /** 管理端举报单查 [ADMIN]。 */
    ReportDTO adminReport(Long id);

    /** 管理端原子抢占举报（PENDING 或超时 PROCESSING → PROCESSING，并发冲突返回 40901）[ADMIN]。 */
    ReportDTO claimReport(Long id, String claimToken);

    /** 管理端回退抢占（PROCESSING → PENDING，携带令牌时严格校验令牌匹配）[ADMIN]。 */
    void releaseReport(Long id, String claimToken);

    /** 管理端处置举报 [ADMIN]：原子落终态（PENDING/PROCESSING → RESOLVED/DISMISSED）并发 report.handled。 */
    ReportDTO handleReport(Long id, ReportHandleRequest request);

    // ---------- 内部 Feign ----------

    /** 某用户关注的所有作者 ID（关注动态流）。 */
    List<Long> followingIds(Long userId);

    /** 某作者的所有粉丝 ID（发文章通知粉丝）。 */
    List<Long> followerIds(Long userId);

    /** 批量查询某用户对多篇文章的点赞/收藏态（key = articleId）。 */
    Map<Long, InteractionStatusDTO> batchArticleStatus(Long viewerId, List<Long> articleIds);

    /** 批量查询多位作者的粉丝数/关注数与当前查看者 followed 态（key = authorId）。 */
    Map<Long, AuthorStatsDTO> batchAuthorStats(Long viewerId, List<Long> authorIds);

    /** 平台互动运营汇总（总点赞/总收藏/总关注/待处理举报数）。 */
    InteractionPlatformStatsDTO platformStats();
}
