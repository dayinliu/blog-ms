package com.blog.interaction.dm.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 总未读（DM v1.0 §4.1）：折叠不等于已读，总未读为两组可见未读之和。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DmUnreadCountDTO {

    private long count;

    private long primaryUnreadCount;

    private long strangerUnreadCount;
}
