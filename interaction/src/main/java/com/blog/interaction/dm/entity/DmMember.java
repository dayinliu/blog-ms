package com.blog.interaction.dm.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 私信会话成员（interaction_db.dm_member，DM v1.0 §3.2）：收件箱视角。
 * 阅读游标单调递增且恒满足 last_read_id >= cleared_up_to_id；单侧删除只改本人行。
 */
@Data
@TableName("dm_member")
public class DmMember {

    private Long conversationId;

    private Long userId;

    /** 对端用户 ID。 */
    private Long peerId;

    /** 本人单调阅读游标。 */
    private Long lastReadId;

    /** 本人单侧删除清除水位；id <= 该水位的历史对本人不可见。 */
    private Long clearedUpToId;

    /** 本人是否隐藏该会话（新消息 id > 清除水位时自动恢复 0）。 */
    private Integer isHidden;

    /** 本人未读数（撤回/删除/阅读后以 SQL 重算为准）。 */
    private Long unreadCount;

    /** 本人视角最后消息时间（会话排序）。 */
    private LocalDateTime lastMessageAt;

    public boolean hidden() {
        return isHidden != null && isHidden == 1;
    }
}
