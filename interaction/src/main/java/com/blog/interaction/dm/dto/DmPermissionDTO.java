package com.blog.interaction.dm.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 发送权限预览（DM v1.0 §4.1）：不消耗首发额度、不产生永久解锁。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DmPermissionDTO {

    private boolean canText;

    private boolean canImage;

    /** 禁发原因提示（封禁/拉黑/隐私/陌生人限制等），允许时为 null。 */
    private String reason;

    private boolean unlocked;
}
