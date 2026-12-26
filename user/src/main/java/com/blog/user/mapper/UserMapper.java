package com.blog.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.user.entity.User;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** user 表 Mapper（逻辑删除由 @TableLogic 自动处理）。 */
public interface UserMapper extends BaseMapper<User> {

    /** 降级管理员前在事务内加行锁查全部在任管理员 ID，消除最后管理员降级 TOCTOU 竞态。 */
    @Select("SELECT id FROM `user` WHERE role = 'ADMIN' AND deleted = 0 FOR UPDATE")
    List<Long> selectAdminIdsForUpdate();
}
