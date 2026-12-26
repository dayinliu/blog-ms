-- comment_db · comment-service（契约 v2.0，Lead 维护）
CREATE DATABASE IF NOT EXISTS comment_db DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
USE comment_db;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `comment` (
  `id`               BIGINT        NOT NULL AUTO_INCREMENT,
  `article_id`       BIGINT        NOT NULL,
  `parent_id`        BIGINT        DEFAULT NULL COMMENT '顶级为 NULL',
  `reply_to_user_id` BIGINT        DEFAULT NULL COMMENT '被回复的用户ID',
  `user_id`          BIGINT        NOT NULL,
  `content`          VARCHAR(1000) NOT NULL,
  `status`           VARCHAR(16)   NOT NULL DEFAULT 'APPROVED' COMMENT 'APPROVED/REJECTED/PENDING',
  `deleted`          TINYINT       NOT NULL DEFAULT 0,
  `created_at`       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_article_status` (`article_id`, `status`, `created_at`),
  KEY `idx_parent` (`parent_id`),
  KEY `idx_user` (`user_id`)
) ENGINE=InnoDB COMMENT='评论';
