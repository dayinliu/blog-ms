package com.blog.interaction.dm.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;

/** 私信图片上传响应（DM v1.0 §4.1）：TEMP 状态，30 分钟内须完成发送绑定。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DmImageUploadDTO {

    @JsonSerialize(using = ToStringSerializer.class)
    private Long mediaId;

    private OffsetDateTime expiresAt;
}
