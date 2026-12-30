package com.blog.interaction.dm.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.interaction.dm.entity.DmBlock;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/** 私信拉黑 Mapper（DM v1.0 §2.5.3）。 */
@Mapper
public interface DmBlockMapper extends BaseMapper<DmBlock> {

    /** 任一方向存在拉黑即命中（双向禁止发送/关注）。 */
    @Select("SELECT COUNT(*) FROM dm_block WHERE (blocker_id = #{a} AND blocked_id = #{b}) "
            + "OR (blocker_id = #{b} AND blocked_id = #{a})")
    long countEitherDirection(@Param("a") long a, @Param("b") long b);

    @Select("SELECT COUNT(*) FROM dm_block WHERE blocker_id = #{blockerId} AND blocked_id = #{blockedId}")
    long countOneDirection(@Param("blockerId") long blockerId, @Param("blockedId") long blockedId);

    /** 幂等插入（双列主键冲突返回 0）。 */
    @Insert("INSERT IGNORE INTO dm_block(blocker_id, blocked_id) VALUES(#{blockerId}, #{blockedId})")
    int insertIgnore(@Param("blockerId") long blockerId, @Param("blockedId") long blockedId);

    /** 本人拉黑列表（游标：created_at + blocked_id 联合倒序），limitPlusOne 探测 hasMore。 */
    @Select("SELECT blocked_id AS blockedId, created_at AS createdAt FROM dm_block WHERE blocker_id = #{userId} "
            + "AND (#{cursorAt} IS NULL OR created_at < #{cursorAt} OR (created_at = #{cursorAt} AND blocked_id < #{cursorId})) "
            + "ORDER BY created_at DESC, blocked_id DESC LIMIT #{limit}")
    List<Map<String, Object>> selectBlockedPage(@Param("userId") long userId,
                                                @Param("cursorAt") String cursorAt,
                                                @Param("cursorId") Long cursorId,
                                                @Param("limit") int limit);
}
