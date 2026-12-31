package com.blog.comment.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.blog.comment.dto.CommentCreateRequest;
import com.blog.comment.dto.CommentDTO;
import com.blog.comment.entity.Comment;
import com.blog.comment.entity.CommentStatus;
import com.blog.comment.mapper.CommentMapper;
import com.blog.comment.mq.CommentEventPublisher;
import com.blog.comment.service.CommentService;
import com.blog.comment.service.UserAuthorEnricher;
import com.blog.common.core.BizException;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.ArticleIndexDTO;
import com.blog.contract.dto.CommentMetaDTO;
import com.blog.contract.dto.CommentNodeDTO;
import com.blog.contract.event.CommentEvent;
import com.blog.contract.feign.ArticleInternalClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 评论服务实现（契约 v2.0）。
 * 发表默认 status=APPROVED 直显；发布/审核通过/隐藏/删除后均查当前文章最新 APPROVED 总数
 * 填入 CommentEvent.currentArticleCommentCount，由 article-service 幂等覆盖 comment_count。
 * 分页说明：MP 3.5.9 起 PaginationInnerInterceptor 独立为 mybatis-plus-jsqlparser 模块，
 * 父 pom 未纳管该依赖，故用 wrapper.last("LIMIT ... OFFSET ...") 手工分页（见 README 遗留项）。
 */
@Service
@RequiredArgsConstructor
public class CommentServiceImpl implements CommentService {

    static final int MAX_CONTENT_LENGTH = 1000;
    static final int MAX_PAGE_SIZE = 100;
    static final int SNIPPET_LENGTH = 100;

    private final CommentMapper commentMapper;
    private final ArticleInternalClient articleInternalClient;
    private final CommentEventPublisher eventPublisher;
    private final UserAuthorEnricher userEnricher;

    @Override
    public CommentDTO create(CommentCreateRequest request) {
        UserContext.UserPrincipal user = UserContext.require();
        validateContent(request.getContent());
        ArticleIndexDTO article = loadArticleRequired(request.getArticleId());
        requirePublishedArticle(article);
        Comment parent = checkParent(request.getParentId(), request.getArticleId());

        Comment comment = new Comment();
        comment.setArticleId(request.getArticleId());
        comment.setParentId(request.getParentId());
        // 被回复人：显式 replyToUserId 优先；未填且有父评论时默认父评论作者
        Long replyToUserId = request.getReplyToUserId();
        if (replyToUserId == null && parent != null) {
            replyToUserId = parent.getUserId();
        }
        comment.setReplyToUserId(replyToUserId);
        comment.setUserId(user.id());
        comment.setContent(request.getContent());
        // v2.0：注册用户发表默认 APPROVED 直显
        comment.setStatus(CommentStatus.APPROVED);
        comment.setCreatedAt(LocalDateTime.now());
        commentMapper.insert(comment);

        eventPublisher.publish(buildEvent(CommentEvent.Action.CREATED, comment,
                new ArticleMeta(article.getTitle(), article.getAuthorId()), user.username(),
                approvedCountOf(request.getArticleId())));
        return CommentDTO.from(comment, user.username());
    }

    @Override
    public PageResult<CommentNodeDTO> tree(Long articleId, int page, int size) {
        int pageNo = Math.max(1, page);
        int pageSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);

        // P1-5：非 PUBLISHED 文章的评论树仅作者/管理员可读，其余按 40401 防存在性探测
        ArticleIndexDTO article = loadArticleRequired(articleId);
        requireVisibleArticle(article);

        // P1-9：total 只统计顶级评论，与分页列表口径一致
        long total = commentMapper.selectCount(topLevelApprovedOf(articleId));
        List<Comment> tops = commentMapper.selectList(topLevelApprovedOf(articleId)
                .orderByAsc(Comment::getCreatedAt)
                .orderByAsc(Comment::getId)
                .last("LIMIT " + pageSize + " OFFSET " + (long) (pageNo - 1) * pageSize));
        if (tops.isEmpty()) {
            return PageResult.of(total, List.of());
        }
        List<Comment> replies = commentMapper.selectList(approvedOfArticle(articleId)
                .isNotNull(Comment::getParentId)
                .orderByAsc(Comment::getCreatedAt)
                .orderByAsc(Comment::getId));

        List<CommentNodeDTO> allNodes = new ArrayList<>(tops.size() + replies.size());
        tops.forEach(c -> allNodes.add(toNode(c)));
        replies.forEach(c -> allNodes.add(toNode(c)));
        Map<Long, CommentNodeDTO> nodeById = new HashMap<>(allNodes.size() * 2);
        allNodes.forEach(n -> nodeById.put(n.getId(), n));

        List<CommentNodeDTO> topNodes = new ArrayList<>(tops.size());
        for (CommentNodeDTO node : allNodes) {
            if (node.getParentId() == null) {
                topNodes.add(node);
                continue;
            }
            CommentNodeDTO parent = nodeById.get(node.getParentId());
            if (parent != null) {
                parent.getChildren().add(node);
            }
            // 父评论未过审/不存在（含被逻辑删除）：孤儿回复不展示
        }
        userEnricher.enrich(allNodes);
        return PageResult.of(total, topNodes);
    }

    @Override
    public void delete(Long id) {
        UserContext.UserPrincipal user = UserContext.require();
        Comment comment = requireComment(id);
        if (!user.isAdmin() && !Objects.equals(comment.getUserId(), user.id())) {
            throw BizException.forbidden("只能删除自己的评论");
        }
        commentMapper.deleteById(id);
        // P1-9：级联逻辑删除全部子孙回复，避免孤儿回复残留进树/计数
        cascadeDescendants(id, true);
        eventPublisher.publish(buildEvent(CommentEvent.Action.DELETED, comment,
                loadArticleMetaLenient(comment.getArticleId()), userEnricher.displayNameOf(comment.getUserId()),
                approvedCountOf(comment.getArticleId())));
    }

    @Override
    public PageResult<CommentNodeDTO> adminList(int page, int size, String status, String keyword) {
        UserContext.requireAdmin();
        int pageNo = Math.max(1, page);
        int pageSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        String statusFilter = normalizeStatus(status);
        String kw = blankToNull(keyword);

        LambdaQueryWrapper<Comment> base = statusFilter == null
                ? new LambdaQueryWrapper<Comment>()
                : new LambdaQueryWrapper<Comment>().eq(Comment::getStatus, statusFilter);
        if (kw != null) {
            base.like(Comment::getContent, kw);
        }
        long total = commentMapper.selectCount(base);

        LambdaQueryWrapper<Comment> listWrapper = statusFilter == null
                ? new LambdaQueryWrapper<Comment>()
                : new LambdaQueryWrapper<Comment>().eq(Comment::getStatus, statusFilter);
        if (kw != null) {
            listWrapper.like(Comment::getContent, kw);
        }
        List<Comment> rows = commentMapper.selectList(listWrapper
                .orderByDesc(Comment::getCreatedAt)
                .orderByDesc(Comment::getId)
                .last("LIMIT " + pageSize + " OFFSET " + (long) (pageNo - 1) * pageSize));

        List<CommentNodeDTO> nodes = rows.stream().map(this::toNode).toList();
        userEnricher.enrich(nodes);
        return PageResult.of(total, nodes);
    }

    @Override
    public void approve(Long id) {
        UserContext.requireAdmin();
        Comment comment = requireComment(id);
        comment.setStatus(CommentStatus.APPROVED);
        commentMapper.updateById(comment);
        eventPublisher.publish(buildEvent(CommentEvent.Action.APPROVED, comment,
                loadArticleMetaLenient(comment.getArticleId()), userEnricher.displayNameOf(comment.getUserId()),
                approvedCountOf(comment.getArticleId())));
    }

    @Override
    public void reject(Long id) {
        UserContext.requireAdmin();
        Comment comment = requireComment(id);
        comment.setStatus(CommentStatus.REJECTED);
        commentMapper.updateById(comment);
        // P1-9：级联隐藏 APPROVED 子孙回复，保证文章 comment_count 与前端评论树可见数严格一致
        cascadeDescendants(id, false);
        // 隐藏评论同样发事件：article-service 按最新 APPROVED 总数覆盖 comment_count（移出计数）
        eventPublisher.publish(buildEvent(CommentEvent.Action.HIDDEN, comment,
                loadArticleMetaLenient(comment.getArticleId()), userEnricher.displayNameOf(comment.getUserId()),
                approvedCountOf(comment.getArticleId())));
    }

    @Override
    public CommentMetaDTO getMetaById(Long id) {
        Comment comment = requireComment(id);
        return new CommentMetaDTO(comment.getId(), comment.getArticleId(), comment.getUserId(),
                snippet(comment.getContent()), comment.getStatus());
    }

    @Override
    public Map<Long, Long> countByArticleIds(List<Long> articleIds) {
        if (articleIds == null || articleIds.isEmpty()) {
            return Map.of();
        }
        QueryWrapper<Comment> wrapper = new QueryWrapper<>();
        wrapper.select("article_id", "COUNT(*) AS cnt")
                .in("article_id", articleIds)
                .eq("status", CommentStatus.APPROVED)
                .apply(visibleIdsSql(articleIds.size()), articleIds.toArray())
                .groupBy("article_id");
        List<Map<String, Object>> rows = commentMapper.selectMaps(wrapper);

        Map<Long, Long> counts = new HashMap<>();
        if (rows == null) {
            return counts;
        }
        for (Map<String, Object> row : rows) {
            Long articleId = null;
            long cnt = 0L;
            // 驱动返回的列名大小写不定，按列名不区分大小写解析
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                String key = entry.getKey() == null ? "" : entry.getKey().toLowerCase();
                if ("article_id".equals(key) && entry.getValue() instanceof Number n) {
                    articleId = n.longValue();
                } else if ("cnt".equals(key) && entry.getValue() instanceof Number n) {
                    cnt = n.longValue();
                }
            }
            if (articleId != null) {
                counts.put(articleId, cnt);
            }
        }
        return counts;
    }

    // ---------------------------------------------------------------- helpers

    /** 从指定文章的可见根节点向下遍历，排除历史数据中任意深度的断链回复。 */
    static String visibleIdsSql(int size) {
        String ids = java.util.stream.IntStream.range(0, size)
                .mapToObj(i -> "{" + i + "}").collect(java.util.stream.Collectors.joining(","));
        return """
                id IN (WITH RECURSIVE visible AS (
                    SELECT id, article_id FROM comment
                    WHERE parent_id IS NULL AND deleted = 0 AND status = 'APPROVED'
                      AND article_id IN (%s)
                    UNION ALL
                    SELECT c.id, c.article_id FROM comment c
                    JOIN visible v ON c.parent_id = v.id AND c.article_id = v.article_id
                    WHERE c.deleted = 0 AND c.status = 'APPROVED'
                ) SELECT id FROM visible)
                """.formatted(ids);
    }

    private LambdaQueryWrapper<Comment> approvedOfArticle(Long articleId) {
        return new LambdaQueryWrapper<Comment>()
                .eq(Comment::getArticleId, articleId)
                .eq(Comment::getStatus, CommentStatus.APPROVED);
    }

    /** 顶级评论口径（P1-9）：total 与分页列表共用，只统计 parent_id IS NULL 的 APPROVED 评论。 */
    private LambdaQueryWrapper<Comment> topLevelApprovedOf(Long articleId) {
        return approvedOfArticle(articleId).isNull(Comment::getParentId);
    }

    /** 事件计数与批量统计使用相同的根节点可达条件。 */
    private LambdaQueryWrapper<Comment> visibleApprovedOf(Long articleId) {
        return approvedOfArticle(articleId)
                .apply(visibleIdsSql(1), articleId);
    }

    /** 当前文章评论树真实可见的 APPROVED 总数：事件幂等覆盖的基准值（P1-9 排除孤儿回复）。 */
    private long approvedCountOf(Long articleId) {
        Long count = commentMapper.selectCount(visibleApprovedOf(articleId));
        return count == null ? 0L : count;
    }

    /**
     * P1-9：级联处理子孙回复。删除走逻辑删除；隐藏仅改 APPROVED → REJECTED。
     * 逐层向下扩散直至无更多子级，确保各层计数与树展示一致。
     */
    private void cascadeDescendants(Long rootId, boolean delete) {
        List<Long> frontier = rootId == null ? List.of() : List.of(rootId);
        while (!frontier.isEmpty()) {
            List<Comment> children = commentMapper.selectList(new LambdaQueryWrapper<Comment>()
                    .in(Comment::getParentId, frontier)
                    .select(Comment::getId));
            if (children == null || children.isEmpty()) {
                return;
            }
            List<Long> childIds = children.stream().map(Comment::getId).toList();
            if (delete) {
                commentMapper.delete(new LambdaQueryWrapper<Comment>().in(Comment::getId, childIds));
            } else {
                commentMapper.update(null, new LambdaUpdateWrapper<Comment>()
                        .in(Comment::getId, childIds)
                        .eq(Comment::getStatus, CommentStatus.APPROVED)
                        .set(Comment::getStatus, CommentStatus.REJECTED)
                        .set(Comment::getUpdatedAt, LocalDateTime.now()));
            }
            frontier = childIds;
        }
    }

    /** P1-5：文章必须为 PUBLISHED 才允许写入互动（评论/点赞/收藏/举报），否则 40401。 */
    private void requirePublishedArticle(ArticleIndexDTO article) {
        if (!"PUBLISHED".equalsIgnoreCase(article.getStatus())) {
            throw BizException.notFound("文章不存在");
        }
    }

    /** P1-5：非 PUBLISHED 文章的评论树仅作者或管理员可见，其余按 40401 防存在性探测。 */
    private void requireVisibleArticle(ArticleIndexDTO article) {
        if ("PUBLISHED".equalsIgnoreCase(article.getStatus())) {
            return;
        }
        UserContext.UserPrincipal user = UserContext.get();
        boolean privileged = user != null
                && (user.isAdmin() || Objects.equals(user.id(), article.getAuthorId()));
        if (!privileged) {
            throw BizException.notFound("文章不存在");
        }
    }

    /** 组装契约 v2.0 全字段 CommentEvent（含 articleAuthorId/parentId/replyToUserId/最新评论总数）。 */
    private CommentEvent buildEvent(CommentEvent.Action action, Comment comment,
                                    ArticleMeta meta, String displayName, long currentCount) {
        CommentEvent event = new CommentEvent();
        event.setAction(action);
        event.setCommentId(comment.getId());
        event.setArticleId(comment.getArticleId());
        event.setArticleTitle(meta.title());
        event.setArticleAuthorId(meta.authorId());
        event.setParentId(comment.getParentId());
        event.setReplyToUserId(comment.getReplyToUserId());
        event.setUserId(comment.getUserId());
        event.setUsername(displayName);
        event.setContentSnippet(snippet(comment.getContent()));
        event.setCurrentArticleCommentCount(currentCount);
        return event;
    }

    private void validateContent(String content) {
        if (content == null || content.isBlank()) {
            throw BizException.badRequest("评论内容不能为空");
        }
        if (content.length() > MAX_CONTENT_LENGTH) {
            throw BizException.badRequest("评论内容不能超过 " + MAX_CONTENT_LENGTH + " 字");
        }
    }

    /** 校验父评论：存在、属于同一文章且为 APPROVED（P1-9 禁回复未过审/被驳回评论）；返回父评论实体，parentId 为空返回 null。 */
    private Comment checkParent(Long parentId, Long articleId) {
        if (parentId == null) {
            return null;
        }
        Comment parent = commentMapper.selectById(parentId);
        if (parent == null) {
            throw BizException.notFound("父评论不存在");
        }
        if (!Objects.equals(parent.getArticleId(), articleId)) {
            throw BizException.badRequest("父评论不属于该文章");
        }
        if (!CommentStatus.APPROVED.equals(parent.getStatus())) {
            throw BizException.badRequest("该评论当前不可回复");
        }
        return parent;
    }

    /** 文章必须存在（契约：40401）；article-service 不可用无法确认存在性，同样按 40401 失败。 */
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

    /** 审核场景取文章标题/作者：失败降级为 null 元信息，不影响审核动作。 */
    private ArticleMeta loadArticleMetaLenient(Long articleId) {
        try {
            Result<ArticleIndexDTO> resp = articleInternalClient.getById(articleId);
            if (resp != null && resp.getCode() == Result.OK && resp.getData() != null) {
                return new ArticleMeta(resp.getData().getTitle(), resp.getData().getAuthorId());
            }
        } catch (Exception ignored) {
            // 降级
        }
        return new ArticleMeta(null, null);
    }

    private record ArticleMeta(String title, Long authorId) {
    }

    private Comment requireComment(Long id) {
        Comment comment = commentMapper.selectById(id);
        if (comment == null) {
            throw BizException.notFound("评论不存在");
        }
        return comment;
    }

    private String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String normalized = status.trim().toUpperCase();
        if (!CommentStatus.isValid(normalized)) {
            throw BizException.badRequest("非法状态筛选: " + status + "，仅支持 PENDING/APPROVED/REJECTED");
        }
        return normalized;
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }

    static String snippet(String content) {
        return content.length() <= SNIPPET_LENGTH ? content : content.substring(0, SNIPPET_LENGTH);
    }

    private CommentNodeDTO toNode(Comment comment) {
        CommentNodeDTO node = new CommentNodeDTO();
        node.setId(comment.getId());
        node.setArticleId(comment.getArticleId());
        node.setParentId(comment.getParentId());
        node.setReplyToUserId(comment.getReplyToUserId());
        node.setUserId(comment.getUserId());
        node.setContent(comment.getContent());
        node.setStatus(comment.getStatus());
        node.setCreatedAt(comment.getCreatedAt());
        return node;
    }
}
