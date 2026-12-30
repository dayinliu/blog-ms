package com.blog.interaction.dm.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 单侧删除结果（DM v1.0 §4.1）：幂等，绝不改动首发/解锁标记与对方成员行。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DmClearConversationResultDTO {

    @JsonSerialize(using = ToStringSerializer.class)
    private Long conversationId;

    @JsonSerialize(using = ToStringSerializer.class)
    private Long clearedUpToId;

    private boolean hidden;

    private long unreadCount;
}
