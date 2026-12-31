package com.blog.notification.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 站内信表（notification_db.notification，契约 v2.0）。
 * 列 is_read 对应本实体 isRead 字段（DTO 侧映射为 read 布尔值）。无逻辑删除列，物理存储。
 *
 * <p>v2.0 扩展：新增 sender_id（触发者用户 id）与 ref_type（关联对象类型），
 * 存量记录两者为 NULL 完全兼容；幂等键由 (user_id, type, ref_id) 升级为
 * sender_id 非空时的 (user_id, type, ref_id, sender_id) 四元组。</p>
 */
@Data
@TableName("notification")
public class Notification {

    // ---------- 通知类型（契约 v2.0 §2.4，type 列 VARCHAR(30)） ----------

    /** 评论了文章（收件人=文章作者）。 */
    public static final String TYPE_COMMENT = "COMMENT";
    /** 回复了评论（收件人=被回复人）。 */
    public static final String TYPE_REPLY = "REPLY";
    /** 点赞了文章（收件人=文章作者）。 */
    public static final String TYPE_LIKE = "LIKE";
    /** 收藏了文章（收件人=文章作者）。 */
    public static final String TYPE_FAVORITE = "FAVORITE";
    /** 新增关注（收件人=被关注作者）。 */
    public static final String TYPE_FOLLOW = "FOLLOW";
    /** 关注的作者发布了新文章（收件人=粉丝）。 */
    public static final String TYPE_ARTICLE = "ARTICLE";
    /** 文章违规下架（收件人=文章作者）。 */
    public static final String TYPE_TAKEDOWN = "TAKEDOWN";
    /** 举报处理结果（收件人=举报人）。 */
    public static final String TYPE_REPORT_RESULT = "REPORT_RESULT";
    /** 系统通知。 */
    public static final String TYPE_SYSTEM = "SYSTEM";

    // ---------- 关联对象类型（ref_type 列） ----------

    public static final String REF_ARTICLE = "ARTICLE";
    public static final String REF_COMMENT = "COMMENT";
    public static final String REF_USER = "USER";
    public static final String REF_REPORT = "REPORT";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 收件人用户 id。 */
    private Long userId;

    /** 触发者用户 id（系统消息为 NULL）。 */
    private Long senderId;

    /** COMMENT/REPLY/LIKE/FAVORITE/FOLLOW/ARTICLE/TAKEDOWN/REPORT_RESULT/SYSTEM。 */
    private String type;

    private String title;

    private String content;

    /** 关联对象 id：文章 id/评论 id/用户 id/举报 id。 */
    private Long refId;

    /** 关联对象类型：ARTICLE/COMMENT/USER/REPORT（存量记录为 NULL）。 */
    private String refType;

    /**
     * 来源事件唯一标识（v2.1 起写入，存量记录为 NULL）：ArticleEvent.eventId 落库，
     * 配合唯一索引 uk_user_event(user_id, event_id) 做同事件重放二级幂等；
     * 同一文章多轮违规下架各自携带新 eventId，互不吞并。
     */
    private String eventId;

    /** 0 未读 / 1 已读。 */
    private Boolean isRead;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
