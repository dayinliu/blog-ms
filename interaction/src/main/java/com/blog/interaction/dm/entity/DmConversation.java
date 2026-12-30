package com.blog.interaction.dm.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 私信会话（interaction_db.dm_conversation，DM v1.0 §3.2）：唯一有序用户对。 */
@Data
@TableName("dm_conversation")
public class DmConversation {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 用户对较小 ID（lo < hi）。 */
    private Long userLo;

    /** 用户对较大 ID。 */
    private Long userHi;

    /** user_lo 首次成功发送时间；NULL 表示未成功发送。 */
    private LocalDateTime loFirstSentAt;

    /** user_hi 首次成功发送时间；NULL 表示未成功发送。 */
    private LocalDateTime hiFirstSentAt;

    /** 永久解锁时间（任一方成功回复或等待期回关）；NULL 表示未解锁。 */
    private LocalDateTime unlockedAt;

    private Long lastMessageId;

    private LocalDateTime lastMessageAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    /** 指定用户的首次成功发送时间（lo/hi 方向映射）。 */
    public LocalDateTime firstSentAtOf(long userId) {
        return userId == userLo ? loFirstSentAt : hiFirstSentAt;
    }

    /** 指定用户是否已永久解锁。 */
    public boolean isUnlocked() {
        return unlockedAt != null;
    }
}
