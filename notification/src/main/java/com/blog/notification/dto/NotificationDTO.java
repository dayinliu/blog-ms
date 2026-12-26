package com.blog.notification.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 站内信（契约 v2.0）：NotificationDTO = {id, type, title, content, refId, refType, senderId, read, createdAt}。
 *
 * <p>契约 v1.0 的 blog-common-contract 未收录 NotificationDTO（无跨服务消费方），
 * 按既有先例（article 的 CategoryDTO/TagDTO）落地在本模块，缺口已报 Lead 备案。
 * v2.0 扩展 senderId/refType 两个可空字段，存量 v1.0 消费方不受影响。</p>
 */
@Data
public class NotificationDTO {

    private Long id;

    /** COMMENT/REPLY/LIKE/FAVORITE/FOLLOW/ARTICLE/TAKEDOWN/REPORT_RESULT/SYSTEM。 */
    private String type;

    private String title;

    private String content;

    /** 关联对象 id：文章 id/评论 id/用户 id/举报 id。 */
    private Long refId;

    /** 关联对象类型：ARTICLE/COMMENT/USER/REPORT（存量记录为 NULL）。 */
    private String refType;

    /** 触发者用户 id（系统消息为 NULL）。 */
    private Long senderId;

    /** 是否已读（表列 is_read）。 */
    private Boolean read;

    private LocalDateTime createdAt;
}
