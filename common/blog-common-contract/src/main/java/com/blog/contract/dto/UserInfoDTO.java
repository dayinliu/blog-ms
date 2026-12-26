package com.blog.contract.dto;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** 用户信息（契约 v2.0，向下兼容 v1.0）：跨服务传输一律用此 DTO。 */
@Data
@NoArgsConstructor
public class UserInfoDTO {

    private Long id;
    private String username;
    private String nickname;
    private String avatarUrl;
    private String bio;
    private String role;
    private String status;
    private String banReason;
    private LocalDateTime bannedAt;
    private LocalDateTime createdAt;

    /** 兼容 v1.0 7 参构造。 */
    public UserInfoDTO(Long id, String username, String nickname, String avatarUrl,
                       String bio, String role, LocalDateTime createdAt) {
        this.id = id;
        this.username = username;
        this.nickname = nickname;
        this.avatarUrl = avatarUrl;
        this.bio = bio;
        this.role = role;
        this.status = "ACTIVE";
        this.createdAt = createdAt;
    }
}
