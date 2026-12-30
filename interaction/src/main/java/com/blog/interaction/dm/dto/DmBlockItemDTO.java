package com.blog.interaction.dm.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;

/** 本人主动拉黑的用户列表项（DM v1.0 §4.1）。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DmBlockItemDTO {

    @JsonSerialize(using = ToStringSerializer.class)
    private Long blockedId;

    private String blockedName;

    private String blockedAvatar;

    private OffsetDateTime createdAt;
}
