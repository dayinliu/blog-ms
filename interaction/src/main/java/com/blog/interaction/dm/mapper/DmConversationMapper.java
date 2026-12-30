package com.blog.interaction.dm.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.interaction.dm.entity.DmConversation;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 私信会话 Mapper（DM v1.0 §2.5.3）：用户对首次创建用 (user_lo,user_hi) 唯一键 + INSERT IGNORE
 * + 当前读 FOR UPDATE，短事务内有限次死锁重试由服务层完成。
 */
@Mapper
public interface DmConversationMapper extends BaseMapper<DmConversation> {

    @Select("SELECT id, user_lo, user_hi, lo_first_sent_at, hi_first_sent_at, unlocked_at, "
            + "last_message_id, last_message_at, created_at, updated_at "
            + "FROM dm_conversation WHERE user_lo = #{lo} AND user_hi = #{hi}")
    DmConversation selectByPair(@Param("lo") long lo, @Param("hi") long hi);

    /** 用户对排他锁（发送/关注/拉黑/阅读/删除/撤回统一锁顺序头）。 */
    @Select("SELECT id, user_lo, user_hi, lo_first_sent_at, hi_first_sent_at, unlocked_at, "
            + "last_message_id, last_message_at, created_at, updated_at "
            + "FROM dm_conversation WHERE user_lo = #{lo} AND user_hi = #{hi} FOR UPDATE")
    DmConversation lockByPair(@Param("lo") long lo, @Param("hi") long hi);

    @Select("SELECT id, user_lo, user_hi, lo_first_sent_at, hi_first_sent_at, unlocked_at, "
            + "last_message_id, last_message_at, created_at, updated_at "
            + "FROM dm_conversation WHERE id = #{id} FOR UPDATE")
    DmConversation lockById(@Param("id") long id);

    /** 并发缺失建行：唯一键冲突返回 0，随后重新当前读。 */
    @Insert("INSERT IGNORE INTO dm_conversation(user_lo, user_hi) VALUES(#{lo}, #{hi})")
    int insertIgnore(@Param("lo") long lo, @Param("hi") long hi);

    /** 记录发送方首次发送时间（COALESCE 防覆盖）、可选永久解锁及最新消息指针。 */
    @org.apache.ibatis.annotations.Update("UPDATE dm_conversation SET "
            + "lo_first_sent_at = CASE WHEN user_lo = #{senderId} AND lo_first_sent_at IS NULL THEN #{now} ELSE lo_first_sent_at END, "
            + "hi_first_sent_at = CASE WHEN user_hi = #{senderId} AND hi_first_sent_at IS NULL THEN #{now} ELSE hi_first_sent_at END, "
            + "unlocked_at = CASE WHEN #{persistUnlock} AND unlocked_at IS NULL THEN #{now} ELSE unlocked_at END, "
            + "last_message_id = #{messageId}, last_message_at = #{now} "
            + "WHERE id = #{conversationId}")
    int recordMessageSent(@Param("conversationId") long conversationId,
                          @Param("senderId") long senderId,
                          @Param("messageId") long messageId,
                          @Param("now") java.time.LocalDateTime now,
                          @Param("persistUnlock") boolean persistUnlock);

    /** 精确 WAIT_B（或镜像 WAIT_A）回关时持久化永久解锁（绝不覆写已有 unlocked_at）。 */
    @org.apache.ibatis.annotations.Update("UPDATE dm_conversation "
            + "SET unlocked_at = CURRENT_TIMESTAMP(3) "
            + "WHERE id = #{conversationId} AND unlocked_at IS NULL")
    int unlockIfLocked(@Param("conversationId") long conversationId);

    /** 数据库同源毫秒当前时间（用于创建消息/过期时间/撤回对齐）。 */
    @Select("SELECT CURRENT_TIMESTAMP(3)")
    java.time.LocalDateTime currentDbTime();
}
