package com.blog.article.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.blog.article.dto.ArchiveDTO;
import com.blog.article.dto.ArticleAutosaveRequest;
import com.blog.article.dto.ArticleAuthorAggregateRow;
import com.blog.article.dto.ArticleSaveRequest;
import com.blog.article.dto.ArticleStatusStatsRow;
import com.blog.article.dto.TagDTO;
import com.blog.article.entity.Article;
import com.blog.article.entity.ArticleCategory;
import com.blog.article.entity.ArticleTag;
import com.blog.article.entity.ArticleTagRel;
import com.blog.article.mapper.ArticleCategoryMapper;
import com.blog.article.mapper.ArticleMapper;
import com.blog.article.mapper.ArticleTagMapper;
import com.blog.article.mapper.ArticleTagRelMapper;
import com.blog.article.mq.ArticleEventPublisher;
import com.blog.article.mq.ArticleOutboxRelay;
import com.blog.article.service.ArticleService;
import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.ArticleCardDTO;
import com.blog.contract.dto.ArticleDetailDTO;
import com.blog.contract.dto.ArticleIndexDTO;
import com.blog.contract.dto.ArticlePlatformStatsDTO;
import com.blog.contract.dto.AuthorStatsDTO;
import com.blog.contract.dto.CreatorStatsDTO;
import com.blog.contract.dto.HotAuthorDTO;
import com.blog.contract.dto.InteractionStatusDTO;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.event.ArticleEvent;
import com.blog.contract.feign.InteractionInternalClient;
import com.blog.contract.feign.UserClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 文章服务实现（契约 v2.0）。
 *
 * <p>状态机：DRAFT/OFFLINE→PUBLISHED（publish，先发后审）→OFFLINE（withdraw）；
 * TAKEDOWN→PENDING_REVIEW（appeal，仅本人）→PUBLISHED（admin approve/restore）；非法流转 40901；deleted 逻辑删除。
 * 事件：publish/restore→article.published、withdraw/delete→article.deleted、update（仅已发布）→article.updated、
 * admin takedown→article.takedown（含 reason）。
 * 浏览量：GET 详情（PUBLISHED）时 Redis INCR {@code view:article:{id}}，@Scheduled(60s) 回写 view_count（GREATEST 取大）。
 * 点赞/收藏/评论计数：消费 interaction.* / comment.* 事件按事件携带的最新总数幂等覆盖（见 ArticleStatsConsumer）。
 * 作者昵称/头像：UserClient.batchGetByIds 批量富化，Feign 异常降级 authorName，不阻塞列表。
 * </p>
 */
@Slf4j
@Service
public class ArticleServiceImpl implements ArticleService {

    public static final String RK_PUBLISHED = "article.published";
    public static final String RK_UPDATED = "article.updated";
    public static final String RK_DELETED = "article.deleted";
    public static final String RK_TAKEDOWN = "article.takedown";

    public static final String SORT_LATEST = "latest";
    public static final String SORT_HOT = "hot";

    /** 自动保存时标题为空的回退标题（契约 v2.0：草稿阶段轻量落库） */
    static final String FALLBACK_TITLE = "无标题草稿";

    /** Redis 浏览量计数 key 前缀：view:article:{id} */
    static final String VIEW_KEY_PREFIX = "view:article:";
    /** Redis 浏览量脏数据集合（成员为文章 id 字符串） */
    static final String VIEW_DIRTY_KEY = "view:dirty";
    private static final int MAX_TAG_NAME_LENGTH = 30;

    private final ArticleMapper articleMapper;
    private final ArticleCategoryMapper categoryMapper;
    private final ArticleTagMapper tagMapper;
    private final ArticleTagRelMapper tagRelMapper;
    private final ArticleEventPublisher eventPublisher;
    private final StringRedisTemplate redisTemplate;
    private final UserClient userClient;
    private final InteractionInternalClient interactionClient;
    private final ObjectProvider<ArticleOutboxRelay> outboxRelayProvider;

    @Autowired
    public ArticleServiceImpl(ArticleMapper articleMapper,
                              ArticleCategoryMapper categoryMapper,
                              ArticleTagMapper tagMapper,
                              ArticleTagRelMapper tagRelMapper,
                              ArticleEventPublisher eventPublisher,
                              StringRedisTemplate redisTemplate,
                              UserClient userClient,
                              InteractionInternalClient interactionClient,
                              ObjectProvider<ArticleOutboxRelay> outboxRelayProvider) {
        this.articleMapper = articleMapper;
        this.categoryMapper = categoryMapper;
        this.tagMapper = tagMapper;
        this.tagRelMapper = tagRelMapper;
        this.eventPublisher = eventPublisher;
        this.redisTemplate = redisTemplate;
        this.userClient = userClient;
        this.interactionClient = interactionClient;
        this.outboxRelayProvider = outboxRelayProvider;
    }

    /** 兼容既有 8 参纯单元测试构造。 */
    public ArticleServiceImpl(ArticleMapper articleMapper,
                              ArticleCategoryMapper categoryMapper,
                              ArticleTagMapper tagMapper,
                              ArticleTagRelMapper tagRelMapper,
                              ArticleEventPublisher eventPublisher,
                              StringRedisTemplate redisTemplate,
                              UserClient userClient,
                              InteractionInternalClient interactionClient) {
        this(articleMapper, categoryMapper, tagMapper, tagRelMapper, eventPublisher,
                redisTemplate, userClient, interactionClient, null);
    }

    // ==================== 写操作 ====================

    @Override
    @Transactional
    public ArticleDetailDTO create(ArticleSaveRequest request) {
        UserContext.UserPrincipal user = UserContext.require();
        validateCategory(request.getCategoryId());
        List<String> tags = normalizeTags(request.getTags());

        Article article = new Article();
        article.setTitle(request.getTitle().trim());
        article.setSummary(request.getSummary());
        article.setContent(request.getContent());
        article.setCoverUrl(request.getCoverUrl());
        // author_id / author_name 从身份头取（冗余存储，读取不再回查用户服务）
        article.setAuthorId(user.id());
        article.setAuthorName(user.username());
        article.setCategoryId(request.getCategoryId());
        article.setStatus(Article.STATUS_DRAFT);
        article.setReviewStatus(Article.REVIEW_UNREVIEWED);
        article.setTop(0);
        article.setViewCount(0L);
        article.setLikeCount(0L);
        article.setFavoriteCount(0L);
        article.setCommentCount(0L);
        article.setDeleted(0);
        article.setVersion(0);
        articleMapper.insert(article);
        saveTagRels(article.getId(), tags);

        Article saved = articleMapper.selectById(article.getId());
        return toDetail(saved != null ? saved : article);
    }

    @Override
    @Transactional
    public ArticleDetailDTO update(Long id, ArticleSaveRequest request) {
        Article article = requireArticle(id);
        UserContext.requireOwnerOrAdmin(article.getAuthorId(), "只能操作自己的文章");
        validateCategory(request.getCategoryId());
        List<String> tags = normalizeTags(request.getTags());

        boolean wasPublished = Article.STATUS_PUBLISHED.equals(article.getStatus());
        // P1-7：带乐观锁 version 条件的条件更新，显式 set 允许置空 summary/coverUrl/categoryId
        // （updateById 的 NOT_NULL 策略会丢弃 null 赋值）；不触碰 view/like/favorite/comment 计数列
        LambdaUpdateWrapper<Article> wrapper = new LambdaUpdateWrapper<Article>()
                .eq(Article::getId, id)
                .eq(Article::getVersion, article.getVersion())
                .set(Article::getTitle, request.getTitle().trim())
                .set(Article::getSummary, request.getSummary())
                .set(Article::getContent, request.getContent())
                .set(Article::getCoverUrl, request.getCoverUrl())
                .set(Article::getCategoryId, request.getCategoryId())
                .set(wasPublished, Article::getReviewStatus, Article.REVIEW_UNREVIEWED) // P1-6
                .set(Article::getUpdatedAt, LocalDateTime.now())
                .set(Article::getVersion, article.getVersion() + 1);
        // version 乐观锁：并发修改返回 0 行 → 40901
        if (articleMapper.update(null, wrapper) == 0) {
            throw new BizException(ErrorCode.CONFLICT, "文章已被他人修改，请刷新后重试");
        }
        saveTagRels(id, tags);

        Article fresh = articleMapper.selectById(id);
        Article current = fresh != null ? fresh : article;
        // 仅已发布状态下发 article.updated（事务提交后发送）
        if (wasPublished) {
            publishAfterCommit(RK_UPDATED, buildEvent(current, ArticleEvent.Action.UPDATED));
        }
        return toDetail(current);
    }

    @Override
    @Transactional
    public ArticleDetailDTO autosave(Long id, ArticleAutosaveRequest request) {
        Article article = requireArticle(id);
        UserContext.requireOwnerOrAdmin(article.getAuthorId(), "只能操作自己的文章");

        // 标题：传入非空用传入值；传入为空回退现有标题；现有标题也为空回退「无标题草稿」
        String title = blankToNull(request.getTitle());
        if (title != null) {
            article.setTitle(title);
        } else if (blankToNull(article.getTitle()) == null) {
            article.setTitle(FALLBACK_TITLE);
        }
        // 其余字段增量更新：仅非空才覆盖，避免自动保存清空已有内容
        if (blankToNull(request.getSummary()) != null) {
            article.setSummary(request.getSummary());
        }
        if (blankToNull(request.getContent()) != null) {
            article.setContent(request.getContent());
        }
        if (request.getCoverUrl() != null) {
            article.setCoverUrl(request.getCoverUrl());
        }
        if (request.getCategoryId() != null) {
            validateCategory(request.getCategoryId());
            article.setCategoryId(request.getCategoryId());
        }
        // P1-6：已发布文章被编辑后回到待审队列（先发后审），防止违规内容借自动保存绕过复审
        if (Article.STATUS_PUBLISHED.equals(article.getStatus())) {
            article.setReviewStatus(Article.REVIEW_UNREVIEWED);
        }
        article.setUpdatedAt(LocalDateTime.now());
        clearCounterFields(article);

        if (articleMapper.updateById(article) == 0) {
            throw new BizException(ErrorCode.CONFLICT, "文章已被他人修改，请刷新后重试");
        }

        Article fresh = articleMapper.selectById(id);
        Article current = fresh != null ? fresh : article;
        // 已发布文章编辑保存允许，事务提交后通知 search 重索引
        if (Article.STATUS_PUBLISHED.equals(current.getStatus())) {
            publishAfterCommit(RK_UPDATED, buildEvent(current, ArticleEvent.Action.UPDATED));
        }
        return toDetail(current);
    }

    @Override
    @Transactional
    public void delete(Long id) {
        Article article = requireArticle(id);
        UserContext.requireOwnerOrAdmin(article.getAuthorId(), "只能操作自己的文章");
        articleMapper.deleteById(id); // @TableLogic → UPDATE deleted=1
        tagRelMapper.delete(new LambdaQueryWrapper<ArticleTagRel>().eq(ArticleTagRel::getArticleId, id));
        publishAfterCommit(RK_DELETED, buildEvent(article, ArticleEvent.Action.DELETED));
    }

    @Override
    @Transactional
    public ArticleDetailDTO publish(Long id) {
        Article article = requireArticle(id);
        UserContext.UserPrincipal user = UserContext.requireOwnerOrAdmin(article.getAuthorId(), "只能操作自己的文章");
        // 违规下架整改中：普通用户必须走 appeal，管理员可直发
        if (Article.STATUS_TAKEDOWN.equals(article.getStatus()) && !user.isAdmin()) {
            throw BizException.forbidden("文章已被违规下架，请先提交整改申诉");
        }
        if (!Article.STATUS_DRAFT.equals(article.getStatus()) && !Article.STATUS_OFFLINE.equals(article.getStatus())) {
            throw new BizException(ErrorCode.CONFLICT, "仅草稿或已下架状态可发布");
        }
        article.setStatus(Article.STATUS_PUBLISHED);
        article.setReviewStatus(Article.REVIEW_UNREVIEWED); // 先发后审
        article.setPublishedAt(LocalDateTime.now());
        article.setUpdatedAt(LocalDateTime.now());
        clearCounterFields(article);
        if (articleMapper.updateById(article) == 0) {
            throw new BizException(ErrorCode.CONFLICT, "文章已被他人修改，请刷新后重试");
        }
        Article fresh = articleMapper.selectById(id);
        Article current = fresh != null ? fresh : article;
        publishAfterCommit(RK_PUBLISHED, buildEvent(current, ArticleEvent.Action.PUBLISHED));
        return toDetail(current);
    }

    @Override
    @Transactional
    public ArticleDetailDTO withdraw(Long id) {
        Article article = requireArticle(id);
        UserContext.requireOwnerOrAdmin(article.getAuthorId(), "只能操作自己的文章");
        if (!Article.STATUS_PUBLISHED.equals(article.getStatus())) {
            throw new BizException(ErrorCode.CONFLICT, "仅已发布状态可下架");
        }
        article.setStatus(Article.STATUS_OFFLINE);
        article.setUpdatedAt(LocalDateTime.now());
        clearCounterFields(article);
        if (articleMapper.updateById(article) == 0) {
            throw new BizException(ErrorCode.CONFLICT, "文章已被他人修改，请刷新后重试");
        }
        Article fresh = articleMapper.selectById(id);
        Article current = fresh != null ? fresh : article;
        // 契约：下架发 article.deleted（search-service 据此把下架文章移出索引）
        publishAfterCommit(RK_DELETED, buildEvent(current, ArticleEvent.Action.DELETED));
        return toDetail(current);
    }

    @Override
    @Transactional
    public ArticleDetailDTO appeal(Long id) {
        Article article = requireArticle(id);
        // 申诉仅本人（管理员不可代申诉）
        UserContext.requireOwner(article.getAuthorId(), "只能申诉自己的文章");
        if (!Article.STATUS_TAKEDOWN.equals(article.getStatus())) {
            throw new BizException(ErrorCode.CONFLICT, "仅违规下架状态可申诉");
        }
        article.setStatus(Article.STATUS_PENDING_REVIEW);
        article.setUpdatedAt(LocalDateTime.now());
        clearCounterFields(article);
        if (articleMapper.updateById(article) == 0) {
            throw new BizException(ErrorCode.CONFLICT, "文章已被他人修改，请刷新后重试");
        }
        Article fresh = articleMapper.selectById(id);
        return toDetail(fresh != null ? fresh : article);
    }

    // ==================== 管理端操作 ====================

    @Override
    @Transactional
    public ArticleDetailDTO approve(Long id) {
        UserContext.requireAdmin();
        Article article = requireArticle(id);
        boolean wasPendingReview = Article.STATUS_PENDING_REVIEW.equals(article.getStatus());
        if (wasPendingReview) {
            // P1-7：申诉恢复发布走条件更新显式置空违规下架字段（updateById 的 NOT_NULL 策略丢 null）；
            // 同步改写内存实体，保证 fresh 查询失败时返回的 DTO 仍与库内一致
            LocalDateTime publishedAt = article.getPublishedAt() == null
                    ? LocalDateTime.now() : article.getPublishedAt();
            article.setStatus(Article.STATUS_PUBLISHED);
            article.setReviewStatus(Article.REVIEW_APPROVED);
            article.setPublishedAt(publishedAt);
            article.setTakedownReason(null);
            article.setTakedownAt(null);
            article.setTakedownBy(null);
            article.setUpdatedAt(LocalDateTime.now());
            LambdaUpdateWrapper<Article> wrapper = new LambdaUpdateWrapper<Article>()
                    .eq(Article::getId, id)
                    .eq(Article::getVersion, article.getVersion())
                    .set(Article::getStatus, Article.STATUS_PUBLISHED)
                    .set(Article::getReviewStatus, Article.REVIEW_APPROVED)
                    .set(Article::getPublishedAt, publishedAt)
                    .set(Article::getTakedownReason, null)
                    .set(Article::getTakedownAt, null)
                    .set(Article::getTakedownBy, null)
                    .set(Article::getUpdatedAt, LocalDateTime.now())
                    .set(Article::getVersion, article.getVersion() + 1);
            if (articleMapper.update(null, wrapper) == 0) {
                throw new BizException(ErrorCode.CONFLICT, "文章已被他人修改，请刷新后重试");
            }
        } else {
            article.setReviewStatus(Article.REVIEW_APPROVED);
            article.setUpdatedAt(LocalDateTime.now());
            clearCounterFields(article);
            if (articleMapper.updateById(article) == 0) {
                throw new BizException(ErrorCode.CONFLICT, "文章已被他人修改，请刷新后重试");
            }
        }
        Article fresh = articleMapper.selectById(id);
        Article current = fresh != null ? fresh : article;
        if (wasPendingReview) {
            publishAfterCommit(RK_PUBLISHED, buildEvent(current, ArticleEvent.Action.PUBLISHED));
        }
        return toDetail(current);
    }

    @Override
    @Transactional
    public ArticleDetailDTO takedown(Long id, String reason) {
        UserContext.UserPrincipal admin = UserContext.requireAdmin();
        String trimmedReason = blankToNull(reason);
        if (trimmedReason == null) {
            throw BizException.badRequest("下架原因不能为空");
        }
        Article article = requireArticle(id);
        if (Article.STATUS_DRAFT.equals(article.getStatus())) {
            throw BizException.conflict("草稿状态文章尚未公开，不支持违规下架");
        }
        // B1 幂等保障：已处于违规下架态时重试直接幂等返回，避免举报超时重跑报假错
        if (Article.STATUS_TAKEDOWN.equals(article.getStatus())) {
            return toDetail(article);
        }
        article.setStatus(Article.STATUS_TAKEDOWN);
        article.setReviewStatus(Article.REVIEW_REJECTED);
        article.setTakedownReason(trimmedReason);
        article.setTakedownAt(LocalDateTime.now());
        article.setTakedownBy(admin.id());
        article.setUpdatedAt(LocalDateTime.now());
        clearCounterFields(article);
        if (articleMapper.updateById(article) == 0) {
            throw new BizException(ErrorCode.CONFLICT, "文章已被他人修改，请刷新后重试");
        }
        Article fresh = articleMapper.selectById(id);
        Article current = fresh != null ? fresh : article;
        ArticleEvent event = buildEvent(current, ArticleEvent.Action.TAKEDOWN);
        event.setReason(trimmedReason);
        publishAfterCommit(RK_TAKEDOWN, event);
        return toDetail(current);
    }

    @Override
    @Transactional
    public ArticleDetailDTO restore(Long id) {
        UserContext.requireAdmin();
        Article article = requireArticle(id);
        if (!Article.STATUS_TAKEDOWN.equals(article.getStatus()) && !Article.STATUS_OFFLINE.equals(article.getStatus())) {
            throw new BizException(ErrorCode.CONFLICT, "仅违规下架或自主下架状态可恢复上架");
        }
        // P1-7：带乐观锁的条件更新显式置空 takedown_*（updateById 的 NOT_NULL 策略丢弃 null 赋值）；
        // 同步改写内存实体，保证 fresh 查询失败时返回的 DTO 仍与库内一致
        LocalDateTime publishedAt = article.getPublishedAt() == null
                ? LocalDateTime.now() : article.getPublishedAt();
        article.setStatus(Article.STATUS_PUBLISHED);
        article.setReviewStatus(Article.REVIEW_APPROVED);
        article.setPublishedAt(publishedAt);
        article.setTakedownReason(null);
        article.setTakedownAt(null);
        article.setTakedownBy(null);
        article.setUpdatedAt(LocalDateTime.now());
        LambdaUpdateWrapper<Article> wrapper = new LambdaUpdateWrapper<Article>()
                .eq(Article::getId, id)
                .eq(Article::getVersion, article.getVersion())
                .set(Article::getStatus, Article.STATUS_PUBLISHED)
                .set(Article::getReviewStatus, Article.REVIEW_APPROVED)
                .set(Article::getPublishedAt, publishedAt)
                .set(Article::getTakedownReason, null)
                .set(Article::getTakedownAt, null)
                .set(Article::getTakedownBy, null)
                .set(Article::getUpdatedAt, LocalDateTime.now())
                .set(Article::getVersion, article.getVersion() + 1);
        if (articleMapper.update(null, wrapper) == 0) {
            throw new BizException(ErrorCode.CONFLICT, "文章已被他人修改，请刷新后重试");
        }
        Article fresh = articleMapper.selectById(id);
        Article current = fresh != null ? fresh : article;
        publishAfterCommit(RK_PUBLISHED, buildEvent(current, ArticleEvent.Action.PUBLISHED));
        return toDetail(current);
    }

    // ==================== 读操作 ====================

    @Override
    public ArticleDetailDTO getDetail(Long id) {
        Article article = requireArticle(id);
        boolean published = Article.STATUS_PUBLISHED.equals(article.getStatus());
        UserContext.UserPrincipal user = UserContext.get();
        boolean privileged = user != null
                && (user.isAdmin() || Objects.equals(user.id(), article.getAuthorId()));
        if (!published && !privileged) {
            // 未发布内容对普通访客隐藏（不泄露存在性）
            throw BizException.notFound("文章不存在");
        }
        if (published) {
            recordView(article);
        }
        ArticleDetailDTO detail = toDetail(article);
        fillAuthor(article, detail, article.getAuthorId() == null
                ? Map.of()
                : loadUsersByIds(List.of(article.getAuthorId())));
        // 登录态富化：liked/favorited/followedAuthor（Feign 异常降级 false，不阻塞详情）
        if (user != null) {
            try {
                Result<Map<Long, InteractionStatusDTO>> statusResp =
                        interactionClient.batchArticleStatus(user.id(), List.of(id));
                InteractionStatusDTO status = statusResp != null && statusResp.getData() != null
                        ? statusResp.getData().get(id) : null;
                detail.setLiked(status == null || status.getLiked() == null ? Boolean.FALSE : status.getLiked());
                detail.setFavorited(status == null || status.getFavorited() == null ? Boolean.FALSE : status.getFavorited());
            } catch (Exception e) {
                log.warn("查询文章互动态降级 articleId={} err={}", id, e.getMessage());
                detail.setLiked(Boolean.FALSE);
                detail.setFavorited(Boolean.FALSE);
            }
            if (article.getAuthorId() != null) {
                try {
                    Result<Map<Long, AuthorStatsDTO>> statsResp =
                            interactionClient.batchAuthorStats(user.id(), List.of(article.getAuthorId()));
                    AuthorStatsDTO stats = statsResp != null && statsResp.getData() != null
                            ? statsResp.getData().get(article.getAuthorId()) : null;
                    detail.setFollowedAuthor(stats != null && Boolean.TRUE.equals(stats.getFollowed()));
                } catch (Exception e) {
                    log.warn("查询作者关注态降级 articleId={} err={}", id, e.getMessage());
                    detail.setFollowedAuthor(Boolean.FALSE);
                }
            } else {
                detail.setFollowedAuthor(Boolean.FALSE);
            }
        } else {
            detail.setLiked(Boolean.FALSE);
            detail.setFavorited(Boolean.FALSE);
            detail.setFollowedAuthor(Boolean.FALSE);
        }
        return detail;
    }

    @Override
    public PageResult<ArticleCardDTO> listPublic(int page, int size, Long categoryId, String tag,
                                                 String keyword, Long authorId, String sort) {
        int[] ps = clamp(page, size);
        String t = blankToNull(tag);
        String kw = blankToNull(keyword);
        String sortKey = SORT_HOT.equalsIgnoreCase(blankToNull(sort)) ? SORT_HOT : SORT_LATEST;
        List<Article> rows = articleMapper.selectPublicList(offset(ps[0], ps[1]), ps[1], categoryId, t, kw, authorId, sortKey);
        long total = articleMapper.countPublicList(categoryId, t, kw, authorId);
        return PageResult.of(total, toCards(rows));
    }

    @Override
    public PageResult<ArticleDetailDTO> listAdmin(int page, int size, String status, String reviewStatus,
                                                  String keyword, Long authorId) {
        int[] ps = clamp(page, size);
        String st = upperOrNull(status);
        String rst = upperOrNull(reviewStatus);
        String kw = blankToNull(keyword);
        List<Article> rows = articleMapper.selectAdminList(offset(ps[0], ps[1]), ps[1], st, rst, authorId, kw);
        long total = articleMapper.countAdminList(st, rst, authorId, kw);
        Map<Long, List<String>> tagMap = loadTagNamesByArticleIds(rows.stream().map(Article::getId).toList());
        Map<Long, String> categoryNames = loadCategoryNames(rows);
        Map<Long, UserInfoDTO> users = loadUsersByIds(rows.stream().map(Article::getAuthorId).toList());
        List<ArticleDetailDTO> list = rows.stream().map(a -> toDetail(a, tagMap, categoryNames, users)).toList();
        return PageResult.of(total, list);
    }

    @Override
    public PageResult<ArticleCardDTO> listMy(int page, int size, String status, String keyword) {
        UserContext.UserPrincipal user = UserContext.require();
        int[] ps = clamp(page, size);
        String st = upperOrNull(status);
        String kw = blankToNull(keyword);
        List<Article> rows = articleMapper.selectMyList(offset(ps[0], ps[1]), ps[1], user.id(), st, kw);
        long total = articleMapper.countMyList(user.id(), st, kw);
        return PageResult.of(total, toCards(rows));
    }

    @Override
    public CreatorStatsDTO myStats() {
        UserContext.UserPrincipal user = UserContext.require();
        ArticleAuthorAggregateRow row = articleMapper.selectAuthorAllStats(user.id());
        CreatorStatsDTO stats = new CreatorStatsDTO();
        stats.setTotalArticles(row == null || row.getArticleCount() == null ? 0L : row.getArticleCount());
        stats.setPublishedCount(zeroIfNull(row == null ? null : row.getPublishedCount()));
        stats.setDraftCount(zeroIfNull(row == null ? null : row.getDraftCount()));
        stats.setOfflineCount(zeroIfNull(row == null ? null : row.getOfflineCount()));
        stats.setTakedownCount(zeroIfNull(row == null ? null : row.getTakedownCount()));
        stats.setPendingReviewCount(zeroIfNull(row == null ? null : row.getPendingReviewCount()));
        stats.setTotalViews(zeroIfNull(row == null ? null : row.getTotalViews()));
        stats.setTotalLikes(zeroIfNull(row == null ? null : row.getTotalLikes()));
        stats.setTotalFavorites(zeroIfNull(row == null ? null : row.getTotalFavorites()));
        stats.setTotalComments(zeroIfNull(row == null ? null : row.getTotalComments()));
        // 粉丝数：interaction-service 批量统计（异常降级 0，不阻塞看板）
        stats.setFollowerCount(followerCountLenient(user.id()));
        return stats;
    }

    @Override
    public PageResult<ArticleCardDTO> listFollowing(int page, int size) {
        UserContext.UserPrincipal user = UserContext.require();
        int[] ps = clamp(page, size);
        List<Long> followingIds = listFollowingIdsLenient(user.id());
        if (followingIds.isEmpty()) {
            return PageResult.of(0, List.of());
        }
        List<Article> rows = articleMapper.selectFollowingList(offset(ps[0], ps[1]), ps[1], followingIds);
        long total = articleMapper.countFollowingList(followingIds);
        return PageResult.of(total, toCards(rows));
    }

    @Override
    public List<HotAuthorDTO> hotAuthors(int limit) {
        int capped = Math.max(1, Math.min(limit, 20));
        List<ArticleAuthorAggregateRow> rows = articleMapper.selectHotAuthorAggregates(capped);
        if (rows.isEmpty()) {
            return List.of();
        }
        List<Long> authorIds = rows.stream().map(ArticleAuthorAggregateRow::getAuthorId).toList();
        Map<Long, UserInfoDTO> users = loadUsersByIds(authorIds);
        Map<Long, AuthorStatsDTO> interactionStats = loadAuthorStatsBatch(currentViewerId(), authorIds);

        List<HotAuthorDTO> result = new ArrayList<>(rows.size());
        for (ArticleAuthorAggregateRow row : rows) {
            UserInfoDTO user = users.get(row.getAuthorId());
            // 已封禁/已删除用户不入榜
            if (user == null || "BANNED".equals(user.getStatus())) {
                continue;
            }
            AuthorStatsDTO stat = interactionStats.get(row.getAuthorId());
            HotAuthorDTO dto = new HotAuthorDTO();
            dto.setUserId(row.getAuthorId());
            dto.setUsername(user.getUsername());
            dto.setNickname(firstNonBlank(user.getNickname(), user.getUsername()));
            dto.setAvatarUrl(user.getAvatarUrl());
            dto.setBio(user.getBio());
            dto.setArticleCount(zeroIfNull(row.getArticleCount()));
            dto.setTotalViews(zeroIfNull(row.getTotalViews()));
            dto.setTotalLikes(zeroIfNull(row.getTotalLikes()));
            dto.setFollowerCount(stat == null ? null : stat.getFollowerCount());
            dto.setFollowed(stat == null ? Boolean.FALSE : Boolean.TRUE.equals(stat.getFollowed()));
            result.add(dto);
        }
        return result;
    }

    @Override
    public List<TagDTO> hotTags(int limit) {
        int capped = Math.max(1, Math.min(limit, 50));
        return tagMapper.selectHotWithCount(capped);
    }

    @Override
    public PageResult<ArticleIndexDTO> listPublishedInternal(int page, int size) {
        int[] ps = clamp(page, size);
        List<Article> rows = articleMapper.selectPublishedForIndex(offset(ps[0], ps[1]), ps[1]);
        long total = articleMapper.countPublishedForIndex();
        Map<Long, UserInfoDTO> users = loadUsersByIds(rows.stream().map(Article::getAuthorId).toList());
        return PageResult.of(total, rows.stream().map(a -> toIndex(a, users)).toList());
    }

    @Override
    public ArticleIndexDTO getInternalById(Long id) {
        Article article = articleMapper.selectById(id); // 逻辑删除过滤后查不到 → 40401
        if (article == null) {
            throw BizException.notFound("文章不存在");
        }
        return toIndex(article, loadUsersByIds(List.of(article.getAuthorId())));
    }

    @Override
    public List<ArticleCardDTO> batchCards(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Long> distinctIds = ids.stream().filter(Objects::nonNull).distinct().toList();
        if (distinctIds.isEmpty()) {
            return List.of();
        }
        List<Article> rows = articleMapper.selectPublishedByIds(distinctIds);
        return toCards(rows);
    }

    @Override
    public AuthorStatsDTO authorStats(Long authorId) {
        ArticleAuthorAggregateRow row = authorId == null ? null : articleMapper.selectAuthorPublishedStats(authorId);
        AuthorStatsDTO dto = new AuthorStatsDTO();
        dto.setUserId(authorId);
        dto.setArticleCount(zeroIfNull(row == null ? null : row.getArticleCount()));
        dto.setTotalViews(zeroIfNull(row == null ? null : row.getTotalViews()));
        dto.setTotalLikes(zeroIfNull(row == null ? null : row.getTotalLikes()));
        dto.setTotalFavorites(zeroIfNull(row == null ? null : row.getTotalFavorites()));
        dto.setTotalComments(zeroIfNull(row == null ? null : row.getTotalComments()));
        // 粉丝/关注数由调用方（user-service / interaction-service）补齐，此处不填
        return dto;
    }

    @Override
    public ArticlePlatformStatsDTO platformStats() {
        ArticleStatusStatsRow row = articleMapper.selectStatusStats();
        ArticlePlatformStatsDTO dto = new ArticlePlatformStatsDTO();
        dto.setArticleTotal(zeroIfNull(row == null ? null : row.getArticleTotal()));
        dto.setPublishedTotal(zeroIfNull(row == null ? null : row.getPublishedTotal()));
        dto.setDraftTotal(zeroIfNull(row == null ? null : row.getDraftTotal()));
        dto.setOfflineTotal(zeroIfNull(row == null ? null : row.getOfflineTotal()));
        dto.setTakedownTotal(zeroIfNull(row == null ? null : row.getTakedownTotal()));
        dto.setPendingReviewTotal(zeroIfNull(row == null ? null : row.getPendingReviewTotal()));
        dto.setUnreviewedTotal(zeroIfNull(row == null ? null : row.getUnreviewedTotal()));
        dto.setTotalViews(zeroIfNull(row == null ? null : row.getTotalViews()));
        return dto;
    }

    @Override
    public List<ArchiveDTO> archives() {
        List<Article> rows = articleMapper.selectArchives();
        Map<Integer, Map<Integer, List<ArchiveDTO.ArchiveItem>>> byYear = new TreeMap<>(Comparator.reverseOrder());
        for (Article a : rows) {
            LocalDateTime createdAt = a.getCreatedAt();
            if (createdAt == null) {
                continue;
            }
            byYear.computeIfAbsent(createdAt.getYear(), y -> new TreeMap<>(Comparator.reverseOrder()))
                    .computeIfAbsent(createdAt.getMonthValue(), m -> new ArrayList<>())
                    .add(new ArchiveDTO.ArchiveItem(a.getId(), a.getTitle(), createdAt.toLocalDate()));
        }
        List<ArchiveDTO> result = new ArrayList<>();
        for (Map.Entry<Integer, Map<Integer, List<ArchiveDTO.ArchiveItem>>> yearEntry : byYear.entrySet()) {
            List<ArchiveDTO.ArchiveMonth> months = new ArrayList<>();
            for (Map.Entry<Integer, List<ArchiveDTO.ArchiveItem>> monthEntry : yearEntry.getValue().entrySet()) {
                months.add(new ArchiveDTO.ArchiveMonth(monthEntry.getKey(), monthEntry.getValue()));
            }
            result.add(new ArchiveDTO(yearEntry.getKey(), months));
        }
        return result;
    }

    // ==================== 浏览量（Redis 自增 + 定时回写） ====================

    /** GET 详情（PUBLISHED）浏览量 +1：INCR view:article:{id}；Redis 不可用降级跳过，不影响主流程。 */
    private void recordView(Article article) {
        try {
            String key = VIEW_KEY_PREFIX + article.getId();
            Long value = redisTemplate.opsForValue().increment(key);
            // 首次写入（key 不存在）时以库中累计值为基数，保证 GREATEST 回写不丢量
            if (value != null && value == 1L && article.getViewCount() != null && article.getViewCount() > 0) {
                redisTemplate.opsForValue().set(key, String.valueOf(article.getViewCount() + 1));
            }
            redisTemplate.opsForSet().add(VIEW_DIRTY_KEY, String.valueOf(article.getId()));
        } catch (Exception e) {
            log.warn("Redis 不可用，浏览量自增降级跳过 articleId={} err={}", article.getId(), e.getMessage());
        }
    }

    @Override
    @Scheduled(fixedDelay = 60000)
    public void flushViewCountToDb() {
        Set<String> dirty;
        try {
            dirty = redisTemplate.opsForSet().members(VIEW_DIRTY_KEY);
        } catch (Exception e) {
            log.warn("Redis 不可用，本轮浏览量回写跳过 err={}", e.getMessage());
            return;
        }
        if (dirty == null || dirty.isEmpty()) {
            return;
        }
        for (String idStr : dirty) {
            try {
                String value = redisTemplate.opsForValue().get(VIEW_KEY_PREFIX + idStr);
                if (value == null) {
                    redisTemplate.opsForSet().remove(VIEW_DIRTY_KEY, idStr);
                    continue;
                }
                articleMapper.updateViewCountGreatest(Long.parseLong(idStr), Long.parseLong(value));
                redisTemplate.opsForSet().remove(VIEW_DIRTY_KEY, idStr);
            } catch (Exception e) {
                log.warn("浏览量回写失败 articleId={} err={}", idStr, e.getMessage());
            }
        }
    }

    // ==================== 私有辅助 ====================

    private Article requireArticle(Long id) {
        Article article = articleMapper.selectById(id);
        if (article == null) {
            throw BizException.notFound("文章不存在");
        }
        return article;
    }

    private void validateCategory(Long categoryId) {
        if (categoryId == null) {
            return;
        }
        if (categoryMapper.selectById(categoryId) == null) {
            throw BizException.notFound("分类不存在");
        }
    }

    /** 标签去空格、按小写（Locale.ROOT）去重（保留首次写法）、去空名，超长 40001（P1-8）。 */
    private List<String> normalizeTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return List.of();
        }
        Map<String, String> seen = new LinkedHashMap<>();
        for (String raw : tags) {
            if (raw == null) {
                continue;
            }
            String name = raw.trim();
            if (name.isEmpty()) {
                continue;
            }
            if (name.length() > MAX_TAG_NAME_LENGTH) {
                throw BizException.badRequest("标签名最长 " + MAX_TAG_NAME_LENGTH + " 字：" + name);
            }
            // ["Java","java"] 视为同一标签（库内 name 唯一索引在 CI 排序规则下不区分大小写）
            seen.putIfAbsent(name.toLowerCase(Locale.ROOT), name);
        }
        return new ArrayList<>(seen.values());
    }

    /** 标签全量替换：先清 rel，再按名 upsert tag 并插入 rel（按 tagId 去重，P1-8）。 */
    private void saveTagRels(Long articleId, List<String> names) {
        tagRelMapper.delete(new LambdaQueryWrapper<ArticleTagRel>().eq(ArticleTagRel::getArticleId, articleId));
        Set<Long> seenTagIds = new LinkedHashSet<>();
        for (String name : names) {
            Long tagId = upsertTag(name);
            // 并发 upsert 可能解析出相同 tagId，跳过重复 rel 防 uk_article_tag 冲突
            if (seenTagIds.add(tagId)) {
                ArticleTagRel rel = new ArticleTagRel();
                rel.setArticleId(articleId);
                rel.setTagId(tagId);
                tagRelMapper.insert(rel);
            }
        }
    }

    /** 按名 upsert 标签：插入并发唯一键冲突时回查已有记录（P1-8），绝不向调用方抛 500。 */
    private Long upsertTag(String name) {
        ArticleTag existing = tagMapper.selectOne(new LambdaQueryWrapper<ArticleTag>().eq(ArticleTag::getName, name));
        if (existing != null) {
            return existing.getId();
        }
        ArticleTag tag = new ArticleTag();
        tag.setName(name);
        try {
            tagMapper.insert(tag); // IdType.AUTO，插入后回填 id
            return tag.getId();
        } catch (DuplicateKeyException e) {
            // 并发建同名词标签：回查抢先写入的记录，取其 id
            ArticleTag race = tagMapper.selectOne(new LambdaQueryWrapper<ArticleTag>().eq(ArticleTag::getName, name));
            if (race != null) {
                return race.getId();
            }
            throw e;
        }
    }

    /** 组装 ArticleEvent（契约全字段，含可选 authorNickname/authorAvatar/publishedAt 与唯一 eventId）。 */
    private ArticleEvent buildEvent(Article article, ArticleEvent.Action action) {
        ArticleEvent event = new ArticleEvent();
        event.setAction(action);
        event.setId(article.getId());
        // P1-14：每轮事件分配唯一 eventId，通知侧按 (userId, eventId) 幂等，二次下架不再被旧三元组吞并
        event.setEventId(UUID.randomUUID().toString());
        event.setTitle(article.getTitle());
        event.setSummary(article.getSummary());
        event.setContent(article.getContent());
        event.setCoverUrl(article.getCoverUrl());
        event.setAuthorId(article.getAuthorId());
        event.setAuthorName(article.getAuthorName());
        event.setCategoryId(article.getCategoryId());
        if (article.getCategoryId() != null) {
            ArticleCategory category = categoryMapper.selectById(article.getCategoryId());
            if (category != null) {
                event.setCategoryName(category.getName());
            }
        }
        event.setTags(loadTagNames(article.getId()));
        UserInfoDTO author = loadUsersByIds(List.of(article.getAuthorId())).get(article.getAuthorId());
        if (author != null) {
            event.setAuthorNickname(firstNonBlank(author.getNickname(), author.getUsername()));
            event.setAuthorAvatar(author.getAvatarUrl());
        }
        event.setPublishedAt(article.getPublishedAt());
        event.setUpdatedAt(article.getUpdatedAt() != null ? article.getUpdatedAt() : LocalDateTime.now());
        return event;
    }

    private ArticleDetailDTO toDetail(Article article) {
        return toDetail(article,
                loadTagNamesByArticleIds(List.of(article.getId())),
                loadCategoryNames(List.of(article)),
                Map.of());
    }

    private ArticleDetailDTO toDetail(Article article,
                                      Map<Long, List<String>> tagNames,
                                      Map<Long, String> categoryNames,
                                      Map<Long, UserInfoDTO> users) {
        ArticleDetailDTO detail = new ArticleDetailDTO();
        fillCard(article, detail, tagNames, categoryNames);
        fillAuthor(article, detail, users);
        detail.setContent(article.getContent());
        detail.setStatus(article.getStatus());
        detail.setUpdatedAt(article.getUpdatedAt());
        detail.setTakedownReason(article.getTakedownReason());
        detail.setTakedownAt(article.getTakedownAt());
        detail.setLiked(Boolean.FALSE);
        detail.setFavorited(Boolean.FALSE);
        detail.setFollowedAuthor(Boolean.FALSE);
        return detail;
    }

    private List<ArticleCardDTO> toCards(List<Article> rows) {
        Map<Long, List<String>> tagNames = loadTagNamesByArticleIds(rows.stream().map(Article::getId).toList());
        Map<Long, String> categoryNames = loadCategoryNames(rows);
        Map<Long, UserInfoDTO> users = loadUsersByIds(rows.stream().map(Article::getAuthorId).toList());
        List<ArticleCardDTO> cards = new ArrayList<>(rows.size());
        for (Article row : rows) {
            ArticleCardDTO card = new ArticleCardDTO();
            fillCard(row, card, tagNames, categoryNames);
            fillAuthor(row, card, users);
            cards.add(card);
        }
        return cards;
    }

    private void fillAuthor(Article article, ArticleCardDTO card, Map<Long, UserInfoDTO> users) {
        if (article.getAuthorId() == null || users == null || users.isEmpty()) {
            return;
        }
        UserInfoDTO author = users.get(article.getAuthorId());
        if (author != null) {
            card.setAuthorNickname(firstNonBlank(author.getNickname(), author.getUsername()));
            card.setAuthorAvatar(blankToNull(author.getAvatarUrl()));
        }
    }

    private void fillCard(Article article, ArticleCardDTO card,
                          Map<Long, List<String>> tagNames, Map<Long, String> categoryNames) {
        card.setId(article.getId());
        card.setTitle(article.getTitle());
        card.setSummary(article.getSummary());
        card.setCoverUrl(article.getCoverUrl());
        card.setAuthorId(article.getAuthorId());
        card.setAuthorName(article.getAuthorName());
        card.setCategoryId(article.getCategoryId());
        // 文章可无分类：categoryId 为 null 时直接置空，避免 Map.of() 不可变 map 对 null key 抛 NPE
        card.setCategoryName(article.getCategoryId() == null ? null : categoryNames.get(article.getCategoryId()));
        card.setTags(tagNames.getOrDefault(article.getId(), List.of()));
        card.setViewCount(article.getViewCount());
        card.setLikeCount(article.getLikeCount());
        card.setFavoriteCount(article.getFavoriteCount());
        card.setCommentCount(article.getCommentCount());
        card.setStatus(article.getStatus());
        card.setReviewStatus(article.getReviewStatus());
        card.setPublishedAt(article.getPublishedAt());
        card.setCreatedAt(article.getCreatedAt());
    }

    private ArticleIndexDTO toIndex(Article article, Map<Long, UserInfoDTO> users) {
        ArticleIndexDTO dto = new ArticleIndexDTO();
        dto.setId(article.getId());
        dto.setAuthorId(article.getAuthorId());
        dto.setTitle(article.getTitle());
        dto.setSummary(article.getSummary());
        dto.setContent(article.getContent());
        dto.setCoverUrl(article.getCoverUrl());
        dto.setAuthorName(article.getAuthorName());
        UserInfoDTO author = users.get(article.getAuthorId());
        if (author != null) {
            dto.setAuthorNickname(firstNonBlank(author.getNickname(), author.getUsername()));
            dto.setAuthorAvatar(author.getAvatarUrl());
        }
        dto.setCategoryId(article.getCategoryId());
        if (article.getCategoryId() != null) {
            ArticleCategory category = categoryMapper.selectById(article.getCategoryId());
            if (category != null) {
                dto.setCategoryName(category.getName());
            }
        }
        dto.setTags(loadTagNames(article.getId()));
        dto.setViewCount(article.getViewCount());
        dto.setLikeCount(article.getLikeCount());
        dto.setStatus(article.getStatus());
        dto.setPublishedAt(article.getPublishedAt());
        dto.setUpdatedAt(article.getUpdatedAt());
        return dto;
    }

    /** S3：编辑/状态流转更新前清空统计与版本列，依赖 MP NOT_NULL 策略避免覆盖并发到达的计数与版本。 */
    private static void clearCounterFields(Article article) {
        article.setViewCount(null);
        article.setLikeCount(null);
        article.setLikeCountVer(null);
        article.setFavoriteCount(null);
        article.setFavoriteCountVer(null);
        article.setCommentCount(null);
        article.setCommentCountVer(null);
    }

    /**
     * B3：优先经由事务发件箱（article_sync_outbox）同事务持久化 + 提交后投递 + 定时补偿重放，
     * 保障发布/更新/下架/删除事件零丢失；纯单测无发件箱 Bean 时退化为 afterCommit 直发。
     */
    private void publishAfterCommit(String routingKey, ArticleEvent event) {
        ArticleOutboxRelay relay = outboxRelayProvider == null ? null : outboxRelayProvider.getIfAvailable();
        if (relay != null) {
            relay.recordAndPublishAfterCommit(routingKey, event);
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    eventPublisher.send(routingKey, event);
                }
            });
        } else {
            eventPublisher.send(routingKey, event);
        }
    }

    /** 批量查用户（昵称/头像/状态）：Feign 异常或非 OK 一律降级为空 map，不阻塞列表。 */
    private Map<Long, UserInfoDTO> loadUsersByIds(Collection<Long> ids) {
        List<Long> distinct = ids == null ? List.of()
                : ids.stream().filter(Objects::nonNull).distinct().toList();
        if (distinct.isEmpty()) {
            return Map.of();
        }
        try {
            Result<Map<Long, UserInfoDTO>> resp = userClient.batchGetByIds(distinct);
            if (resp != null && resp.getCode() == Result.OK && resp.getData() != null) {
                return resp.getData();
            }
        } catch (Exception e) {
            log.warn("批量查询用户信息降级 ids={} err={}", distinct, e.getMessage());
        }
        return Map.of();
    }

    /** 批量查作者粉丝数/关注态：异常降级空 map。viewerId 可为 null（匿名）。 */
    private Map<Long, AuthorStatsDTO> loadAuthorStatsBatch(Long viewerId, List<Long> authorIds) {
        if (authorIds == null || authorIds.isEmpty()) {
            return Map.of();
        }
        try {
            Result<Map<Long, AuthorStatsDTO>> resp = interactionClient.batchAuthorStats(viewerId, authorIds);
            if (resp != null && resp.getCode() == Result.OK && resp.getData() != null) {
                return resp.getData();
            }
        } catch (Exception e) {
            log.warn("批量查询作者互动统计降级 authorIds={} err={}", authorIds, e.getMessage());
        }
        return Map.of();
    }

    /** 单作者粉丝数（异常降级 0）。 */
    private long followerCountLenient(long userId) {
        AuthorStatsDTO stat = loadAuthorStatsBatch(null, List.of(userId)).get(userId);
        return stat == null || stat.getFollowerCount() == null ? 0L : stat.getFollowerCount();
    }

    /** 当前登录用户 id；匿名返回 null（透传给 interaction-service 的 viewerId）。 */
    private Long currentViewerId() {
        UserContext.UserPrincipal user = UserContext.get();
        return user == null ? null : user.id();
    }

    /** 关注作者 ID 列表：interaction-service 不可用降级为空列表（关注动态显示空分页）。 */
    private List<Long> listFollowingIdsLenient(long userId) {
        try {
            Result<List<Long>> resp = interactionClient.listFollowingIds(userId);
            if (resp != null && resp.getCode() == Result.OK && resp.getData() != null) {
                return resp.getData().stream().filter(Objects::nonNull).distinct().toList();
            }
        } catch (Exception e) {
            log.warn("查询关注作者列表降级 userId={} err={}", userId, e.getMessage());
        }
        return List.of();
    }

    private Map<Long, String> loadCategoryNames(List<Article> rows) {
        List<Long> categoryIds = rows.stream()
                .map(Article::getCategoryId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (categoryIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> names = new HashMap<>();
        for (ArticleCategory category : categoryMapper.selectByIds(categoryIds)) {
            names.put(category.getId(), category.getName());
        }
        return names;
    }

    private Map<Long, List<String>> loadTagNamesByArticleIds(List<Long> articleIds) {
        if (articleIds.isEmpty()) {
            return Map.of();
        }
        List<ArticleTagRel> rels = tagRelMapper.selectList(
                new LambdaQueryWrapper<ArticleTagRel>().in(ArticleTagRel::getArticleId, articleIds));
        if (rels.isEmpty()) {
            return Map.of();
        }
        List<Long> tagIds = rels.stream().map(ArticleTagRel::getTagId).distinct().sorted().toList();
        Map<Long, String> nameById = new HashMap<>();
        for (ArticleTag tag : tagMapper.selectByIds(tagIds)) {
            nameById.put(tag.getId(), tag.getName());
        }
        Map<Long, List<String>> result = new HashMap<>();
        for (ArticleTagRel rel : rels) {
            String name = nameById.get(rel.getTagId());
            if (name != null) {
                result.computeIfAbsent(rel.getArticleId(), k -> new ArrayList<>()).add(name);
            }
        }
        result.values().forEach(Collections::sort);
        return result;
    }

    private List<String> loadTagNames(Long articleId) {
        return loadTagNamesByArticleIds(List.of(articleId)).getOrDefault(articleId, List.of());
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a;
        }
        return b;
    }

    private static long zeroIfNull(Long value) {
        return value == null ? 0L : value;
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }

    private static String upperOrNull(String s) {
        String trimmed = blankToNull(s);
        return trimmed == null ? null : trimmed.toUpperCase();
    }

    private static int[] clamp(int page, int size) {
        int p = Math.max(page, 1);
        int s = size < 1 ? 10 : Math.min(size, 100);
        return new int[]{p, s};
    }

    private static long offset(int page, int size) {
        return (long) (page - 1) * size;
    }
}
