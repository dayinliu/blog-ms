package com.blog.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.user.entity.User;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** user 表 Mapper（逻辑删除由 @TableLogic 自动处理）。 */
public interface UserMapper extends BaseMapper<User> {

    /**
     * 降级管理员前在事务内加行锁查全部在任（ACTIVE）管理员 ID，消除最后管理员降级 TOCTOU 竞态。
     * P1-3：仅统计 status = 'ACTIVE' 的在任管理员，避免存在已封禁 ADMIN 时误判仍有在任管理员。
     */
    @Select("SELECT id FROM `user` WHERE role = 'ADMIN' AND status = 'ACTIVE' AND deleted = 0 FOR UPDATE")
    List<Long> selectAdminIdsForUpdate();

    /**
     * P1-3：事务内按主键加行锁读取权威用户记录（FOR UPDATE 当前读），
     * 供 updateRole / ban / unban 在锁内完成校验、更新与 Redis 同步，消除并发状态分裂。
     */
    @Select("SELECT * FROM `user` WHERE id = #{id} AND deleted = 0 FOR UPDATE")
    User selectByIdForUpdate(@Param("id") long id);
}
