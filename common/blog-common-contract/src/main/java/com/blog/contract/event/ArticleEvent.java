package com.blog.contract.event;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/** 文章事件（契约 v2.0，向下兼容 v1.0）：routing key = article.published / article.updated / article.deleted / article.takedown。 */
@Data
@NoArgsConstructor
public class ArticleEvent {

    public enum Action {
        PUBLISHED, UPDATED, DELETED, TAKEDOWN
    }

    private Action action;
    private Long id;
    private String title;
    private String summary;
    private String content;
    private String coverUrl;
    private Long authorId;
    private String authorName;
    private String authorNickname;
    private String authorAvatar;
    private Long categoryId;
    private String categoryName;
    private List<String> tags;
    private String reason;
    private LocalDateTime publishedAt;
    private LocalDateTime updatedAt;

    /** 兼容 v1.0 12 参构造。 */
    public ArticleEvent(Action action, Long id, String title, String summary, String content,
                        String coverUrl, Long authorId, String authorName, Long categoryId,
                        String categoryName, List<String> tags, LocalDateTime updatedAt) {
        this.action = action;
        this.id = id;
        this.title = title;
        this.summary = summary;
        this.content = content;
        this.coverUrl = coverUrl;
        this.authorId = authorId;
        this.authorName = authorName;
        this.categoryId = categoryId;
        this.categoryName = categoryName;
        this.tags = tags;
        this.updatedAt = updatedAt;
    }
}
