-- interaction_db · interaction-service（契约 v2.0，Lead 维护）
CREATE DATABASE IF NOT EXISTS interaction_db DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
USE interaction_db;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `article_like` (
  `id`         BIGINT   NOT NULL AUTO_INCREMENT,
  `user_id`    BIGINT   NOT NULL COMMENT '点赞用户ID',
  `article_id` BIGINT   NOT NULL COMMENT '文章ID',
  `author_id`  BIGINT   NOT NULL COMMENT '文章作者ID',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_article` (`user_id`, `article_id`),
  KEY `idx_article` (`article_id`),
  KEY `idx_author` (`author_id`)
) ENGINE=InnoDB COMMENT='文章点赞';

CREATE TABLE IF NOT EXISTS `article_favorite` (
  `id`         BIGINT   NOT NULL AUTO_INCREMENT,
  `user_id`    BIGINT   NOT NULL COMMENT '收藏用户ID',
  `article_id` BIGINT   NOT NULL COMMENT '文章ID',
  `author_id`  BIGINT   NOT NULL COMMENT '文章作者ID',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_article` (`user_id`, `article_id`),
  KEY `idx_article` (`article_id`),
  KEY `idx_user_created` (`user_id`, `created_at`)
) ENGINE=InnoDB COMMENT='文章收藏';

CREATE TABLE IF NOT EXISTS `user_follow` (
  `id`           BIGINT   NOT NULL AUTO_INCREMENT,
  `follower_id`  BIGINT   NOT NULL COMMENT '关注者（粉丝）ID',
  `following_id` BIGINT   NOT NULL COMMENT '被关注作者ID',
  `created_at`   DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_follower_following` (`follower_id`, `following_id`),
  KEY `idx_following_created` (`following_id`, `created_at`),
  KEY `idx_follower_created` (`follower_id`, `created_at`)
) ENGINE=InnoDB COMMENT='用户关注关系';

CREATE TABLE IF NOT EXISTS `content_report` (
  `id`               BIGINT       NOT NULL AUTO_INCREMENT,
  `reporter_id`      BIGINT       NOT NULL COMMENT '举报人ID',
  `target_type`      VARCHAR(16)  NOT NULL COMMENT 'ARTICLE/COMMENT',
  `target_id`        BIGINT       NOT NULL COMMENT '被举报文章或评论ID',
  `target_author_id` BIGINT       DEFAULT NULL COMMENT '被举报内容作者ID',
  `target_snippet`   VARCHAR(255) DEFAULT NULL COMMENT '被举报内容标题/摘要快照',
  `reason_type`      VARCHAR(32)  NOT NULL COMMENT 'SPAM/ABUSE/ILLEGAL/PLAGIARISM/OTHER',
  `reason_detail`    VARCHAR(500) DEFAULT NULL COMMENT '举报补充说明',
  `status`           VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/PROCESSING/RESOLVED/DISMISSED',
  `claim_token`      VARCHAR(64)  DEFAULT NULL COMMENT '处置抢占令牌（防并发与迟到请求干扰）',
  `claimed_at`       DATETIME     DEFAULT NULL COMMENT '抢占时间（超时自动可重抢占）',
  `handle_action`    VARCHAR(32)  DEFAULT NULL COMMENT 'NONE/DISMISS/TAKEDOWN_ARTICLE/HIDE_COMMENT/BAN_USER/TAKEDOWN_AND_BAN/HIDE_AND_BAN',
  `handle_note`      VARCHAR(255) DEFAULT NULL COMMENT '管理员处理备注',
  `handler_id`       BIGINT       DEFAULT NULL COMMENT '处理管理员ID',
  `handled_at`       DATETIME     DEFAULT NULL COMMENT '处理时间',
  `created_at`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_status_created` (`status`, `created_at`),
  KEY `idx_target` (`target_type`, `target_id`),
  KEY `idx_reporter_target` (`reporter_id`, `target_type`, `target_id`, `status`)
) ENGINE=InnoDB COMMENT='内容举报记录';
