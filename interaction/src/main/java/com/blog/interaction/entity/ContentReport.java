package com.blog.interaction.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 内容举报记录表（interaction_db.content_report，契约 v2.0 §2.6）。 */
@Data
@TableName("content_report")
public class ContentReport {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long reporterId;

    /** ARTICLE / COMMENT / MESSAGE。 */
    private String targetType;

    private Long targetId;

    /** 被举报内容作者 ID（提交时快照）。 */
    private Long targetAuthorId;

    /** 被举报内容标题/摘要快照（提交时截断至 255 字）。 */
    private String targetSnippet;

    /** SPAM/ABUSE/ILLEGAL/PLAGIARISM/OTHER。 */
    private String reasonType;

    private String reasonDetail;

    /** PENDING/PROCESSING/RESOLVED/DISMISSED。 */
    private String status;

    /** 抢占令牌（防并发与迟到请求干扰）。 */
    private String claimToken;

    /** 抢占时间（超时自动可重抢占）。 */
    private LocalDateTime claimedAt;

    /** DISMISS/TAKEDOWN_ARTICLE/HIDE_COMMENT/BAN_USER/TAKEDOWN_AND_BAN/HIDE_AND_BAN 等。 */
    private String handleAction;

    private String handleNote;

    private Long handlerId;

    private LocalDateTime handledAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
