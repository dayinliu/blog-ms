package com.blog.interaction.dm.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 私信接收隐私设置（DM v1.0 §4.1）：ALL / FOLLOWING_ONLY / NONE，缺失视为 ALL。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DmSettingDTO {

    private String receivePolicy;
}
