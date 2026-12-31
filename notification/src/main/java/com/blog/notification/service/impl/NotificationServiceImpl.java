package com.blog.notification.service.impl;

import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.ArticleIndexDTO;
import com.blog.contract.event.ArticleEvent;
import com.blog.contract.event.CommentEvent;
import com.blog.contract.event.InteractionEvent;
import com.blog.contract.event.ReportEvent;
import com.blog.contract.feign.ArticleInternalClient;
import com.blog.contract.feign.InteractionInternalClient;
import com.blog.notification.dto.NotificationDTO;
import com.blog.notification.entity.Notification;
import com.blog.notification.mapper.NotificationMapper;
import com.blog.notification.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 站内信服务实现（契约 v2.0）。
 *
 * <p>REST 侧身份由 common-core 的 UserContextFilter 从网关 X-User-* 头填充，缺失即 40101。
 * MQ 侧消费规则（routing key 绑定见 RabbitConfig）：</p>
 * <ul>
 *   <li>comment.created：通知文章作者（COMMENT，排除评论者本人）与被回复人（REPLY，
 *       排除评论者本人且 replyToUserId==articleAuthorId 时去重）；作者 id 优先取事件
 *       articleAuthorId，缺失回退 Feign 查询，保证不信任过期数据的同时兼容旧消息</li>
 *   <li>article.published：粉丝列表取 {@link InteractionInternalClient#listFollowerIds}
 *       （失败抛异常触发重试 → 死信，空列表正常跳过），排除作者本人</li>
 *   <li>article.takedown：向作者发 TAKEDOWN 通知，内容附下架原因</li>
 *   <li>interaction.liked/favorited/followed：通知 targetUserId，排除本人</li>
 *   <li>report.handled：向举报人发 REPORT_RESULT 通知</li>
 *   <li>幂等：senderId 非空按 (userId, type, refId, senderId) 四元组去重，
 *       senderId 为 NULL 按 (userId, type, refId) 三元组去重</li>
 *   <li>Feign 网络故障或下游返回非 0 失败信封（除 40401 文章不存在外）向上抛出 → 容器重试 3 次
 *       后进死信（不静默丢通知）；40401 文章不存在或粉丝列表为空正常结束</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationServiceImpl implements NotificationService {

    /** 契约 v2.0 §3.5 category → type 集合映射（不可变）。 */
    private static final Map<String, List<String>> CATEGORY_TYPES = Map.of(
            "COMMENT", List.of(Notification.TYPE_COMMENT, Notification.TYPE_REPLY),
            "INTERACTION", List.of(Notification.TYPE_LIKE, Notification.TYPE_FAVORITE),
            "FOLLOW", List.of(Notification.TYPE_FOLLOW),
            "SYSTEM", List.of(Notification.TYPE_ARTICLE, Notification.TYPE_TAKEDOWN,
                    Notification.TYPE_REPORT_RESULT, Notification.TYPE_SYSTEM));

    /** title 列宽（notification.title VARCHAR(255)），超长截断保留尾部省略号（P0-2）。 */
    static final int MAX_TITLE_LENGTH = 255;
    /** content 列宽（notification.content VARCHAR(1000)），超长安全截断。 */
    static final int MAX_CONTENT_LENGTH = 1000;
    private static final String ELLIPSIS = "…";

    private final NotificationMapper notificationMapper;
    private final ArticleInternalClient articleInternalClient;
    private final InteractionInternalClient interactionInternalClient;

    // ---------- REST（[AUTH]） ----------

    @Override
    public PageResult<NotificationDTO> list(int page, int size, String category) {
        UserContext.UserPrincipal user = UserContext.require();
        int p = Math.max(page, 1);
        int s = size < 1 ? 10 : Math.min(size, 100);
        List<String> types = categoryTypes(category);
        long total = notificationMapper.countByUser(user.id(), types);
        List<Notification> rows = notificationMapper.selectPageByUser((long) (p - 1) * s, s, user.id(), types);
        return PageResult.of(total, rows.stream().map(NotificationServiceImpl::toDTO).toList());
    }

    @Override
    public List<String> categoryTypes(String category) {
        if (category == null || category.isBlank() || "ALL".equalsIgnoreCase(category)) {
            return null;
        }
        List<String> types = CATEGORY_TYPES.get(category);
        if (types == null) {
            throw BizException.badRequest("非法的通知分类 category: " + category);
        }
        return types;
    }

    @Override
    public long unreadCount() {
        UserContext.UserPrincipal user = UserContext.require();
        return notificationMapper.countUnread(user.id());
    }

    @Override
    public void markRead(long id) {
        UserContext.UserPrincipal user = UserContext.require();
        Notification notification = notificationMapper.selectById(id);
        if (notification == null) {
            throw BizException.notFound("通知不存在");
        }
        if (!notification.getUserId().equals(user.id())) {
            throw BizException.forbidden("无权操作他人的通知");
        }
        notificationMapper.markRead(id, user.id());
    }

    @Override
    public void markAllRead() {
        UserContext.UserPrincipal user = UserContext.require();
        notificationMapper.markAllRead(user.id());
    }

    // ---------- MQ：comment.created ----------

    @Override
    public void onCommentCreated(CommentEvent event) {
        if (event == null || event.getCommentId() == null || event.getArticleId() == null
                || event.getUserId() == null) {
            log.warn("非法评论事件（缺少 commentId/articleId/userId），丢弃: {}", event);
            return;
        }
        Long eventAuthorId = event.getArticleAuthorId();
        Long authorId = eventAuthorId != null ? eventAuthorId : resolveArticleAuthorId(event);
        if (authorId == null) {
            log.warn("评论事件对应文章不存在或缺少 authorId，跳过通知 articleId={} commentId={}",
                    event.getArticleId(), event.getCommentId());
            return;
        }
        String commentator = displayName(event.getUsername());
        String articleTitle = articleTitleOf(event);
        if (!authorId.equals(event.getUserId())) {
            saveIfAbsent(authorId, Notification.TYPE_COMMENT, Notification.REF_COMMENT, event.getCommentId(),
                    event.getUserId(),
                    commentator + " 评论了你的文章《" + articleTitle + "》",
                    event.getContentSnippet());
        } else {
            log.info("评论者即文章作者（自我评论），跳过 COMMENT 通知 commentId={} authorId={}",
                    event.getCommentId(), authorId);
        }
        // 被回复人通知：排除评论者本人；被回复人恰为文章作者时只保留 COMMENT 一条，不重复发
        Long replyToUserId = event.getReplyToUserId();
        if (replyToUserId != null && !replyToUserId.equals(event.getUserId()) && !replyToUserId.equals(authorId)) {
            saveIfAbsent(replyToUserId, Notification.TYPE_REPLY, Notification.REF_COMMENT, event.getCommentId(),
                    event.getUserId(),
                    commentator + " 回复了你在《" + articleTitle + "》中的评论",
                    event.getContentSnippet());
        }
    }

    // ---------- MQ：article.published ----------

    @Override
    public void onArticlePublished(ArticleEvent event) {
        if (event == null || event.getId() == null) {
            log.warn("非法文章事件（缺少 id），丢弃: {}", event);
            return;
        }
        if (event.getAuthorId() == null) {
            log.warn("文章事件缺少 authorId，无法查询粉丝列表，跳过通知 articleId={}", event.getId());
            return;
        }
        List<Long> followerIds = fetchFollowerIds(event.getAuthorId(), event.getId());
        if (followerIds.isEmpty()) {
            log.info("作者 {} 无粉丝，跳过文章发布通知 articleId={}", event.getAuthorId(), event.getId());
            return;
        }
        String authorName = event.getAuthorNickname() != null && !event.getAuthorNickname().isBlank()
                ? event.getAuthorNickname()
                : displayName(event.getAuthorName());
        String title = authorName + " 发布了新文章：《" + (event.getTitle() == null ? "" : event.getTitle()) + "》";
        for (Long followerId : followerIds) {
            // 排除文章作者本人（粉丝列表理论不含作者，防御性跳过）
            if (event.getAuthorId().equals(followerId)) {
                continue;
            }
            saveIfAbsent(followerId, Notification.TYPE_ARTICLE, Notification.REF_ARTICLE, event.getId(),
                    event.getAuthorId(), title, event.getSummary());
        }
    }

    // ---------- MQ：article.takedown ----------

    @Override
    public void onArticleTakedown(ArticleEvent event) {
        if (event == null || event.getId() == null || event.getAuthorId() == null) {
            log.warn("非法下架事件（缺少 id/authorId），丢弃: {}", event);
            return;
        }
        String title = "你的文章《" + (event.getTitle() == null ? "" : event.getTitle()) + "》因违规被下架";
        String reason = event.getReason() == null || event.getReason().isBlank()
                ? "内容违反社区规范" : event.getReason();
        // P1-14：eventId 非空时按 (userId, eventId) 二级幂等——同一文章二次下架携带新 eventId
        // 必写入新通知，同 eventId 消息重放仍幂等跳过；eventId 为空（旧消息）保留三元组兼容
        saveIfAbsent(event.getAuthorId(), Notification.TYPE_TAKEDOWN, Notification.REF_ARTICLE, event.getId(),
                null, title, "下架原因：" + reason, event.getEventId());
    }

    // ---------- MQ：interaction.liked / interaction.favorited / interaction.followed ----------

    @Override
    public void onInteraction(InteractionEvent event) {
        if (event == null || event.getAction() == null) {
            log.warn("非法互动事件（缺少 action），丢弃: {}", event);
            return;
        }
        switch (event.getAction()) {
            case LIKED -> saveInteractionNotice(event, Notification.TYPE_LIKE, Notification.REF_ARTICLE,
                    "赞了你的文章", true);
            case FAVORITED -> saveInteractionNotice(event, Notification.TYPE_FAVORITE, Notification.REF_ARTICLE,
                    "收藏了你的文章", true);
            case FOLLOWED -> saveInteractionNotice(event, Notification.TYPE_FOLLOW, Notification.REF_USER,
                    "关注了你", false);
            default -> log.debug("互动事件 {} 不产生通知，忽略", event.getAction());
        }
    }

    private void saveInteractionNotice(InteractionEvent event, String type, String refType,
                                       String verb, boolean needArticle) {
        if (event.getTargetUserId() == null || event.getActorId() == null
                || (needArticle && event.getArticleId() == null)) {
            log.warn("非法互动事件（缺少 targetUserId/actorId/articleId），丢弃: {}", event);
            return;
        }
        if (event.getActorId().equals(event.getTargetUserId())) {
            log.info("互动者即目标本人（{}），跳过通知 actorId={} targetUserId={}",
                    event.getAction(), event.getActorId(), event.getTargetUserId());
            return;
        }
        String actor = displayName(event.getActorName());
        String title = actor + " " + verb
                + (needArticle ? "《" + (event.getArticleTitle() == null ? "" : event.getArticleTitle()) + "》" : "");
        // 点赞/收藏 refId=articleId（refType=ARTICLE）；关注 refId=actorId（refType=USER，被关注者可跳转主页）
        Long refId = needArticle ? event.getArticleId() : event.getActorId();
        saveIfAbsent(event.getTargetUserId(), type, refType, refId, event.getActorId(),
                title, null);
    }

    // ---------- MQ：report.handled ----------

    @Override
    public void onReportHandled(ReportEvent event) {
        if (event == null || event.getReportId() == null || event.getReporterId() == null) {
            log.warn("非法举报处理事件（缺少 reportId/reporterId），丢弃: {}", event);
            return;
        }
        String status = event.getStatus() == null || event.getStatus().isBlank()
                ? "已处理" : event.getStatus();
        String note = event.getHandleNote() == null || event.getHandleNote().isBlank()
                ? "" : "，管理员备注：" + event.getHandleNote();
        saveIfAbsent(event.getReporterId(), Notification.TYPE_REPORT_RESULT, Notification.REF_REPORT,
                event.getReportId(), null,
                "你的举报已处理完成", "处理结果：" + status + note);
    }

    // ---------- 内部方法 ----------

    /**
     * 查询文章详情（事件缺 articleAuthorId 时的兜底）：
     * <ul>
     *   <li>明确不存在（40401 或 code=0 且 data=null）：返回 null，由调用方告警并丢弃（重试无意义）</li>
     *   <li>网络故障或下游返回其他非 0 失败信封（如 50001）：抛出 IllegalStateException，交容器重试 3 次后进死信</li>
     * </ul>
     */
    private Long resolveArticleAuthorId(CommentEvent event) {
        Result<ArticleIndexDTO> resp;
        try {
            resp = articleInternalClient.getById(event.getArticleId());
        } catch (Exception e) {
            throw new IllegalStateException("查询文章详情失败 articleId=" + event.getArticleId(), e);
        }
        if (resp == null) {
            throw new IllegalStateException("查询文章详情返回空信封 articleId=" + event.getArticleId());
        }
        if (resp.getCode() == ErrorCode.NOT_FOUND) {
            return null;
        }
        if (resp.getCode() != Result.OK) {
            throw new IllegalStateException("查询文章详情下游返回错误 code=" + resp.getCode()
                    + " msg=" + resp.getMessage() + " articleId=" + event.getArticleId());
        }
        if (resp.getData() == null || resp.getData().getAuthorId() == null) {
            // code=0 但文章不存在或缺 authorId：重试无意义，返回 null 由调用方告警丢弃
            return null;
        }
        return resp.getData().getAuthorId();
    }

    /**
     * 查询作者粉丝 id 列表（契约 v2.0：article.published 通知粉丝）：
     * <ul>
     *   <li>网络故障、空信封或非 0 失败信封：抛出 IllegalStateException 触发重试 → 死信（不静默丢通知）</li>
     *   <li>code=0 但 data 为 null 或空列表：正常返回空列表（粉丝为空跳过属正常业务）</li>
     * </ul>
     */
    private List<Long> fetchFollowerIds(Long authorId, Long articleId) {
        Result<List<Long>> resp;
        try {
            resp = interactionInternalClient.listFollowerIds(authorId);
        } catch (Exception e) {
            throw new IllegalStateException("查询作者粉丝列表失败 authorId=" + authorId
                    + " articleId=" + articleId, e);
        }
        if (resp == null || resp.getCode() != Result.OK) {
            int code = resp == null ? -1 : resp.getCode();
            throw new IllegalStateException("作者粉丝列表下游返回异常 code=" + code
                    + " authorId=" + authorId + " articleId=" + articleId);
        }
        return resp.getData() == null ? List.of() : resp.getData();
    }

    private static String displayName(String name) {
        return name == null || name.isBlank() ? "有人" : name;
    }

    private static String articleTitleOf(CommentEvent event) {
        return event.getArticleTitle() != null && !event.getArticleTitle().isBlank()
                ? event.getArticleTitle() : "";
    }

    /** 幂等写入（无事件标识，v2.0 兼容路径）：仅按三元组/四元组去重。 */
    private void saveIfAbsent(Long userId, String type, String refType, Long refId,
                              Long senderId, String title, String content) {
        saveIfAbsent(userId, type, refType, refId, senderId, title, content, null);
    }

    /**
     * 幂等写入：senderId 非空按 (userId, type, refId, senderId) 四元组去重
     * （用户 A 与用户 B 分别点赞同一篇文章互不影响），senderId 为 NULL 按
     * (userId, type, refId) 三元组去重。有事件 ID 时仅按 (userId, eventId)
     * 去重，允许同一文章多轮下架，唯一索引 uk_user_event 处理并发重放。
     */
    private void saveIfAbsent(Long userId, String type, String refType, Long refId,
                              Long senderId, String title, String content, String eventId) {
        if (eventId != null && notificationMapper.selectByUserEvent(userId, eventId) != null) {
            log.info("站内信事件已处理，幂等跳过 userId={} type={} refId={} eventId={}",
                    userId, type, refId, eventId);
            return;
        }
        if (eventId == null && notificationMapper.selectByIdempotencyKey(userId, type, refId, senderId) != null) {
            log.info("站内信已存在，幂等跳过 userId={} type={} refId={} senderId={}", userId, type, refId, senderId);
            return;
        }
        Notification notification = new Notification();
        notification.setUserId(userId);
        notification.setSenderId(senderId);
        notification.setType(type);
        notification.setTitle(safeTitle(title));
        notification.setContent(safeContent(content));
        notification.setRefId(refId);
        notification.setRefType(refType);
        notification.setEventId(eventId);
        notification.setIsRead(false);
        try {
            notificationMapper.insert(notification);
        } catch (DuplicateKeyException e) {
            // uk_user_event 并发兜底：同 (userId, eventId) 已被抢先写入，视为幂等成功
            log.info("站内信并发重复写入被唯一索引拦截，幂等跳过 userId={} eventId={}", userId, eventId);
            return;
        }
        log.info("站内信已写入 userId={} type={} refId={} senderId={} eventId={} id={}",
                userId, type, refId, senderId, eventId, notification.getId());
    }

    /** title 安全截断：≤255 字符，超长保留尾部省略号，总长仍 ≤255（P0-2）。 */
    static String safeTitle(String title) {
        if (title == null) {
            return "";
        }
        if (title.codePointCount(0, title.length()) <= MAX_TITLE_LENGTH) {
            return title;
        }
        return title.substring(0, title.offsetByCodePoints(0, MAX_TITLE_LENGTH - 1)) + ELLIPSIS;
    }

    /** content 安全截断：≤1000 字符（P0-2）。 */
    static String safeContent(String content) {
        if (content == null || content.codePointCount(0, content.length()) <= MAX_CONTENT_LENGTH) {
            return content;
        }
        return content.substring(0, content.offsetByCodePoints(0, MAX_CONTENT_LENGTH));
    }

    private static NotificationDTO toDTO(Notification notification) {
        NotificationDTO dto = new NotificationDTO();
        dto.setId(notification.getId());
        dto.setType(notification.getType());
        dto.setTitle(notification.getTitle());
        dto.setContent(notification.getContent());
        dto.setRefId(notification.getRefId());
        dto.setRefType(notification.getRefType());
        dto.setSenderId(notification.getSenderId());
        dto.setRead(Boolean.TRUE.equals(notification.getIsRead()));
        dto.setCreatedAt(notification.getCreatedAt());
        return dto;
    }
}
