package com.blog.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 用户表实体，对应 user_db.user（契约 v2.0，结构由 docker/db/init/user_db.sql 定义）。 */
@Data
@TableName("`user`")
public class User {

    /** 账号状态：正常。 */
    public static final String STATUS_ACTIVE = "ACTIVE";
    /** 账号状态：已封禁。 */
    public static final String STATUS_BANNED = "BANNED";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String username;

    /** BCrypt 哈希，任何接口不得外泄。 */
    private String password;

    private String nickname;

    private String avatarUrl;

    private String bio;

    /** USER / ADMIN */
    private String role;

    /** ACTIVE / BANNED（契约 v2.0 新增）。 */
    private String status;

    /** 封禁原因（契约 v2.0 新增，仅本人/管理员接口返回）。 */
    private String banReason;

    /** 封禁时间（契约 v2.0 新增，仅本人/管理员接口返回）。 */
    private LocalDateTime bannedAt;

    /** 权限版本（角色变更/封禁原子递增，与 JWT tv 声明比对实现并发降权与吊销强一致）。 */
    private Integer tokenVersion;

    /** 逻辑删除（MyBatis-Plus 自动过滤）。 */
    @TableLogic
    private Integer deleted;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
