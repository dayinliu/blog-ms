-- H2 测试表结构：与 docker/db/init/user_db.sql 等价（契约 v2.0，去掉 MySQL 专有语法）
CREATE TABLE IF NOT EXISTS `user` (
  `id`          BIGINT       NOT NULL AUTO_INCREMENT,
  `username`    VARCHAR(50)  NOT NULL,
  `password`    VARCHAR(100) NOT NULL,
  `nickname`    VARCHAR(50)  DEFAULT NULL,
  `avatar_url`  VARCHAR(255) DEFAULT NULL,
  `bio`         VARCHAR(255) DEFAULT NULL,
  `role`        VARCHAR(10)  NOT NULL DEFAULT 'USER',
  `status`      VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
  `ban_reason`    VARCHAR(255) DEFAULT NULL,
  `banned_at`     DATETIME     DEFAULT NULL,
  `token_version` INT          NOT NULL DEFAULT 1,
  `deleted`       TINYINT      NOT NULL DEFAULT 0,
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  CONSTRAINT uk_username UNIQUE (`username`)
);
