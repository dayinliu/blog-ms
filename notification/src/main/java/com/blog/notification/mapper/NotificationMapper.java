package com.blog.notification.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.notification.entity.Notification;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 站内信 Mapper（契约 v2.0）。
 *
 * <p>分页用自定义 LIMIT/OFFSET + COUNT SQL（未启用 PaginationInnerInterceptor，
 * 原因见 MybatisPlusConfig）；无逻辑删除列，读侧直接全表条件查询。
 * category 筛选通过传入已解析好的 type 集合实现（service 层负责映射）。</p>
 */
public interface NotificationMapper extends BaseMapper<Notification> {

    /** 当前用户通知列表，时间倒序（同秒按 id 倒序稳定排序）；types 为空时查全量。 */
    @Select("<script>SELECT * FROM notification WHERE user_id = #{userId}"
            + "<if test='types != null and types.size() > 0'>"
            + " AND type IN <foreach item='t' collection='types' open='(' separator=',' close=')'>#{t}</foreach>"
            + "</if>"
            + " ORDER BY created_at DESC, id DESC LIMIT #{offset}, #{size}</script>")
    List<Notification> selectPageByUser(@Param("offset") long offset,
                                        @Param("size") int size,
                                        @Param("userId") Long userId,
                                        @Param("types") List<String> types);

    @Select("<script>SELECT COUNT(*) FROM notification WHERE user_id = #{userId}"
            + "<if test='types != null and types.size() > 0'>"
            + " AND type IN <foreach item='t' collection='types' open='(' separator=',' close=')'>#{t}</foreach>"
            + "</if></script>")
    long countByUser(@Param("userId") Long userId, @Param("types") List<String> types);

    @Select("SELECT COUNT(*) FROM notification WHERE user_id = #{userId} AND is_read = 0")
    long countUnread(@Param("userId") Long userId);

    /**
     * 幂等键查询（契约 v2.0）：senderId 非空时按 (userId, type, refId, senderId) 四元组判断，
     * 保证用户 A 与用户 B 分别点赞同一篇文章时互不去重；senderId 为 NULL 时按
     * (userId, type, refId) 三元组判断（与 v1.0 存量行为兼容）。
     */
    @Select("<script>SELECT * FROM notification WHERE user_id = #{userId} AND type = #{type} AND ref_id = #{refId}"
            + "<if test='senderId != null'> AND sender_id = #{senderId}</if>"
            + " LIMIT 1</script>")
    Notification selectByIdempotencyKey(@Param("userId") Long userId,
                                        @Param("type") String type,
                                        @Param("refId") Long refId,
                                        @Param("senderId") Long senderId);

    /**
     * 二级幂等键查询（v2.1）：按 (userId, eventId) 查询事件是否已写入过通知，
     * 供 article.takedown 消费在 eventId 非空时优先去重（同一文章多轮下架
     * 各携带新 eventId，同 eventId 重放命中即跳过）。
     */
    @Select("SELECT * FROM notification WHERE user_id = #{userId} AND event_id = #{eventId} LIMIT 1")
    Notification selectByUserEvent(@Param("userId") Long userId, @Param("eventId") String eventId);

    /** 单条已读：带 user_id 条件防止越权（权限校验在 service 层）。 */
    @Update("UPDATE notification SET is_read = 1 WHERE id = #{id} AND user_id = #{userId}")
    int markRead(@Param("id") Long id, @Param("userId") Long userId);

    /** 全部已读：只处理未读行。 */
    @Update("UPDATE notification SET is_read = 1 WHERE user_id = #{userId} AND is_read = 0")
    int markAllRead(@Param("userId") Long userId);
}
