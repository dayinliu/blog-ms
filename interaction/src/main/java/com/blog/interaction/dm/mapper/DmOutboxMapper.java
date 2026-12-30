package com.blog.interaction.dm.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.interaction.dm.entity.DmOutbox;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 私信事件 outbox Mapper（DM v1.0 §7.8）：提交后可靠投递，重试索引 idx_dm_pending。 */
@Mapper
public interface DmOutboxMapper extends BaseMapper<DmOutbox> {

    @Select("SELECT id, event_id, event_type, conversation_id, message_id, recipient_id, created_at, "
            + "next_attempt_at, attempts, published_at FROM dm_outbox "
            + "WHERE published_at IS NULL AND next_attempt_at <= #{now} ORDER BY id LIMIT #{limit}")
    List<DmOutbox> selectDue(@Param("now") LocalDateTime now, @Param("limit") int limit);

    /** 多实例短租约抢占（降低重复投递，保证至少一次）。 */
    @Update("UPDATE dm_outbox SET next_attempt_at = #{leaseUntil} "
            + "WHERE id = #{id} AND published_at IS NULL AND next_attempt_at <= #{now}")
    int claimLease(@Param("id") long id, @Param("now") LocalDateTime now, @Param("leaseUntil") LocalDateTime leaseUntil);

    /** 投递成功标记（仅未发布行可被标记，防并发重复投递覆盖）。 */
    @Update("UPDATE dm_outbox SET published_at = #{now} WHERE id = #{id} AND published_at IS NULL")
    int markPublished(@Param("id") long id, @Param("now") LocalDateTime now);

    /** 投递失败：次数 +1，指数退避（1/2/4/8/16/30 秒封顶）+ 300ms 内随机抖动。 */
    @Update("UPDATE dm_outbox SET attempts = attempts + 1, next_attempt_at = #{nextAttemptAt} "
            + "WHERE id = #{id} AND published_at IS NULL")
    int markRetry(@Param("id") long id, @Param("nextAttemptAt") LocalDateTime nextAttemptAt);
}
