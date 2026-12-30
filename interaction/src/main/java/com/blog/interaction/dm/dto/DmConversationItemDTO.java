package com.blog.interaction.dm.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Data;

import java.time.OffsetDateTime;

/** 会话列表项（DM v1.0 §4.2）：分组、等待态、未读与清除水位。 */
@Data
public class DmConversationItemDTO {

    @JsonSerialize(using = ToStringSerializer.class)
    private Long conversationId;

    @JsonSerialize(using = ToStringSerializer.class)
    private Long peerId;

    private String peerName;

    private String peerAvatar;

    /** PRIMARY / STRANGER。 */
    private String box;

    /** NEW / WAIT_PEER / WAIT_ME / OPEN / BLOCKED（BLOCKED 为覆盖状态）。 */
    private String state;

    /** 本人已发送但对方未回复且未解锁（禁用继续发送并提示）。 */
    private boolean waitingForReply;

    private boolean unlocked;

    @JsonSerialize(using = ToStringSerializer.class)
    private Long lastMessageId;

    /** 通用摘要：文本截断、图片 [图片消息]、撤回显示通用占位。 */
    private String latestSummary;

    private OffsetDateTime lastMessageAt;

    private long unreadCount;

    @JsonSerialize(using = ToStringSerializer.class)
    private Long lastReadId;

    @JsonSerialize(using = ToStringSerializer.class)
    private Long clearedUpToId;
}
