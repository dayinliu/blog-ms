package com.blog.interaction.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.interaction.entity.UserFollow;

/** 用户关注 Mapper：通用 CRUD 走 BaseMapper（唯一键 uk_follower_following 保证幂等）。 */
public interface UserFollowMapper extends BaseMapper<UserFollow> {
}
