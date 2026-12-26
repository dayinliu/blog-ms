package com.blog.article.service;

import com.blog.article.dto.ArchiveDTO;
import com.blog.article.dto.ArticleAutosaveRequest;
import com.blog.article.dto.ArticleSaveRequest;
import com.blog.article.dto.TagDTO;
import com.blog.common.core.PageResult;
import com.blog.contract.dto.ArticleCardDTO;
import com.blog.contract.dto.ArticleDetailDTO;
import com.blog.contract.dto.ArticleIndexDTO;
import com.blog.contract.dto.ArticlePlatformStatsDTO;
import com.blog.contract.dto.AuthorStatsDTO;
import com.blog.contract.dto.CreatorStatsDTO;
import com.blog.contract.dto.HotAuthorDTO;

import java.util.List;

/** 文章服务（契约 v2.0）。写操作要求本人或管理员（UserContext.requireOwnerOrAdmin）。 */
public interface ArticleService {

    /** 创建文章 [AUTH]：authorId=当前用户，status=DRAFT，不发事件。 */
    ArticleDetailDTO create(ArticleSaveRequest request);

    /** 更新文章 [OWNER|ADMIN]：标签全量替换；已发布状态下发 article.updated。 */
    ArticleDetailDTO update(Long id, ArticleSaveRequest request);

    /** 自动保存 [OWNER|ADMIN]：可空字段增量落库；标题为空回退「无标题草稿」；仅已发布状态发 article.updated。 */
    ArticleDetailDTO autosave(Long id, ArticleAutosaveRequest request);

    /** 逻辑删除 + 发 article.deleted [OWNER|ADMIN]。 */
    void delete(Long id);

    /**
     * 发布 [OWNER|ADMIN]：DRAFT/OFFLINE → PUBLISHED（先发后审，reviewStatus=UNREVIEWED，publishedAt=now）+ 发 article.published；
     * TAKEDOWN 状态普通用户 40301（引导走整改申诉），管理员可直发。
     */
    ArticleDetailDTO publish(Long id);

    /** 自主下架 [OWNER|ADMIN]：PUBLISHED → OFFLINE + 发 article.deleted（移出索引）。 */
    ArticleDetailDTO withdraw(Long id);

    /** 违规下架整改申诉 [OWNER]：TAKEDOWN → PENDING_REVIEW。 */
    ArticleDetailDTO appeal(Long id);

    /** 详情：PUBLISHED 公开，其他态仅本人/管理员可见；登录态补 liked/favorited/followedAuthor（降级 false）。 */
    ArticleDetailDTO getDetail(Long id);

    /** 公开列表：?page&size&categoryId&tag&keyword&authorId&sort(latest|hot)，批量富化作者昵称/头像。 */
    PageResult<ArticleCardDTO> listPublic(int page, int size, Long categoryId, String tag,
                                          String keyword, Long authorId, String sort);

    /** 管理端全状态列表 [ADMIN]：?page&size&status&reviewStatus&keyword&authorId。 */
    PageResult<ArticleDetailDTO> listAdmin(int page, int size, String status, String reviewStatus,
                                           String keyword, Long authorId);

    /** 创作者中心「我的文章」[AUTH]：当前用户全状态分页 ?page&size&status&keyword。 */
    PageResult<ArticleCardDTO> listMy(int page, int size, String status, String keyword);

    /** 创作者中心个人数据统计 [AUTH]：CreatorStatsDTO + 粉丝数（下游异常降级 0）。 */
    CreatorStatsDTO myStats();

    /** 关注动态 [AUTH]：已关注作者的 PUBLISHED 文章流（关注列表为空直接返回空分页）。 */
    PageResult<ArticleCardDTO> listFollowing(int page, int size);

    /** 热门作者榜 [OPT_AUTH]：?limit=5，聚合已发布作者 + 过滤封禁用户 + 粉丝数/关注态。 */
    List<HotAuthorDTO> hotAuthors(int limit);

    /** 热门标签 [PUBLIC]：按已发布文章数倒序 ?limit=12。 */
    List<TagDTO> hotTags(int limit);

    /** [ADMIN] 事后审核通过：reviewStatus=APPROVED；PENDING_REVIEW 同时恢复 PUBLISHED + 发 article.published。 */
    ArticleDetailDTO approve(Long id);

    /** [ADMIN] 违规下架：TAKEDOWN + reviewStatus=REJECTED + 发 article.takedown（含 reason）。 */
    ArticleDetailDTO takedown(Long id, String reason);

    /** [ADMIN] 恢复上架：TAKEDOWN/OFFLINE → PUBLISHED，reviewStatus=APPROVED，清空下架信息 + 发 article.published。 */
    ArticleDetailDTO restore(Long id);

    /** internal：PUBLISHED 分页（search 全量重建索引），id 升序。 */
    PageResult<ArticleIndexDTO> listPublishedInternal(int page, int size);

    /** internal：单篇（不校验状态，逻辑删除视为不存在）。 */
    ArticleIndexDTO getInternalById(Long id);

    /** internal：批量按 ID 查询已发布文章卡片（仅 PUBLISHED，供收藏列表回填）。 */
    List<ArticleCardDTO> batchCards(List<Long> ids);

    /** internal：作者已发布文章数、总阅读、总获赞、总收藏、总评论统计。 */
    AuthorStatsDTO authorStats(Long authorId);

    /** internal：平台文章运营统计（总数、已发布、草稿、自主下架、违规下架、待巡检、总阅读）。 */
    ArticlePlatformStatsDTO platformStats();

    /** 归档：PUBLISHED 按 createdAt 年→月分组，组内 {id,title,date}。 */
    List<ArchiveDTO> archives();

    /** 定时任务：把 Redis 浏览量脏数据回写 article.view_count（GREATEST 取大）。 */
    void flushViewCountToDb();
}
