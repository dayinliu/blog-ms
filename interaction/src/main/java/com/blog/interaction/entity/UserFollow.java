package com.blog.interaction.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 用户关注关系表（interaction_db.user_follow，契约 v2.0 §2.6）。uk_follower_following 保证不重复关注。 */
@Data
@TableName("user_follow")
public class UserFollow {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 关注者（粉丝）ID。 */
    private Long followerId;

    /** 被关注作者 ID。 */
    private Long followingId;

    private LocalDateTime createdAt;
}
