package com.blog.interaction.dm.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.interaction.dm.entity.DmMedia;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/** 私信媒体 Mapper（DM v1.0 §6.5）：TEMP→BOUND 条件更新必须恰好影响 1 行。 */
@Mapper
public interface DmMediaMapper extends BaseMapper<DmMedia> {

    /**
     * 单库事务内绑定：校验上传者、指定接收者、TEMP 状态与未过期（数据库当前时间严格早于 expires_at）。
     * 受影响行数必须为 1，否则拒绝发送。
     */
    @Update("UPDATE dm_media SET status = 'BOUND', expires_at = NULL "
            + "WHERE id = #{id} AND uploader_id = #{uploaderId} AND peer_id = #{peerId} "
            + "AND status = 'TEMP' AND expires_at > CURRENT_TIMESTAMP(3)")
    int bindIfTempAndUnexpired(@Param("id") long id,
                               @Param("uploaderId") long uploaderId,
                               @Param("peerId") long peerId);

    /** 锁定单条媒体行（发送绑定 / 过期清理并发安全）。 */
    @Select("SELECT id, object_key, uploader_id, peer_id, content_type, size_bytes, status, expires_at, created_at "
            + "FROM dm_media WHERE id = #{id} FOR UPDATE")
    DmMedia lockById(@Param("id") long id);

    /** 到期 TEMP 扫描（临时对象清理任务）。 */
    @Select("SELECT id, object_key, uploader_id, peer_id, content_type, size_bytes, status, expires_at, created_at "
            + "FROM dm_media WHERE status = 'TEMP' AND expires_at <= CURRENT_TIMESTAMP(3) ORDER BY id LIMIT #{limit}")
    List<DmMedia> selectExpiredTemp(@Param("limit") int limit);

    /** 清理任务核实锁定仍过期 TEMP（短事务内调用）。 */
    @Select("SELECT id, object_key, uploader_id, peer_id, content_type, size_bytes, status, expires_at, created_at "
            + "FROM dm_media WHERE id = #{id} AND status = 'TEMP' AND expires_at <= CURRENT_TIMESTAMP(3) FOR UPDATE")
    DmMedia lockIfExpiredTemp(@Param("id") long id);

    /** 清理任务删除元数据（仍保持 TEMP 且已过期的行才可删，防误删并发绑定中的行）。 */
    @org.apache.ibatis.annotations.Delete("DELETE FROM dm_media WHERE id = #{id} AND status = 'TEMP' AND expires_at <= CURRENT_TIMESTAMP(3)")
    int deleteIfStillExpiredTemp(@Param("id") long id);
}
