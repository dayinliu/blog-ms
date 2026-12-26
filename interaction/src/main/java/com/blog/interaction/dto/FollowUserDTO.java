package com.blog.interaction.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 关注/粉丝列表条目（契约 v2.0 §3.3）：用户资料经 UserClient.batchGetByIds 补齐，
 * followed 表示当前查看者是否已关注该条目用户（未登录恒 false）。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class FollowUserDTO {

    private Long userId;

    private String username;

    private String nickname;

    private String avatarUrl;

    private String bio;

    private Boolean followed;

    /** 该用户与被查看者建立关注关系的时间。 */
    private LocalDateTime followedAt;
}
