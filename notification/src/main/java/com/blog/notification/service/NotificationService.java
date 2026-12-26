package com.blog.notification.service;

import com.blog.common.core.PageResult;
import com.blog.contract.event.ArticleEvent;
import com.blog.contract.event.CommentEvent;
import com.blog.contract.event.InteractionEvent;
import com.blog.contract.event.ReportEvent;
import com.blog.notification.dto.NotificationDTO;

import java.util.List;

/** 站内信服务（契约 v2.0）：REST 查询/已读 + MQ 事件消费写入。 */
public interface NotificationService {

    /** 当前用户通知列表（时间倒序分页）[AUTH]；category 见 {@link #categoryTypes(String)}。 */
    PageResult<NotificationDTO> list(int page, int size, String category);

    /** 当前用户未读数 [AUTH]。 */
    long unreadCount();

    /** 单条已读 [AUTH]：不存在 40401，非本人 40301。 */
    void markRead(long id);

    /** 全部已读 [AUTH]。 */
    void markAllRead();

    /** category → 通知 type 集合（契约 v2.0 §3.5）：null/blank/ALL=全量，COMMENT=[COMMENT,REPLY]，
     * INTERACTION=[LIKE,FAVORITE]，FOLLOW=[FOLLOW]，SYSTEM=[ARTICLE,TAKEDOWN,REPORT_RESULT,SYSTEM]；
     * 非法值抛 40001。 */
    List<String> categoryTypes(String category);

    /** 消费 comment.created：通知文章作者（COMMENT，排除评论者本人）与被回复人（REPLY，
     * 排除评论者本人；replyToUserId==articleAuthorId 时不重复发）。 */
    void onCommentCreated(CommentEvent event);

    /** 消费 article.published：调 InteractionInternalClient.listFollowerIds 通知作者粉丝（ARTICLE），
     * 排除作者本人；查询失败抛异常触发重试，粉丝为空正常跳过。 */
    void onArticlePublished(ArticleEvent event);

    /** 消费 article.takedown：向文章作者发 TAKEDOWN 通知（附下架原因）。 */
    void onArticleTakedown(ArticleEvent event);

    /** 消费 interaction.liked/favorited/followed：通知 targetUserId（点赞/收藏收件人=文章作者，
     * 关注收件人=被关注作者），排除 actorId==targetUserId 本人；其余 action 忽略。 */
    void onInteraction(InteractionEvent event);

    /** 消费 report.handled：向举报人 reporterId 发 REPORT_RESULT 通知。 */
    void onReportHandled(ReportEvent event);
}
