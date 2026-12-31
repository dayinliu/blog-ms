-- notification_db · notification-service（契约 v2.0，Lead 维护）
CREATE DATABASE IF NOT EXISTS notification_db DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
USE notification_db;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `notification` (
  `id`         BIGINT        NOT NULL AUTO_INCREMENT,
  `user_id`    BIGINT        NOT NULL COMMENT '收件人',
  `sender_id`  BIGINT        DEFAULT NULL COMMENT '触发者用户ID',
  `type`       VARCHAR(30)   NOT NULL COMMENT 'COMMENT/REPLY/LIKE/FAVORITE/FOLLOW/ARTICLE/TAKEDOWN/REPORT_RESULT/SYSTEM',
  `title`      VARCHAR(255)  NOT NULL,
  `content`    VARCHAR(1000) DEFAULT NULL,
  `ref_id`     BIGINT        DEFAULT NULL COMMENT '关联对象 id（评论/文章/用户/举报）',
  `ref_type`   VARCHAR(20)   DEFAULT NULL COMMENT 'ARTICLE/COMMENT/USER/REPORT',
  `event_id`   VARCHAR(64)   DEFAULT NULL COMMENT '来源事件唯一标识（v2.1，二次下架幂等去重用）',
  `is_read`    TINYINT       NOT NULL DEFAULT 0,
  `created_at` DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_event` (`user_id`, `event_id`),
  KEY `idx_user_read` (`user_id`, `is_read`, `created_at`),
  KEY `idx_user_type_ref` (`user_id`, `type`, `ref_id`, `sender_id`)
) ENGINE=InnoDB COMMENT='站内信';
