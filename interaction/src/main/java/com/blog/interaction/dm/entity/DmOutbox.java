package com.blog.interaction.dm.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 私信实时事件 outbox（interaction_db.dm_outbox，DM v1.0 §3.2/§7.8）：
 * 业务事务内写入，提交后后台任务投递 Redis Pub/Sub，失败指数退避重试。
 */
@Data
@TableName("dm_outbox")
public class DmOutbox {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 事件 UUID（唯一，消费端按 eventId 去重）。 */
    private String eventId;

    /** MESSAGE_CREATED/MESSAGE_RECALLED/READ_UPDATED/PERMISSION_CHANGED/CONVERSATION_CLEARED/SESSION_REVOKED。 */
    private String eventType;

    private Long conversationId;

    private Long messageId;

    /** 事件接收用户（单用户维度，双方各生成一条）。 */
    private Long recipientId;

    private LocalDateTime createdAt;

    private LocalDateTime nextAttemptAt;

    private Long attempts;

    private LocalDateTime publishedAt;
}
