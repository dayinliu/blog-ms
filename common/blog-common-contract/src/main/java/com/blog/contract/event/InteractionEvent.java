package com.blog.contract.event;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 社区互动事件（契约 v2.0）：
 * routing key = interaction.liked / interaction.unliked / interaction.favorited / interaction.unfavorited / interaction.followed / interaction.unfollowed。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class InteractionEvent {

    public enum Action {
        LIKED, UNLIKED, FAVORITED, UNFAVORITED, FOLLOWED, UNFOLLOWED
    }

    private Action action;
    private Long actorId;
    private String actorName;
    /** 被通知目标用户（文章作者或被关注作者）。 */
    private Long targetUserId;
    /** 点赞/收藏时有值，关注时为 null。 */
    private Long articleId;
    private String articleTitle;
    /** 当前文章最新准确点赞数或收藏数（用于 article-service 幂等覆盖同步，防计数漂移）。 */
    private Long currentCount;
    private LocalDateTime occurredAt;
    /** B2：严格单调事件版本号（用于数据库单条条件更新防乱序/同毫秒倒退）。 */
    private Long eventVersion;

    /** 兼容 8 参构造。 */
    public InteractionEvent(Action action, Long actorId, String actorName, Long targetUserId,
                            Long articleId, String articleTitle, Long currentCount, LocalDateTime occurredAt) {
        this(action, actorId, actorName, targetUserId, articleId, articleTitle, currentCount, occurredAt, null);
    }
}
