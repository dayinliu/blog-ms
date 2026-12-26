package com.blog.contract.event;

import lombok.Data;
import lombok.NoArgsConstructor;

/** 评论事件（契约 v2.0，向下兼容 v1.0）：routing key = comment.created / comment.approved / comment.hidden / comment.deleted。 */
@Data
@NoArgsConstructor
public class CommentEvent {

    public enum Action {
        CREATED, APPROVED, HIDDEN, DELETED
    }

    private Action action;
    private Long commentId;
    private Long articleId;
    private String articleTitle;
    private Long articleAuthorId;
    private Long parentId;
    private Long replyToUserId;
    private Long userId;
    private String username;
    private String contentSnippet;
    /** 该文章当前已展示（APPROVED）的准确评论总数，供 article-service 幂等覆盖同步。 */
    private Long currentArticleCommentCount;
    /** B2：严格单调事件版本号（用于数据库单条条件更新防评论计数乱序覆盖）。 */
    private Long eventVersion;

    /** 兼容 v1.0 7 参构造。 */
    public CommentEvent(Action action, Long commentId, Long articleId, String articleTitle,
                        Long userId, String username, String contentSnippet) {
        this.action = action;
        this.commentId = commentId;
        this.articleId = articleId;
        this.articleTitle = articleTitle;
        this.userId = userId;
        this.username = username;
        this.contentSnippet = contentSnippet;
    }
}
