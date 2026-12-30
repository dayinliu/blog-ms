package com.blog.interaction.dm.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.interaction.dm.entity.DmMember;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

/**
 * 私信成员 Mapper（DM v1.0 §2.4/§2.6/§4.2）：收件箱、清除水位、未读重算与覆盖索引 idx_dm_inbox。
 */
@Mapper
public interface DmMemberMapper extends BaseMapper<DmMember> {

    @Select("SELECT conversation_id, user_id, peer_id, last_read_id, cleared_up_to_id, is_hidden, "
            + "unread_count, last_message_at FROM dm_member WHERE conversation_id = #{conversationId} AND user_id = #{userId}")
    DmMember selectOneRow(@Param("conversationId") long conversationId, @Param("userId") long userId);

    @Select("SELECT conversation_id, user_id, peer_id, last_read_id, cleared_up_to_id, is_hidden, "
            + "unread_count, last_message_at FROM dm_member WHERE conversation_id = #{conversationId} AND user_id = #{userId} FOR UPDATE")
    DmMember lockOneRow(@Param("conversationId") long conversationId, @Param("userId") long userId);

    @Select("SELECT conversation_id, user_id, peer_id, last_read_id, cleared_up_to_id, is_hidden, "
            + "unread_count, last_message_at FROM dm_member WHERE conversation_id = #{conversationId} ORDER BY user_id FOR UPDATE")
    List<DmMember> lockByConversationAsc(@Param("conversationId") long conversationId);

    /**
     * 收件箱分页（PRIMARY / STRANGER 分组由 stranger 开关切换），游标绑定当前用户与分组。
     * STRANGER = 未解锁 AND 本人未关注对端 AND 本人未发过 AND 对端发过；仅未隐藏且有消息的会话。
     */
    @Select("<script>"
            + "SELECT m.conversation_id AS conversationId, m.user_id AS userId, m.peer_id AS peerId, "
            + "m.last_read_id AS lastReadId, m.cleared_up_to_id AS clearedUpToId, m.is_hidden AS isHidden, "
            + "m.unread_count AS unreadCount, m.last_message_at AS lastMessageAt, "
            + "c.unlocked_at AS convUnlockedAt, c.lo_first_sent_at AS loFirstSentAt, c.hi_first_sent_at AS hiFirstSentAt, "
            + "c.last_message_id AS convLastMessageId, c.user_lo AS userLo, c.user_hi AS userHi "
            + "FROM dm_member m JOIN dm_conversation c ON c.id = m.conversation_id "
            + "WHERE m.user_id = #{userId} AND m.is_hidden = 0 AND m.last_message_at IS NOT NULL "
            + "AND <choose>"
            + "<when test='stranger'>"
            + "c.unlocked_at IS NULL "
            + "AND (CASE WHEN c.user_lo = #{userId} THEN c.lo_first_sent_at ELSE c.hi_first_sent_at END) IS NULL "
            + "AND (CASE WHEN c.user_lo = #{userId} THEN c.hi_first_sent_at ELSE c.lo_first_sent_at END) IS NOT NULL "
            + "AND NOT EXISTS (SELECT 1 FROM user_follow f WHERE f.follower_id = #{userId} AND f.following_id = m.peer_id) "
            + "</when>"
            + "<otherwise> (c.unlocked_at IS NOT NULL "
            + "OR (CASE WHEN c.user_lo = #{userId} THEN c.lo_first_sent_at ELSE c.hi_first_sent_at END) IS NOT NULL "
            + "OR EXISTS (SELECT 1 FROM user_follow f WHERE f.follower_id = #{userId} AND f.following_id = m.peer_id) "
            + "OR (CASE WHEN c.user_lo = #{userId} THEN c.hi_first_sent_at ELSE c.lo_first_sent_at END) IS NULL) "
            + "</otherwise>"
            + "</choose> "
            + "AND (#{cursorAt} IS NULL OR m.last_message_at &lt; #{cursorAt} "
            + "OR (m.last_message_at = #{cursorAt} AND m.conversation_id &lt; #{cursorId})) "
            + "ORDER BY m.last_message_at DESC, m.conversation_id DESC LIMIT #{limit}"
            + "</script>")
    List<Map<String, Object>> selectInboxPage(@Param("userId") long userId,
                                              @Param("stranger") boolean stranger,
                                              @Param("cursorAt") String cursorAt,
                                              @Param("cursorId") Long cursorId,
                                              @Param("limit") int limit);

    /** 本人全部未隐藏成员行 + 分组判定所需会话字段（未读汇总在 Java 侧分组求和）。 */
    @Select("SELECT m.conversation_id AS conversationId, m.peer_id AS peerId, m.unread_count AS unreadCount, "
            + "c.unlocked_at AS convUnlockedAt, c.lo_first_sent_at AS loFirstSentAt, c.hi_first_sent_at AS hiFirstSentAt, "
            + "c.user_lo AS userLo, c.user_hi AS userHi "
            + "FROM dm_member m JOIN dm_conversation c ON c.id = m.conversation_id "
            + "WHERE m.user_id = #{userId} AND m.is_hidden = 0 AND m.last_message_at IS NOT NULL")
    List<Map<String, Object>> selectVisibleMemberViews(@Param("userId") long userId);

    /** 单侧删除：仅推进本人水位（GREATEST 幂等），已读同步推进，未读清零，隐藏会话。 */
    @Update("UPDATE dm_member SET cleared_up_to_id = GREATEST(cleared_up_to_id, #{lastMessageId}), "
            + "last_read_id = GREATEST(last_read_id, #{lastMessageId}), unread_count = 0, is_hidden = 1 "
            + "WHERE conversation_id = #{conversationId} AND user_id = #{userId}")
    int clearConversation(@Param("conversationId") long conversationId,
                          @Param("userId") long userId,
                          @Param("lastMessageId") long lastMessageId);

    /** 新消息重现本人会话（仅当新消息越过本人清除水位）。 */
    @Update("UPDATE dm_member SET is_hidden = 0 WHERE conversation_id = #{conversationId} AND user_id = #{userId} "
            + "AND #{newMessageId} > cleared_up_to_id")
    int unhideIfNewerThanClearMark(@Param("conversationId") long conversationId,
                                   @Param("userId") long userId,
                                   @Param("newMessageId") long newMessageId);

    /** 单调推进阅读游标并按 SQL 重算未读（并发最终真值；调用方需持成员行锁或保证 effectiveLastReadId 单调）。 */
    @Update("UPDATE dm_member SET last_read_id = GREATEST(last_read_id, #{effectiveLastReadId}), unread_count = ("
            + "SELECT COUNT(*) FROM dm_message msg WHERE msg.conversation_id = #{conversationId} "
            + "AND msg.recipient_id = #{userId} AND msg.recalled_at IS NULL "
            + "AND msg.id > GREATEST(last_read_id, #{effectiveLastReadId}, cleared_up_to_id)) "
            + "WHERE conversation_id = #{conversationId} AND user_id = #{userId}")
    int markReadAndRecount(@Param("conversationId") long conversationId,
                           @Param("userId") long userId,
                           @Param("effectiveLastReadId") long effectiveLastReadId);

    /** 按 SQL 重算本人未读（撤回/新消息后保持与数据库真值严格一致，绝不出现负数）。 */
    @Update("UPDATE dm_member SET unread_count = ("
            + "SELECT COUNT(*) FROM dm_message msg WHERE msg.conversation_id = #{conversationId} "
            + "AND msg.recipient_id = #{userId} AND msg.recalled_at IS NULL "
            + "AND msg.id > GREATEST(last_read_id, cleared_up_to_id)) "
            + "WHERE conversation_id = #{conversationId} AND user_id = #{userId}")
    int recountUnread(@Param("conversationId") long conversationId,
                      @Param("userId") long userId);

    /** 幂等创建成员行（首次建会话时）。 */
    @org.apache.ibatis.annotations.Insert("INSERT IGNORE INTO dm_member(conversation_id, user_id, peer_id, last_read_id, "
            + "cleared_up_to_id, is_hidden, unread_count, last_message_at) "
            + "VALUES(#{conversationId}, #{userId}, #{peerId}, 0, 0, 0, 0, NULL)")
    int insertIgnoreMember(@Param("conversationId") long conversationId,
                           @Param("userId") long userId,
                           @Param("peerId") long peerId);

    /** 更新本人视角的会话最后消息时间。 */
    @Update("UPDATE dm_member SET last_message_at = #{lastMessageAt} "
            + "WHERE conversation_id = #{conversationId} AND user_id = #{userId}")
    int updateLastMessageAt(@Param("conversationId") long conversationId,
                            @Param("userId") long userId,
                            @Param("lastMessageAt") java.time.LocalDateTime lastMessageAt);
}
