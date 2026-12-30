package com.blog.interaction.dm.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 陌生人折叠摘要（DM v1.0 §4.2）：count 未隐藏 STRANGER 会话数；latestSummary 恒为通用文案防骚扰预览。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DmStrangerSummaryDTO {

    private long count;

    private long unreadCount;

    private String latestSummary;

    public static DmStrangerSummaryDTO empty() {
        return new DmStrangerSummaryDTO(0, 0, null);
    }
}
