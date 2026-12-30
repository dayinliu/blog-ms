package com.blog.interaction.dm.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.interaction.dm.entity.DmMessage;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/** 私信消息 Mapper（DM v1.0 §4.3/§5.1）：历史/补偿分页、幂等查询、数据库同源时间撤回。 */
@Mapper
public interface DmMessageMapper extends BaseMapper<DmMessage> {

    @Select("SELECT id, conversation_id, sender_id, recipient_id, client_msg_id, request_digest, "
            + "msg_type, text_body, media_id, created_at, recalled_at FROM dm_message "
            + "WHERE sender_id = #{senderId} AND client_msg_id = #{clientMsgId}")
    DmMessage selectByClientMsgId(@Param("senderId") long senderId, @Param("clientMsgId") String clientMsgId);

    /** 当前读锁定单条消息（撤回 / MESSAGE 举报并发安全）。 */
    @Select("SELECT id, conversation_id, sender_id, recipient_id, client_msg_id, request_digest, "
            + "msg_type, text_body, media_id, created_at, recalled_at FROM dm_message WHERE id = #{id} FOR UPDATE")
    DmMessage lockById(@Param("id") long id);

    /** 本人清除水位之后最近一条可见消息（会话摘要）。 */
    @Select("SELECT id, conversation_id, sender_id, recipient_id, client_msg_id, request_digest, "
            + "msg_type, text_body, media_id, created_at, recalled_at FROM dm_message "
            + "WHERE conversation_id = #{conversationId} AND id > #{clearedUpToId} "
            + "ORDER BY id DESC LIMIT 1")
    DmMessage selectLastVisible(@Param("conversationId") long conversationId, @Param("clearedUpToId") long clearedUpToId);

    /** 历史分页（倒序取数，前端按时间正序展示）；游标必须属于当前会话（服务层校验）。 */
    @Select("SELECT m.id, m.conversation_id, m.sender_id, m.recipient_id, m.client_msg_id, m.request_digest, "
            + "m.msg_type, m.text_body, m.media_id, m.created_at, m.recalled_at "
            + "FROM dm_message m JOIN dm_member mm ON mm.conversation_id = m.conversation_id AND mm.user_id = #{userId} "
            + "WHERE m.conversation_id = #{conversationId} AND mm.is_hidden = 0 "
            + "AND m.id > mm.cleared_up_to_id AND (#{beforeId} IS NULL OR m.id < #{beforeId}) "
            + "ORDER BY m.id DESC LIMIT #{limit}")
    List<DmMessage> selectHistoryPage(@Param("conversationId") long conversationId,
                                      @Param("userId") long userId,
                                      @Param("beforeId") Long beforeId,
                                      @Param("limit") int limit);

    /** 断线补偿分页（正序取数，连续拉取至 hasMore=false）。 */
    @Select("SELECT m.id, m.conversation_id, m.sender_id, m.recipient_id, m.client_msg_id, m.request_digest, "
            + "m.msg_type, m.text_body, m.media_id, m.created_at, m.recalled_at "
            + "FROM dm_message m JOIN dm_member mm ON mm.conversation_id = m.conversation_id AND mm.user_id = #{userId} "
            + "WHERE m.conversation_id = #{conversationId} AND mm.is_hidden = 0 "
            + "AND m.id > mm.cleared_up_to_id AND m.id > #{afterId} "
            + "ORDER BY m.id ASC LIMIT #{limit}")
    List<DmMessage> selectCompensationPage(@Param("conversationId") long conversationId,
                                           @Param("userId") long userId,
                                           @Param("afterId") long afterId,
                                           @Param("limit") int limit);

    /**
     * 数据库同源毫秒时间撤回：120000ms 允许、120001ms 拒绝；并发/重复仅一次状态变化。
     * 返回受影响行数（0 = 已撤回或超时，由服务层区分）。
     */
    @Update("UPDATE dm_message SET recalled_at = CURRENT_TIMESTAMP(3) "
            + "WHERE id = #{id} AND sender_id = #{senderId} AND recalled_at IS NULL "
            + "AND CURRENT_TIMESTAMP(3) <= created_at + INTERVAL 120 SECOND")
    int recallWithin120Seconds(@Param("id") long id, @Param("senderId") long senderId);
}
