package com.blog.contract.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 用户权威实时鉴权态（内部接口 /internal/user/{id}/auth-state 专用，网关缓存未命中或 Redis 异常时回源核验）。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class UserAuthStateDTO {

    private Long userId;

    /** ACTIVE / BANNED */
    private String status;

    /** USER / ADMIN */
    private String role;

    /** 数据库持久化权限版本（角色变更/封禁递增）。 */
    private Integer tokenVersion;

    /** 封禁原因（仅 BANNED 时有值）。 */
    private String banReason;
}
