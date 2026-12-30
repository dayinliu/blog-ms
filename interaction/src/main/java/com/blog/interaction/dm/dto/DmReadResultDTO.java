package com.blog.interaction.dm.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 阅读游标提交结果（DM v1.0 §4.1）：游标单调递增不倒退。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DmReadResultDTO {

    @JsonSerialize(using = ToStringSerializer.class)
    private Long lastReadId;

    private long unreadCount;
}
