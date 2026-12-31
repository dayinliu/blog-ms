package com.blog.interaction.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.ArticleCardDTO;
import com.blog.contract.dto.ArticleIndexDTO;
import com.blog.contract.dto.AuthorStatsDTO;
import com.blog.contract.dto.CommentMetaDTO;
import com.blog.contract.dto.InteractionPlatformStatsDTO;
import com.blog.contract.dto.InteractionStatusDTO;
import com.blog.contract.dto.ReportDTO;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.event.InteractionEvent;
import com.blog.contract.event.ReportEvent;
import com.blog.contract.feign.ArticleInternalClient;
import com.blog.contract.feign.CommentInternalClient;
import com.blog.contract.feign.UserClient;
import com.blog.interaction.dm.entity.DmConversation;
import com.blog.interaction.dm.entity.DmMember;
import com.blog.interaction.dm.entity.DmMessage;
import com.blog.interaction.dm.mapper.DmBlockMapper;
import com.blog.interaction.dm.mapper.DmConversationMapper;
import com.blog.interaction.dm.mapper.DmMemberMapper;
import com.blog.interaction.dm.mapper.DmMessageMapper;
import com.blog.interaction.dm.service.DmConversationStateSupport;
import com.blog.interaction.dm.service.DmOutboxService;
import com.blog.interaction.dm.service.DmUserValidator;
import com.blog.interaction.dto.FollowUserDTO;
import com.blog.interaction.dto.ReportCreateRequest;
import com.blog.interaction.dto.ReportHandleRequest;
import com.blog.interaction.entity.ArticleFavorite;
import com.blog.interaction.entity.ArticleLike;
import com.blog.interaction.entity.ContentReport;
import com.blog.interaction.entity.UserFollow;
import com.blog.interaction.mapper.ArticleFavoriteMapper;
import com.blog.interaction.mapper.ArticleLikeMapper;
import com.blog.interaction.mapper.ContentReportMapper;
import com.blog.interaction.mapper.UserFollowMapper;
import com.blog.interaction.mq.InteractionEventPublisher;
import com.blog.interaction.service.InteractionService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 社区互动与举报服务实现（契约 v2.0 §3.3）。
 *
 * <p>分页说明：MP 3.5.9 起 PaginationInnerInterceptor 独立为 mybatis-plus-jsqlparser 模块，
 * 父 pom 未纳管该依赖，故与 user/comment 模块一致用 selectCount + LIMIT offset, size 手工分页。</p>
 *
 * <p>幂等说明：点赞/收藏/关注依赖唯一键（uk_user_article / uk_follower_following），
 * 重复写入捕获 {@link DuplicateKeyException} 视为已存在不报错；仅在状态真正变化（新插入/删除成功）
 * 时发送 MQ 事件，避免重复通知；事件携带最新准确计数（currentCount）供 article-service 覆盖同步防漂移。</p>
 */
@Slf4j
@Service
public class InteractionServiceImpl implements InteractionService {

    static final int MAX_PAGE_SIZE = 100;
    static final int MAX_SNIPPET_LENGTH = 255;
    static final int MAX_REASON_DETAIL_LENGTH = 500;

    static final String TARGET_TYPE_ARTICLE = "ARTICLE";
    static final String TARGET_TYPE_COMMENT = "COMMENT";
    static final String TARGET_TYPE_MESSAGE = "MESSAGE";
    static final Set<String> TARGET_TYPES = Set.of(TARGET_TYPE_ARTICLE, TARGET_TYPE_COMMENT, TARGET_TYPE_MESSAGE);

    /** MESSAGE 举报允许的处置动作白名单（DM v1.0 §5.2，拒文章下架/评论隐藏/组合动作）。 */
    static final Set<String> MESSAGE_ALLOWED_HANDLE_ACTIONS = Set.of("DISMISS", "BAN_USER", "NONE");

    static final Set<String> REASON_TYPES = Set.of("SPAM", "ABUSE", "ILLEGAL", "PLAGIARISM", "OTHER");
    static final Set<String> REPORT_STATUSES = Set.of("PENDING", "PROCESSING", "RESOLVED", "DISMISSED");
    static final Set<String> HANDLE_STATUSES = Set.of("RESOLVED", "DISMISSED");

    static final String STATUS_PENDING = "PENDING";
    static final String STATUS_PROCESSING = "PROCESSING";
    /** 抢占租约超时（秒）：超过该时长仍停留在 PROCESSING 的举报单允许被管理员重新抢占恢复。 */
    static final long CLAIM_LEASE_SECONDS = 60L;

    private final ArticleLikeMapper articleLikeMapper;
    private final ArticleFavoriteMapper articleFavoriteMapper;
    private final UserFollowMapper userFollowMapper;
    private final ContentReportMapper contentReportMapper;
    private final ArticleInternalClient articleInternalClient;
    private final CommentInternalClient commentInternalClient;
    private final UserClient userClient;
    private final InteractionEventPublisher eventPublisher;
    /** 复用 DM 用户状态校验器（P1-10）：fail-closed 区分 40401/40301/50001，禁关注封禁用户。 */
    private final DmUserValidator dmUserValidator;

    private final DmConversationMapper dmConversationMapper;
    private final DmBlockMapper dmBlockMapper;
    private final DmMemberMapper dmMemberMapper;
    private final DmMessageMapper dmMessageMapper;
    private final DmOutboxService dmOutboxService;
    private final PlatformTransactionManager transactionManager;

    /** 兼容旧版 8 参单测构造。 */
    public InteractionServiceImpl(ArticleLikeMapper articleLikeMapper,
                                  ArticleFavoriteMapper articleFavoriteMapper,
                                  UserFollowMapper userFollowMapper,
                                  ContentReportMapper contentReportMapper,
                                  ArticleInternalClient articleInternalClient,
                                  CommentInternalClient commentInternalClient,
                                  UserClient userClient,
                                  InteractionEventPublisher eventPublisher) {
        this(articleLikeMapper, articleFavoriteMapper, userFollowMapper, contentReportMapper,
                articleInternalClient, commentInternalClient, userClient, eventPublisher,
                null, null, null, null, null, null);
    }

    /** Spring 完整注入构造（含私信关系锁与 MESSAGE 举报依赖）。 */
    @Autowired
    public InteractionServiceImpl(ArticleLikeMapper articleLikeMapper,
                                  ArticleFavoriteMapper articleFavoriteMapper,
                                  UserFollowMapper userFollowMapper,
                                  ContentReportMapper contentReportMapper,
                                  ArticleInternalClient articleInternalClient,
                                  CommentInternalClient commentInternalClient,
                                  UserClient userClient,
                                  InteractionEventPublisher eventPublisher,
                                  DmConversationMapper dmConversationMapper,
                                  DmBlockMapper dmBlockMapper,
                                  DmMemberMapper dmMemberMapper,
                                  DmMessageMapper dmMessageMapper,
                                  DmOutboxService dmOutboxService,
                                  PlatformTransactionManager transactionManager) {
        this.articleLikeMapper = articleLikeMapper;
        this.articleFavoriteMapper = articleFavoriteMapper;
        this.userFollowMapper = userFollowMapper;
        this.contentReportMapper = contentReportMapper;
        this.articleInternalClient = articleInternalClient;
        this.commentInternalClient = commentInternalClient;
        this.userClient = userClient;
        this.eventPublisher = eventPublisher;
        this.dmUserValidator = new DmUserValidator(userClient);
        this.dmConversationMapper = dmConversationMapper;
        this.dmBlockMapper = dmBlockMapper;
        this.dmMemberMapper = dmMemberMapper;
        this.dmMessageMapper = dmMessageMapper;
        this.dmOutboxService = dmOutboxService;
        this.transactionManager = transactionManager;
    }

    // ------------------------------------------------------------ 点赞/收藏

    @Override
    public InteractionStatusDTO likeArticle(Long articleId) {
        UserContext.UserPrincipal user = UserContext.require();
        ArticleIndexDTO article = loadArticleRequired(articleId);
        requirePublishedArticle(article, "文章不存在"); // P1-5
        long authorId = authorIdOf(article);

        ArticleLike like = new ArticleLike();
        like.setUserId(user.id());
        like.setArticleId(articleId);
        like.setAuthorId(authorId);
        like.setCreatedAt(LocalDateTime.now());
        boolean inserted = insertIdempotent(() -> articleLikeMapper.insert(like));

        long likeCount = articleLikeMapper.selectCount(ofColumn(ArticleLike::getArticleId, articleId));
        if (inserted) {
            eventPublisher.publish(new InteractionEvent(InteractionEvent.Action.LIKED,
                    user.id(), user.username(), authorId, articleId, article.getTitle(),
                    likeCount, LocalDateTime.now()));
        }
        return buildStatus(user.id(), articleId);
    }

    @Override
    public InteractionStatusDTO unlikeArticle(Long articleId) {
        UserContext.UserPrincipal user = UserContext.require();
        // 取消点赞不校验文章存在性：文章被删除后仍应可移除点赞
        ArticleLike existing = articleLikeMapper.selectOne(
                ofTwoColumns(ArticleLike::getUserId, user.id(), ArticleLike::getArticleId, articleId));
        int deleted = articleLikeMapper.delete(
                ofTwoColumns(ArticleLike::getUserId, user.id(), ArticleLike::getArticleId, articleId));
        long likeCount = articleLikeMapper.selectCount(ofColumn(ArticleLike::getArticleId, articleId));
        if (deleted > 0) {
            Long targetUserId = existing == null ? null : existing.getAuthorId();
            eventPublisher.publish(new InteractionEvent(InteractionEvent.Action.UNLIKED,
                    user.id(), user.username(), targetUserId, articleId,
                    lenientArticleTitle(articleId), likeCount, LocalDateTime.now()));
        }
        return buildStatus(user.id(), articleId);
    }

    @Override
    public InteractionStatusDTO favoriteArticle(Long articleId) {
        UserContext.UserPrincipal user = UserContext.require();
        ArticleIndexDTO article = loadArticleRequired(articleId);
        requirePublishedArticle(article, "文章不存在"); // P1-5
        long authorId = authorIdOf(article);

        ArticleFavorite favorite = new ArticleFavorite();
        favorite.setUserId(user.id());
        favorite.setArticleId(articleId);
        favorite.setAuthorId(authorId);
        favorite.setCreatedAt(LocalDateTime.now());
        boolean inserted = insertIdempotent(() -> articleFavoriteMapper.insert(favorite));

        long favoriteCount = articleFavoriteMapper.selectCount(ofColumn(ArticleFavorite::getArticleId, articleId));
        if (inserted) {
            eventPublisher.publish(new InteractionEvent(InteractionEvent.Action.FAVORITED,
                    user.id(), user.username(), authorId, articleId, article.getTitle(),
                    favoriteCount, LocalDateTime.now()));
        }
        return buildStatus(user.id(), articleId);
    }

    @Override
    public InteractionStatusDTO unfavoriteArticle(Long articleId) {
        UserContext.UserPrincipal user = UserContext.require();
        ArticleFavorite existing = articleFavoriteMapper.selectOne(
                ofTwoColumns(ArticleFavorite::getUserId, user.id(), ArticleFavorite::getArticleId, articleId));
        int deleted = articleFavoriteMapper.delete(
                ofTwoColumns(ArticleFavorite::getUserId, user.id(), ArticleFavorite::getArticleId, articleId));
        long favoriteCount = articleFavoriteMapper.selectCount(ofColumn(ArticleFavorite::getArticleId, articleId));
        if (deleted > 0) {
            Long targetUserId = existing == null ? null : existing.getAuthorId();
            eventPublisher.publish(new InteractionEvent(InteractionEvent.Action.UNFAVORITED,
                    user.id(), user.username(), targetUserId, articleId,
                    lenientArticleTitle(articleId), favoriteCount, LocalDateTime.now()));
        }
        return buildStatus(user.id(), articleId);
    }

    @Override
    public InteractionStatusDTO articleStatus(Long articleId) {
        UserContext.UserPrincipal viewer = UserContext.get();
        return buildStatus(viewer == null ? null : viewer.id(), articleId);
    }

    @Override
    public PageResult<ArticleCardDTO> userFavorites(Long userId, int page, int size) {
        int pageNo = Math.max(1, page);
        int pageSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);

        long total = articleFavoriteMapper.selectCount(ofColumn(ArticleFavorite::getUserId, userId));
        List<ArticleFavorite> rows = articleFavoriteMapper.selectList(
                ofColumn(ArticleFavorite::getUserId, userId)
                        .orderByDesc(ArticleFavorite::getCreatedAt)
                        .orderByDesc(ArticleFavorite::getId)
                        .last("LIMIT " + pageSize + " OFFSET " + (long) (pageNo - 1) * pageSize));
        if (rows.isEmpty()) {
            return PageResult.of(total, List.of());
        }
        List<Long> orderedArticleIds = rows.stream().map(ArticleFavorite::getArticleId).toList();
        return PageResult.of(total, fetchArticleCards(orderedArticleIds));
    }

    /** batch-cards 仅回填 PUBLISHED 文章；按收藏时间倒序重排，缺失（下架/草稿）的剔除。 */
    private List<ArticleCardDTO> fetchArticleCards(List<Long> orderedArticleIds) {
        Result<List<ArticleCardDTO>> resp;
        try {
            resp = articleInternalClient.batchCards(orderedArticleIds);
        } catch (Exception e) {
            log.warn("回填收藏文章卡片失败（article-service 不可用）: {}", e.getMessage());
            return List.of();
        }
        if (resp == null || resp.getCode() != Result.OK || resp.getData() == null) {
            return List.of();
        }
        Map<Long, ArticleCardDTO> byId = resp.getData().stream()
                .filter(card -> card != null && card.getId() != null)
                .collect(Collectors.toMap(ArticleCardDTO::getId, Function.identity(), (a, b) -> a));
        return orderedArticleIds.stream()
                .map(byId::get)
                .filter(Objects::nonNull)
                .toList();
    }

    private InteractionStatusDTO buildStatus(Long viewerId, Long articleId) {
        boolean liked = viewerId != null && articleLikeMapper.selectCount(
                ofTwoColumns(ArticleLike::getUserId, viewerId, ArticleLike::getArticleId, articleId)) > 0;
        boolean favorited = viewerId != null && articleFavoriteMapper.selectCount(
                ofTwoColumns(ArticleFavorite::getUserId, viewerId, ArticleFavorite::getArticleId, articleId)) > 0;
        long likeCount = articleLikeMapper.selectCount(ofColumn(ArticleLike::getArticleId, articleId));
        long favoriteCount = articleFavoriteMapper.selectCount(ofColumn(ArticleFavorite::getArticleId, articleId));
        return new InteractionStatusDTO(liked, favorited, likeCount, favoriteCount);
    }

    // ------------------------------------------------------------ 关注

    @Override
    public AuthorStatsDTO follow(Long targetUserId) {
        UserContext.UserPrincipal user = UserContext.require();
        if (targetUserId == null || targetUserId == user.id()) {
            throw BizException.badRequest("不能关注自己");
        }
        // P1-10：锁外先完成远程用户状态校验（存在且 ACTIVE，封禁 40301 / 依赖不可用 50001 fail-closed），
        // 禁止在 DB 关系锁内执行 Feign
        dmUserValidator.requireActive(targetUserId, "对方账号已被封禁");

        runInTxWithDeadlockRetry(() -> {
            // DM v1.0 §2.5.3：用户对关系锁内查双向拉黑并按精确 WAIT_B（或镜像 WAIT_A）持久化永久解锁
            if (dmConversationMapper != null && dmBlockMapper != null) {
                long lo = Math.min(user.id(), targetUserId);
                long hi = Math.max(user.id(), targetUserId);
                DmConversation conv = dmConversationMapper.lockByPair(lo, hi);
                if (conv == null) {
                    dmConversationMapper.insertIgnore(lo, hi);
                    conv = dmConversationMapper.lockByPair(lo, hi);
                }
                if (dmBlockMapper.countEitherDirection(user.id(), targetUserId) > 0) {
                    throw BizException.forbidden("由于对方或你的隐私设置，无法关注");
                }
                UserFollow follow = new UserFollow();
                follow.setFollowerId(user.id());
                follow.setFollowingId(targetUserId);
                follow.setCreatedAt(LocalDateTime.now());
                boolean inserted = insertIdempotent(() -> userFollowMapper.insert(follow));

                // S2：仅在精确 WAIT_B / 镜像等待态（对方已首发、本人未发且未解锁）回关时立即写入 unlocked_at
                boolean unlockedNow = false;
                if (conv != null && !conv.isUnlocked()
                        && conv.firstSentAtOf(targetUserId) != null
                        && conv.firstSentAtOf(user.id()) == null) {
                    unlockedNow = dmConversationMapper.unlockIfLocked(conv.getId()) > 0;
                    if (unlockedNow && dmOutboxService != null) {
                        dmOutboxService.append(DmOutboxService.PERMISSION_CHANGED, conv.getId(), null, user.id());
                        dmOutboxService.append(DmOutboxService.PERMISSION_CHANGED, conv.getId(), null, targetUserId);
                    }
                }
                if (inserted) {
                    publishEventAfterCommit(new InteractionEvent(InteractionEvent.Action.FOLLOWED,
                            user.id(), user.username(), targetUserId, null, null, null, LocalDateTime.now()));
                }
                return null;
            }

            UserFollow follow = new UserFollow();
            follow.setFollowerId(user.id());
            follow.setFollowingId(targetUserId);
            follow.setCreatedAt(LocalDateTime.now());
            boolean inserted = insertIdempotent(() -> userFollowMapper.insert(follow));
            if (inserted) {
                publishEventAfterCommit(new InteractionEvent(InteractionEvent.Action.FOLLOWED,
                        user.id(), user.username(), targetUserId, null, null, null, LocalDateTime.now()));
            }
            return null;
        });
        return authorStats(targetUserId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AuthorStatsDTO unfollow(Long targetUserId) {
        UserContext.UserPrincipal user = UserContext.require();
        if (targetUserId == null) {
            throw BizException.badRequest("targetUserId 不能为空");
        }
        // DM v1.0 §2.5.3：存在会话行时先对 dm_conversation(lo,hi) 加 FOR UPDATE 锁
        DmConversation conv = null;
        if (dmConversationMapper != null) {
            long lo = Math.min(user.id(), targetUserId);
            long hi = Math.max(user.id(), targetUserId);
            conv = dmConversationMapper.lockByPair(lo, hi);
        }
        int deleted = userFollowMapper.delete(
                ofTwoColumns(UserFollow::getFollowerId, user.id(), UserFollow::getFollowingId, targetUserId));
        if (deleted > 0) {
            if (conv != null && dmOutboxService != null) {
                dmOutboxService.append(DmOutboxService.PERMISSION_CHANGED, conv.getId(), null, user.id());
                dmOutboxService.append(DmOutboxService.PERMISSION_CHANGED, conv.getId(), null, targetUserId);
            }
            publishEventAfterCommit(new InteractionEvent(InteractionEvent.Action.UNFOLLOWED,
                    user.id(), user.username(), targetUserId, null, null, null, LocalDateTime.now()));
        }
        return authorStats(targetUserId);
    }

    @Override
    public PageResult<FollowUserDTO> followers(Long userId, int page, int size) {
        // 被查看者的粉丝：following_id = userId 的行，条目用户为 follower_id
        long total = userFollowMapper.selectCount(ofColumn(UserFollow::getFollowingId, userId));
        List<UserFollow> rows = userFollowMapper.selectList(ofColumn(UserFollow::getFollowingId, userId)
                .orderByDesc(UserFollow::getCreatedAt)
                .orderByDesc(UserFollow::getId)
                .last(pageClause(page, size)));
        return PageResult.of(total, toFollowUserDTOs(rows, UserFollow::getFollowerId));
    }

    @Override
    public PageResult<FollowUserDTO> following(Long userId, int page, int size) {
        // 被查看者关注的人：follower_id = userId 的行，条目用户为 following_id
        long total = userFollowMapper.selectCount(ofColumn(UserFollow::getFollowerId, userId));
        List<UserFollow> rows = userFollowMapper.selectList(ofColumn(UserFollow::getFollowerId, userId)
                .orderByDesc(UserFollow::getCreatedAt)
                .orderByDesc(UserFollow::getId)
                .last(pageClause(page, size)));
        return PageResult.of(total, toFollowUserDTOs(rows, UserFollow::getFollowingId));
    }

    private List<FollowUserDTO> toFollowUserDTOs(List<UserFollow> rows, Function<UserFollow, Long> entryUserId) {
        if (rows.isEmpty()) {
            return List.of();
        }
        List<Long> entryIds = rows.stream().map(entryUserId).toList();
        Map<Long, UserInfoDTO> users = batchUsersLenient(entryIds);
        UserContext.UserPrincipal viewer = UserContext.get();
        Set<Long> viewerFollowedIds = viewer == null ? Set.of() : viewerFollowingIds(viewer.id(), entryIds);

        List<FollowUserDTO> list = new ArrayList<>(rows.size());
        for (UserFollow row : rows) {
            Long entryId = entryUserId.apply(row);
            UserInfoDTO user = users.get(entryId);
            list.add(new FollowUserDTO(
                    entryId,
                    user == null ? null : user.getUsername(),
                    user == null ? null : user.getNickname(),
                    user == null ? null : user.getAvatarUrl(),
                    user == null ? null : user.getBio(),
                    viewerFollowedIds.contains(entryId),
                    row.getCreatedAt()));
        }
        return list;
    }

    /** 查看者对一组用户的关注关系子集（follower_id=viewerId and following_id in ...）。 */
    private Set<Long> viewerFollowingIds(long viewerId, Collection<Long> targetUserIds) {
        if (targetUserIds.isEmpty()) {
            return Set.of();
        }
        List<UserFollow> rows = userFollowMapper.selectList(new LambdaQueryWrapper<UserFollow>()
                .eq(UserFollow::getFollowerId, viewerId)
                .in(UserFollow::getFollowingId, targetUserIds)
                .select(UserFollow::getFollowingId));
        return rows.stream().map(UserFollow::getFollowingId).collect(Collectors.toSet());
    }

    @Override
    public AuthorStatsDTO authorStats(Long userId) {
        UserContext.UserPrincipal viewer = UserContext.get();
        long followerCount = userFollowMapper.selectCount(ofColumn(UserFollow::getFollowingId, userId));
        long followingCount = userFollowMapper.selectCount(ofColumn(UserFollow::getFollowerId, userId));
        boolean followed = viewer != null && userFollowMapper.selectCount(
                ofTwoColumns(UserFollow::getFollowerId, viewer.id(), UserFollow::getFollowingId, userId)) > 0;
        // 文章维度统计（articleCount/totalViews 等）归 article-service 与用户主页聚合，此处不重复提供
        return new AuthorStatsDTO(userId, null, null, null, null, null, followerCount, followingCount, followed);
    }

    // ------------------------------------------------------------ 举报

    @Override
    public ReportDTO createReport(ReportCreateRequest request) {
        UserContext.UserPrincipal user = UserContext.require();
        if (request == null || request.getTargetId() == null) {
            throw BizException.badRequest("targetId 不能为空");
        }
        String targetType = normalize(request.getTargetType(), TARGET_TYPES, "targetType 仅支持 ARTICLE/COMMENT/MESSAGE");
        String reasonType = normalize(request.getReasonType(), REASON_TYPES,
                "reasonType 仅支持 SPAM/ABUSE/ILLEGAL/PLAGIARISM/OTHER");
        String reasonDetail = truncate(request.getReasonDetail(), MAX_REASON_DETAIL_LENGTH);

        ContentReport report = new ContentReport();
        report.setReporterId(user.id());
        report.setTargetType(targetType);
        report.setTargetId(request.getTargetId());
        report.setReasonType(reasonType);
        report.setReasonDetail(reasonDetail);

        if (TARGET_TYPE_MESSAGE.equals(targetType)) {
            // MESSAGE 举报：事务内严格按 会话行 → 举报者成员行 → 目标消息行 → 当前读在途举报检查及插入
            if (dmConversationMapper == null || dmMemberMapper == null || dmMessageMapper == null) {
                throw new BizException(ErrorCode.SERVER_ERROR, "私信举报服务暂不可用");
            }
            ContentReport saved = runInTxIfAvailable(() -> {
                DmMessage pre = dmMessageMapper.selectById(request.getTargetId());
                if (pre == null || pre.getConversationId() == null) {
                    throw BizException.notFound("消息不存在");
                }
                dmConversationMapper.lockById(pre.getConversationId());
                DmMember member = dmMemberMapper.lockOneRow(pre.getConversationId(), user.id());
                if (member == null) {
                    throw BizException.notFound("消息不存在");
                }
                DmMessage msg = dmMessageMapper.lockById(request.getTargetId());
                if (msg == null || (msg.getSenderId() != user.id() && msg.getRecipientId() != user.id())) {
                    throw BizException.notFound("消息不存在");
                }
                if (msg.getId() <= (member.getClearedUpToId() == null ? 0L : member.getClearedUpToId())) {
                    // DM-G-020：本人已清除的消息拒绝新建举报，不通过举报接口重取已清除内容
                    throw BizException.notFound("消息不存在");
                }
                if (msg.getSenderId() == user.id()) {
                    // DM-G-002：禁止自举报
                    throw BizException.forbidden("不能举报自己发送的消息");
                }
                if (msg.getRecipientId() != user.id()) {
                    throw BizException.notFound("消息不存在");
                }
                report.setTargetAuthorId(msg.getSenderId());
                report.setTargetSnippet("IMAGE".equals(msg.getMsgType())
                        ? DmConversationStateSupport.IMAGE_SUMMARY
                        : truncate(msg.getTextBody(), MAX_SNIPPET_LENGTH));

                // 并发查重走当前读（FOR UPDATE）防 REPEATABLE READ 穿透（DM-G-008）
                checkNoInFlightReport(user.id(), targetType, request.getTargetId());

                report.setStatus(STATUS_PENDING);
                report.setCreatedAt(LocalDateTime.now());
                contentReportMapper.insert(report);
                return report;
            });
            // 普通用户创建响应必须隐去 MESSAGE 的 targetSnippet（DM-G-017）
            return toReportDTO(saved, batchUsersLenient(List.of(user.id(), saved.getTargetAuthorId())), false);
        }

        // ARTICLE / COMMENT：锁外先完成远程 Feign 快照校验，再在事务内做查重与插入
        fillTargetSnapshot(report, targetType, request.getTargetId());
        ContentReport saved = runInTxIfAvailable(() -> {
            // P1-10：与 MESSAGE 举报一致，走 FOR UPDATE 当前读查重，PENDING 与 PROCESSING 期间均拦截重复举报
            checkNoInFlightReport(user.id(), targetType, request.getTargetId());
            report.setStatus(STATUS_PENDING);
            report.setCreatedAt(LocalDateTime.now());
            contentReportMapper.insert(report);
            return report;
        });
        return toReportDTO(saved, batchUsersLenient(List.of(user.id(), saved.getTargetAuthorId())), false);
    }

    /** 当前读检查是否存在在途举报（PENDING/PROCESSING），存在抛 40901。 */
    private void checkNoInFlightReport(long reporterId, String targetType, long targetId) {
        List<Long> inFlight = contentReportMapper.lockInFlightReportIds(reporterId, targetType, targetId);
        if (inFlight != null && !inFlight.isEmpty()) {
            throw BizException.conflict("该内容已有待处理的举报，请耐心等待处理结果");
        }
    }

    /** 校验举报目标存在并快照作者与摘要；目标不存在或状态不可举报抛 40401（P1-5）。 */
    private void fillTargetSnapshot(ContentReport report, String targetType, Long targetId) {
        if (TARGET_TYPE_ARTICLE.equals(targetType)) {
            ArticleIndexDTO article = loadArticleRequired(targetId);
            requirePublishedArticle(article, "文章不存在");
            report.setTargetAuthorId(article.getAuthorId());
            report.setTargetSnippet(truncate(article.getTitle(), MAX_SNIPPET_LENGTH));
        } else {
            CommentMetaDTO comment = loadCommentRequired(targetId);
            // 仅可举报已过审评论（防通过举报接口探测被驳回/待审评论的存在性）
            if (!"APPROVED".equalsIgnoreCase(comment.getStatus())) {
                throw BizException.notFound("评论不存在");
            }
            report.setTargetAuthorId(comment.getUserId());
            report.setTargetSnippet(truncate(comment.getContentSnippet(), MAX_SNIPPET_LENGTH));
        }
    }

    /** P1-5：非 PUBLISHED 文章按 40401 拦截写入互动，防存在性探测。 */
    private static void requirePublishedArticle(ArticleIndexDTO article, String message) {
        if (!"PUBLISHED".equalsIgnoreCase(article.getStatus())) {
            throw BizException.notFound(message);
        }
    }

    @Override
    public PageResult<ReportDTO> adminReports(int page, int size, String status, String targetType) {
        UserContext.requireAdmin();
        String statusFilter = status == null || status.isBlank()
                ? null
                : normalize(status, REPORT_STATUSES, "status 仅支持 PENDING/PROCESSING/RESOLVED/DISMISSED");
        String targetTypeFilter = targetType == null || targetType.isBlank()
                ? null
                : normalize(targetType, TARGET_TYPES, "targetType 仅支持 ARTICLE/COMMENT/MESSAGE");

        LambdaQueryWrapper<ContentReport> countWrapper = new LambdaQueryWrapper<>();
        LambdaQueryWrapper<ContentReport> listWrapper = new LambdaQueryWrapper<>();
        if (statusFilter != null) {
            countWrapper.eq(ContentReport::getStatus, statusFilter);
            listWrapper.eq(ContentReport::getStatus, statusFilter);
        }
        if (targetTypeFilter != null) {
            countWrapper.eq(ContentReport::getTargetType, targetTypeFilter);
            listWrapper.eq(ContentReport::getTargetType, targetTypeFilter);
        }
        long total = contentReportMapper.selectCount(countWrapper);
        List<ContentReport> rows = contentReportMapper.selectList(listWrapper
                .orderByDesc(ContentReport::getCreatedAt)
                .orderByDesc(ContentReport::getId)
                .last(pageClause(page, size)));
        return PageResult.of(total, toReportDTOs(rows));
    }

    @Override
    public ReportDTO adminReport(Long id) {
        UserContext.requireAdmin();
        ContentReport report = requireReport(id);
        return toReportDTO(report, batchUsersLenient(List.of(report.getReporterId(), report.getTargetAuthorId())));
    }

    @Override
    public ReportDTO claimReport(Long id, String claimToken) {
        UserContext.UserPrincipal admin = UserContext.requireAdmin();
        ContentReport report = requireReport(id);
        String token = (claimToken == null || claimToken.isBlank())
                ? java.util.UUID.randomUUID().toString() : claimToken.trim();
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime staleBefore = now.minusSeconds(CLAIM_LEASE_SECONDS);
        // B1：原子抢占 PENDING 或超时租约 PROCESSING → PROCESSING，并写入唯一抢占令牌与时间
        int updated = contentReportMapper.update(null, new LambdaUpdateWrapper<ContentReport>()
                .eq(ContentReport::getId, id)
                .and(w -> w.eq(ContentReport::getStatus, STATUS_PENDING)
                        .or(stale -> stale.eq(ContentReport::getStatus, STATUS_PROCESSING)
                                .and(ts -> ts.isNull(ContentReport::getClaimedAt)
                                        .or().lt(ContentReport::getClaimedAt, staleBefore))))
                .set(ContentReport::getStatus, STATUS_PROCESSING)
                .set(ContentReport::getClaimToken, token)
                .set(ContentReport::getClaimedAt, now)
                .set(ContentReport::getHandlerId, admin.id())
                .set(ContentReport::getUpdatedAt, now));
        if (updated == 0) {
            throw BizException.conflict("该举报已被其他管理员抢占或已处置，请刷新后查看");
        }
        report.setStatus(STATUS_PROCESSING);
        report.setClaimToken(token);
        report.setClaimedAt(now);
        report.setHandlerId(admin.id());
        report.setUpdatedAt(now);
        return toReportDTO(report, batchUsersLenient(List.of(report.getReporterId(), report.getTargetAuthorId())));
    }

    @Override
    public void releaseReport(Long id, String claimToken) {
        UserContext.requireAdmin();
        LambdaUpdateWrapper<ContentReport> wrapper = new LambdaUpdateWrapper<ContentReport>()
                .eq(ContentReport::getId, id)
                .eq(ContentReport::getStatus, STATUS_PROCESSING);
        // 携带令牌时严格校验匹配，阻止迟到释放请求误释新抢占者的租约；未带令牌允许管理员手工恢复滞留单
        if (claimToken != null && !claimToken.isBlank()) {
            wrapper.eq(ContentReport::getClaimToken, claimToken.trim());
        }
        wrapper.set(ContentReport::getStatus, STATUS_PENDING)
                .set(ContentReport::getClaimToken, null)
                .set(ContentReport::getClaimedAt, null)
                .set(ContentReport::getHandlerId, null)
                .set(ContentReport::getUpdatedAt, LocalDateTime.now());
        contentReportMapper.update(null, wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ReportDTO handleReport(Long id, ReportHandleRequest request) {
        UserContext.UserPrincipal admin = UserContext.requireAdmin();
        ContentReport report = requireReport(id);
        if (request == null || request.getStatus() == null || request.getStatus().isBlank()) {
            throw BizException.badRequest("status 仅支持 RESOLVED/DISMISSED");
        }
        String status = normalize(request.getStatus(), HANDLE_STATUSES, "status 仅支持 RESOLVED/DISMISSED");
        // DM v1.0 §5.2：MESSAGE 举报仅允许 DISMISS/BAN_USER/NONE，其余动作在产生任何副作用前拒绝（40001）
        if (TARGET_TYPE_MESSAGE.equalsIgnoreCase(report.getTargetType())) {
            String action = request.getHandleAction();
            if (action != null && !action.isBlank()) {
                String normalizedAction = action.trim().toUpperCase();
                if (!MESSAGE_ALLOWED_HANDLE_ACTIONS.contains(normalizedAction)) {
                    throw BizException.badRequest("私信举报仅支持 DISMISS/BAN_USER/NONE 处置动作");
                }
            }
        }
        LocalDateTime now = LocalDateTime.now();

        // B1：携带 claimToken 时严格要求 PROCESSING + 令牌匹配（杜绝迟到结单与串单）；
        //     直调无 claimToken 时仅允许从 PENDING 迁移，绝不干扰进行中的 PROCESSING 也不覆写终态
        LambdaUpdateWrapper<ContentReport> update = new LambdaUpdateWrapper<ContentReport>()
                .eq(ContentReport::getId, id);
        if (request.getClaimToken() != null && !request.getClaimToken().isBlank()) {
            update.eq(ContentReport::getStatus, STATUS_PROCESSING)
                    .eq(ContentReport::getClaimToken, request.getClaimToken().trim());
        } else {
            update.eq(ContentReport::getStatus, STATUS_PENDING);
        }
        int updated = contentReportMapper.update(null, update
                .set(ContentReport::getStatus, status)
                .set(ContentReport::getClaimToken, null)
                .set(ContentReport::getClaimedAt, null)
                .set(ContentReport::getHandleAction, request.getHandleAction())
                .set(ContentReport::getHandleNote, request.getHandleNote())
                .set(ContentReport::getHandlerId, admin.id())
                .set(ContentReport::getHandledAt, now)
                .set(ContentReport::getUpdatedAt, now));
        if (updated == 0) {
            throw BizException.conflict("该举报已被其他管理员处理或抢占令牌已失效，请刷新后查看");
        }

        report.setStatus(status);
        report.setClaimToken(null);
        report.setClaimedAt(null);
        report.setHandleAction(request.getHandleAction());
        report.setHandleNote(request.getHandleNote());
        report.setHandlerId(admin.id());
        report.setHandledAt(now);

        publishHandledAfterCommit(new ReportEvent(report.getId(), report.getReporterId(),
                report.getTargetType(), report.getTargetId(), status,
                report.getHandleAction(), report.getHandleNote(), now));
        return toReportDTO(report, batchUsersLenient(List.of(report.getReporterId(), report.getTargetAuthorId())), true);
    }

    private List<ReportDTO> toReportDTOs(List<ContentReport> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Set<Long> userIds = new LinkedHashSet<>();
        rows.forEach(r -> {
            userIds.add(r.getReporterId());
            if (r.getTargetAuthorId() != null) {
                userIds.add(r.getTargetAuthorId());
            }
        });
        Map<Long, UserInfoDTO> users = batchUsersLenient(userIds);
        return rows.stream().map(r -> toReportDTO(r, users, true)).toList();
    }

    private ReportDTO toReportDTO(ContentReport report, Map<Long, UserInfoDTO> users) {
        return toReportDTO(report, users, true);
    }

    /** 构造举报 DTO：管理端保留 MESSAGE 快照，普通端隐去 MESSAGE 的 targetSnippet（DM-G-017）。 */
    private ReportDTO toReportDTO(ContentReport report, Map<Long, UserInfoDTO> users, boolean includeMessageSnippet) {
        ReportDTO dto = new ReportDTO();
        dto.setId(report.getId());
        dto.setReporterId(report.getReporterId());
        dto.setTargetType(report.getTargetType());
        dto.setTargetId(report.getTargetId());
        if ("ARTICLE".equalsIgnoreCase(report.getTargetType())) {
            dto.setTargetTitle(report.getTargetSnippet());
        }
        if (TARGET_TYPE_MESSAGE.equalsIgnoreCase(report.getTargetType()) && !includeMessageSnippet) {
            dto.setTargetSnippet(null);
        } else {
            dto.setTargetSnippet(report.getTargetSnippet());
        }
        dto.setTargetAuthorId(report.getTargetAuthorId());
        dto.setReasonType(report.getReasonType());
        dto.setReasonDetail(report.getReasonDetail());
        dto.setStatus(report.getStatus());
        dto.setClaimedAt(report.getClaimedAt());
        dto.setHandleAction(report.getHandleAction());
        dto.setHandleNote(report.getHandleNote());
        dto.setHandlerId(report.getHandlerId());
        dto.setHandledAt(report.getHandledAt());
        dto.setCreatedAt(report.getCreatedAt());
        UserInfoDTO reporter = users.get(report.getReporterId());
        if (reporter != null) {
            dto.setReporterName(displayName(reporter));
        }
        UserInfoDTO targetAuthor = report.getTargetAuthorId() == null ? null : users.get(report.getTargetAuthorId());
        if (targetAuthor != null) {
            dto.setTargetAuthorName(displayName(targetAuthor));
        }
        return dto;
    }

    private static String displayName(UserInfoDTO user) {
        if (user.getNickname() != null && !user.getNickname().isBlank()) {
            return user.getNickname();
        }
        return user.getUsername();
    }

    // ------------------------------------------------------------ 内部 Feign

    @Override
    public List<Long> followingIds(Long userId) {
        return userFollowMapper.selectList(ofColumn(UserFollow::getFollowerId, userId)
                        .select(UserFollow::getFollowingId))
                .stream().map(UserFollow::getFollowingId).toList();
    }

    @Override
    public List<Long> followerIds(Long userId) {
        return userFollowMapper.selectList(ofColumn(UserFollow::getFollowingId, userId)
                        .select(UserFollow::getFollowerId))
                .stream().map(UserFollow::getFollowerId).toList();
    }

    @Override
    public Map<Long, InteractionStatusDTO> batchArticleStatus(Long viewerId, List<Long> articleIds) {
        List<Long> ids = distinct(articleIds);
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, Long> likeCounts = articleCounts(ids);
        Map<Long, Long> favoriteCounts = favoriteCounts(ids);
        Set<Long> likedSet = viewerId == null
                ? Set.of()
                : viewerLikedArticleIds(viewerId, ids);
        Set<Long> favoritedSet = viewerId == null
                ? Set.of()
                : viewerFavoritedArticleIds(viewerId, ids);

        Map<Long, InteractionStatusDTO> result = new LinkedHashMap<>(ids.size() * 2);
        for (Long articleId : ids) {
            result.put(articleId, new InteractionStatusDTO(
                    likedSet.contains(articleId),
                    favoritedSet.contains(articleId),
                    likeCounts.getOrDefault(articleId, 0L),
                    favoriteCounts.getOrDefault(articleId, 0L)));
        }
        return result;
    }

    @Override
    public Map<Long, AuthorStatsDTO> batchAuthorStats(Long viewerId, List<Long> authorIds) {
        List<Long> ids = distinct(authorIds);
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, Long> followerCounts = groupedCounts("following_id", ids,
                wrapper -> userFollowMapper.selectMaps(wrapper));
        Map<Long, Long> followingCounts = groupedCounts("follower_id", ids,
                wrapper -> userFollowMapper.selectMaps(wrapper));
        Set<Long> followedSet = viewerId == null
                ? Set.of()
                : userFollowMapper.selectList(new LambdaQueryWrapper<UserFollow>()
                        .eq(UserFollow::getFollowerId, viewerId)
                        .in(UserFollow::getFollowingId, ids)
                        .select(UserFollow::getFollowingId))
                .stream().map(UserFollow::getFollowingId).collect(Collectors.toSet());

        Map<Long, AuthorStatsDTO> result = new LinkedHashMap<>(ids.size() * 2);
        for (Long authorId : ids) {
            // 文章维度统计归 article-service，此处仅提供关注域数据
            result.put(authorId, new AuthorStatsDTO(authorId, null, null, null, null, null,
                    followerCounts.getOrDefault(authorId, 0L),
                    followingCounts.getOrDefault(authorId, 0L),
                    followedSet.contains(authorId)));
        }
        return result;
    }

    @Override
    public InteractionPlatformStatsDTO platformStats() {
        long totalLikes = articleLikeMapper.selectCount(null);
        long totalFavorites = articleFavoriteMapper.selectCount(null);
        long totalFollows = userFollowMapper.selectCount(null);
        long pendingReports = contentReportMapper.selectCount(
                new LambdaQueryWrapper<ContentReport>().eq(ContentReport::getStatus, STATUS_PENDING));
        return new InteractionPlatformStatsDTO(totalLikes, totalFavorites, totalFollows, pendingReports);
    }

    // ------------------------------------------------------------ helpers

    /** 执行插入并把唯一键冲突视为已存在（幂等）：返回是否真正新插入。 */
    private boolean insertIdempotent(Runnable insert) {
        try {
            insert.run();
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    private <T> LambdaQueryWrapper<T> ofColumn(com.baomidou.mybatisplus.core.toolkit.support.SFunction<T, ?> column,
                                               Object value) {
        return new LambdaQueryWrapper<T>().eq(column, value);
    }

    private <T> LambdaQueryWrapper<T> ofTwoColumns(
            com.baomidou.mybatisplus.core.toolkit.support.SFunction<T, ?> firstColumn, Object firstValue,
            com.baomidou.mybatisplus.core.toolkit.support.SFunction<T, ?> secondColumn, Object secondValue) {
        return new LambdaQueryWrapper<T>().eq(firstColumn, firstValue).eq(secondColumn, secondValue);
    }

    private static String pageClause(int page, int size) {
        int pageNo = Math.max(1, page);
        int pageSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        return "LIMIT " + pageSize + " OFFSET " + (long) (pageNo - 1) * pageSize;
    }

    private Map<Long, Long> articleCounts(Collection<Long> articleIds) {
        QueryWrapper<ArticleLike> wrapper = new QueryWrapper<>();
        wrapper.select("article_id", "COUNT(*) AS cnt")
                .in("article_id", articleIds)
                .groupBy("article_id");
        return extractCounts(articleLikeMapper.selectMaps(wrapper));
    }

    private Map<Long, Long> favoriteCounts(Collection<Long> articleIds) {
        QueryWrapper<ArticleFavorite> wrapper = new QueryWrapper<>();
        wrapper.select("article_id", "COUNT(*) AS cnt")
                .in("article_id", articleIds)
                .groupBy("article_id");
        return extractCounts(articleFavoriteMapper.selectMaps(wrapper));
    }

    private Set<Long> viewerLikedArticleIds(long viewerId, Collection<Long> articleIds) {
        return articleLikeMapper.selectList(new LambdaQueryWrapper<ArticleLike>()
                        .eq(ArticleLike::getUserId, viewerId)
                        .in(ArticleLike::getArticleId, articleIds)
                        .select(ArticleLike::getArticleId))
                .stream().map(ArticleLike::getArticleId).collect(Collectors.toSet());
    }

    private Set<Long> viewerFavoritedArticleIds(long viewerId, Collection<Long> articleIds) {
        return articleFavoriteMapper.selectList(new LambdaQueryWrapper<ArticleFavorite>()
                        .eq(ArticleFavorite::getUserId, viewerId)
                        .in(ArticleFavorite::getArticleId, articleIds)
                        .select(ArticleFavorite::getArticleId))
                .stream().map(ArticleFavorite::getArticleId).collect(Collectors.toSet());
    }

    /** 按组列分组计数 user_follow：groupColumn 即被统计的用户列（following_id→粉丝数，follower_id→关注数）。 */
    private Map<Long, Long> groupedCounts(String groupColumn, Collection<Long> ids,
                                          Function<QueryWrapper<UserFollow>, List<Map<String, Object>>> query) {
        QueryWrapper<UserFollow> wrapper = new QueryWrapper<>();
        wrapper.select(groupColumn, "COUNT(*) AS cnt")
                .in(groupColumn, ids)
                .groupBy(groupColumn);
        return extractCounts(query.apply(wrapper));
    }

    /** 驱动返回的列名大小写不定，按列名不区分大小写解析（与 comment-service 统计口径一致）。 */
    private static Map<Long, Long> extractCounts(List<Map<String, Object>> rows) {
        Map<Long, Long> counts = new LinkedHashMap<>();
        if (rows == null) {
            return counts;
        }
        for (Map<String, Object> row : rows) {
            Long id = null;
            long cnt = 0L;
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                String key = entry.getKey() == null ? "" : entry.getKey().toLowerCase();
                if ("cnt".equals(key) && entry.getValue() instanceof Number n) {
                    cnt = n.longValue();
                } else if (entry.getValue() instanceof Number n) {
                    id = n.longValue();
                }
            }
            if (id != null) {
                counts.put(id, cnt);
            }
        }
        return counts;
    }

    /** 文章必须存在（契约 40401）；article-service 不可用无法确认存在性，同样按 40401 失败。 */
    private ArticleIndexDTO loadArticleRequired(Long articleId) {
        Result<ArticleIndexDTO> resp;
        try {
            resp = articleInternalClient.getById(articleId);
        } catch (Exception e) {
            throw BizException.notFound("文章不存在");
        }
        if (resp == null || resp.getCode() != Result.OK || resp.getData() == null) {
            throw BizException.notFound("文章不存在");
        }
        return resp.getData();
    }

    /** 取消点赞/取消收藏场景的文章标题（事件展示用）：失败降级 null，不阻断动作。 */
    private String lenientArticleTitle(Long articleId) {
        try {
            Result<ArticleIndexDTO> resp = articleInternalClient.getById(articleId);
            if (resp != null && resp.getCode() == Result.OK && resp.getData() != null) {
                return resp.getData().getTitle();
            }
        } catch (Exception ignored) {
            // 降级
        }
        return null;
    }

    /** 评论必须存在（契约 40401）；comment-service 不可用同样按 40401 失败。 */
    private CommentMetaDTO loadCommentRequired(Long commentId) {
        Result<CommentMetaDTO> resp;
        try {
            resp = commentInternalClient.getById(commentId);
        } catch (Exception e) {
            throw BizException.notFound("评论不存在");
        }
        if (resp == null || resp.getCode() != Result.OK || resp.getData() == null) {
            throw BizException.notFound("评论不存在");
        }
        return resp.getData();
    }

    /** 批量取用户资料：失败/缺失降级为空 Map（资料字段为 null），绝不 500。 */
    private Map<Long, UserInfoDTO> batchUsersLenient(Collection<Long> userIds) {
        List<Long> ids = userIds == null ? List.of() : userIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        try {
            Result<Map<Long, UserInfoDTO>> resp = userClient.batchGetByIds(ids);
            if (resp != null && resp.getCode() == Result.OK && resp.getData() != null) {
                return resp.getData();
            }
        } catch (Exception e) {
            log.warn("批量补齐用户资料失败（降级为空）: {}", e.getMessage());
        }
        return Map.of();
    }

    private ContentReport requireReport(Long id) {
        ContentReport report = contentReportMapper.selectById(id);
        if (report == null) {
            throw BizException.notFound("举报记录不存在");
        }
        return report;
    }

    private String normalize(String raw, Set<String> allowed, String message) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, message);
        }
        String normalized = raw.trim().toUpperCase();
        if (!allowed.contains(normalized)) {
            throw new BizException(ErrorCode.BAD_REQUEST, message);
        }
        return normalized;
    }

    /** 按 Unicode code point 安全截断，避免截断 emoji 代理对（DM-G-011）。 */
    private static String truncate(String value, int maxCodePoints) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        int count = trimmed.codePointCount(0, trimmed.length());
        if (count <= maxCodePoints) {
            return trimmed;
        }
        return trimmed.substring(0, trimmed.offsetByCodePoints(0, maxCodePoints));
    }

    private <T> T runInTxWithDeadlockRetry(java.util.function.Supplier<T> work) {
        RuntimeException last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                return runInTxIfAvailable(work);
            } catch (org.springframework.dao.DeadlockLoserDataAccessException
                     | org.springframework.dao.CannotAcquireLockException e) {
                last = e;
                log.warn("follow 事务锁竞争重试 attempt={}/3", attempt);
            }
        }
        throw last == null ? new BizException(ErrorCode.SERVER_ERROR, "系统繁忙，请稍后重试") : last;
    }

    private <T> T runInTxIfAvailable(java.util.function.Supplier<T> work) {
        if (transactionManager == null) {
            return work.get();
        }
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        return tx.execute(status -> work.get());
    }

    private void publishEventAfterCommit(InteractionEvent event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        eventPublisher.publish(event);
                    } catch (Exception e) {
                        log.error("互动事件 afterCommit 发布失败: {}", e.getMessage());
                    }
                }
            });
        } else {
            eventPublisher.publish(event);
        }
    }

    private void publishHandledAfterCommit(ReportEvent event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        eventPublisher.publishHandled(event);
                    } catch (Exception e) {
                        log.error("举报处理事件 afterCommit 发布失败: {}", e.getMessage());
                    }
                }
            });
        } else {
            eventPublisher.publishHandled(event);
        }
    }

    private static long authorIdOf(ArticleIndexDTO article) {
        return article.getAuthorId() == null ? 0L : article.getAuthorId();
    }

    private static List<Long> distinct(List<Long> ids) {
        return ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().toList();
    }
}
