-- user_db · user-service（契约 v2.0，Lead 维护）
CREATE DATABASE IF NOT EXISTS user_db DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
USE user_db;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `user` (
  `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  `username`    VARCHAR(50)  NOT NULL COMMENT '登录名，唯一',
  `password`    VARCHAR(100) NOT NULL COMMENT 'BCrypt 哈希',
  `nickname`    VARCHAR(50)  DEFAULT NULL,
  `avatar_url`  VARCHAR(255) DEFAULT NULL,
  `bio`         VARCHAR(255) DEFAULT NULL,
  `role`        VARCHAR(10)  NOT NULL DEFAULT 'USER' COMMENT 'USER/ADMIN',
  `status`      VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/BANNED',
  `ban_reason`    VARCHAR(255) DEFAULT NULL COMMENT '封禁原因',
  `banned_at`     DATETIME     DEFAULT NULL COMMENT '封禁时间',
  `token_version` INT          NOT NULL DEFAULT 1 COMMENT '权限版本（角色变更/封禁递增，防旧JWT复用）',
  `deleted`       TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除',
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_username` (`username`),
  KEY `idx_status` (`status`)
) ENGINE=InnoDB COMMENT='用户';

-- 初始管理员：用户名 admin，密码 admin123（BCrypt 哈希已实测验证，首次登录后请修改）
INSERT INTO `user` (`username`, `password`, `nickname`, `role`, `status`)
SELECT 'admin', '$2a$10$.VWswwv.1G8FBNhaO7um/u/KeI7vpabtHNIBUEhG35Boe/YmhS4KG', '站长', 'ADMIN', 'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM `user` WHERE `username` = 'admin');
