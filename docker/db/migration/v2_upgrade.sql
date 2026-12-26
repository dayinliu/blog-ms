-- ============================================================================
-- blog-ms v1.0 -> v2.0 幂等无损增量迁移脚本
-- 目标：在保留 mysql-data 现有数据的前提下升级 5 个存量库，并创建 interaction_db。
-- 可重复执行，零破坏，零数据丢失。
-- ============================================================================
SET NAMES utf8mb4;

-- ---------- 通用幂等列/索引迁移辅助存储过程（落在 mysql 临时执行后立即清理） ----------
DELIMITER $$

DROP PROCEDURE IF EXISTS `mysql`.`blog_v2_add_col` $$
CREATE PROCEDURE `mysql`.`blog_v2_add_col`(
    IN p_schema VARCHAR(64),
    IN p_table  VARCHAR(64),
    IN p_col    VARCHAR(64),
    IN p_def    TEXT
)
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = p_schema AND TABLE_NAME = p_table AND COLUMN_NAME = p_col
    ) THEN
        SET @sql = CONCAT('ALTER TABLE `', p_schema, '`.`', p_table, '` ADD COLUMN ', p_def);
        PREPARE stmt FROM @sql;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END $$

DROP PROCEDURE IF EXISTS `mysql`.`blog_v2_add_idx` $$
CREATE PROCEDURE `mysql`.`blog_v2_add_idx`(
    IN p_schema VARCHAR(64),
    IN p_table  VARCHAR(64),
    IN p_idx    VARCHAR(64),
    IN p_cols   VARCHAR(255)
)
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA = p_schema AND TABLE_NAME = p_table AND INDEX_NAME = p_idx
    ) THEN
        SET @sql = CONCAT('ALTER TABLE `', p_schema, '`.`', p_table, '` ADD INDEX `', p_idx, '` (', p_cols, ')');
        PREPARE stmt FROM @sql;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END $$

DELIMITER ;

-- ============================================================================
-- 1. user_db 增量变更
-- ============================================================================
CALL `mysql`.`blog_v2_add_col`('user_db', 'user', 'status',
    "`status` VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/BANNED' AFTER `role`");
CALL `mysql`.`blog_v2_add_col`('user_db', 'user', 'ban_reason',
    "`ban_reason` VARCHAR(255) DEFAULT NULL COMMENT '封禁原因' AFTER `status`");
CALL `mysql`.`blog_v2_add_col`('user_db', 'user', 'banned_at',
    "`banned_at` DATETIME DEFAULT NULL COMMENT '封禁时间' AFTER `ban_reason`");
CALL `mysql`.`blog_v2_add_col`('user_db', 'user', 'token_version',
    "`token_version` INT NOT NULL DEFAULT 1 COMMENT '权限版本（角色变更/封禁递增，防旧JWT复用）' AFTER `banned_at`");
CALL `mysql`.`blog_v2_add_idx`('user_db', 'user', 'idx_status', '`status`');

-- ============================================================================
-- 2. article_db 增量变更
-- ============================================================================
ALTER TABLE `article_db`.`article`
    MODIFY COLUMN `status` VARCHAR(20) NOT NULL DEFAULT 'DRAFT'
    COMMENT 'DRAFT/PUBLISHED/OFFLINE/TAKEDOWN/PENDING_REVIEW';

CALL `mysql`.`blog_v2_add_col`('article_db', 'article', 'review_status',
    "`review_status` VARCHAR(20) NOT NULL DEFAULT 'UNREVIEWED' COMMENT 'UNREVIEWED/APPROVED/REJECTED' AFTER `status`");
CALL `mysql`.`blog_v2_add_col`('article_db', 'article', 'takedown_reason',
    "`takedown_reason` VARCHAR(255) DEFAULT NULL COMMENT '管理员违规下架原因' AFTER `review_status`");
CALL `mysql`.`blog_v2_add_col`('article_db', 'article', 'takedown_at',
    "`takedown_at` DATETIME DEFAULT NULL COMMENT '违规下架时间' AFTER `takedown_reason`");
CALL `mysql`.`blog_v2_add_col`('article_db', 'article', 'takedown_by',
    "`takedown_by` BIGINT DEFAULT NULL COMMENT '执行下架的管理员ID' AFTER `takedown_at`");
CALL `mysql`.`blog_v2_add_col`('article_db', 'article', 'like_count',
    "`like_count` BIGINT NOT NULL DEFAULT 0 COMMENT '点赞数（事件同步）' AFTER `view_count`");
CALL `mysql`.`blog_v2_add_col`('article_db', 'article', 'like_count_ver',
    "`like_count_ver` BIGINT NOT NULL DEFAULT 0 COMMENT '点赞数同步版本（防乱序覆盖）' AFTER `like_count`");
CALL `mysql`.`blog_v2_add_col`('article_db', 'article', 'favorite_count',
    "`favorite_count` BIGINT NOT NULL DEFAULT 0 COMMENT '收藏数（事件同步）' AFTER `like_count_ver`");
CALL `mysql`.`blog_v2_add_col`('article_db', 'article', 'favorite_count_ver',
    "`favorite_count_ver` BIGINT NOT NULL DEFAULT 0 COMMENT '收藏数同步版本（防乱序覆盖）' AFTER `favorite_count`");
CALL `mysql`.`blog_v2_add_col`('article_db', 'article', 'comment_count',
    "`comment_count` BIGINT NOT NULL DEFAULT 0 COMMENT '已展示评论数（事件同步）' AFTER `favorite_count_ver`");
CALL `mysql`.`blog_v2_add_col`('article_db', 'article', 'comment_count_ver',
    "`comment_count_ver` BIGINT NOT NULL DEFAULT 0 COMMENT '评论数同步版本（防乱序覆盖）' AFTER `comment_count`");
CALL `mysql`.`blog_v2_add_col`('article_db', 'article', 'published_at',
    "`published_at` DATETIME DEFAULT NULL COMMENT '发布时间' AFTER `comment_count_ver`");

CREATE TABLE IF NOT EXISTS `article_db`.`article_sync_outbox` (
  `id`            BIGINT       NOT NULL AUTO_INCREMENT,
  `article_id`    BIGINT       NOT NULL COMMENT '关联文章ID',
  `routing_key`   VARCHAR(64)  NOT NULL COMMENT 'article.published/updated/deleted/takedown',
  `payload_json`  MEDIUMTEXT   NOT NULL COMMENT 'ArticleEvent JSON 快照',
  `status`        VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/SENT',
  `retry_count`   INT          NOT NULL DEFAULT 0 COMMENT '重试次数',
  `next_retry_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '下次允许重试时间',
  `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_status_next_retry` (`status`, `next_retry_at`),
  KEY `idx_article_id` (`article_id`)
) ENGINE=InnoDB COMMENT='文章事件事务发件箱（保障发布/下架/删除事件零丢失）';

CALL `mysql`.`blog_v2_add_idx`('article_db', 'article', 'idx_status_published', '`status`, `published_at`');
CALL `mysql`.`blog_v2_add_idx`('article_db', 'article', 'idx_author_status', '`author_id`, `status`, `updated_at`');
CALL `mysql`.`blog_v2_add_idx`('article_db', 'article', 'idx_review_status', '`review_status`, `created_at`');

-- 存量已发布文章回填 published_at 与 review_status（幂等）
UPDATE `article_db`.`article`
SET `published_at` = COALESCE(`published_at`, `created_at`),
    `review_status` = 'APPROVED'
WHERE `status` = 'PUBLISHED' AND `published_at` IS NULL;

-- 存量评论数精准校准（仅迁移执行期一次性对齐，业务运行期走 MQ 事件）
UPDATE `article_db`.`article` a
SET a.`comment_count` = (
    SELECT COUNT(*)
    FROM `comment_db`.`comment` c
    WHERE c.`article_id` = a.`id` AND c.`deleted` = 0 AND c.`status` = 'APPROVED'
);

-- ============================================================================
-- 3. comment_db 增量变更
-- ============================================================================
ALTER TABLE `comment_db`.`comment`
    MODIFY COLUMN `status` VARCHAR(16) NOT NULL DEFAULT 'APPROVED'
    COMMENT 'APPROVED/REJECTED/PENDING';

CALL `mysql`.`blog_v2_add_col`('comment_db', 'comment', 'reply_to_user_id',
    "`reply_to_user_id` BIGINT DEFAULT NULL COMMENT '被回复的用户ID' AFTER `parent_id`");

-- ============================================================================
-- 4. notification_db 增量变更
-- ============================================================================
ALTER TABLE `notification_db`.`notification`
    MODIFY COLUMN `type` VARCHAR(30) NOT NULL
    COMMENT 'COMMENT/REPLY/LIKE/FAVORITE/FOLLOW/ARTICLE/TAKEDOWN/REPORT_RESULT/SYSTEM';

CALL `mysql`.`blog_v2_add_col`('notification_db', 'notification', 'sender_id',
    "`sender_id` BIGINT DEFAULT NULL COMMENT '触发者用户ID' AFTER `user_id`");
CALL `mysql`.`blog_v2_add_col`('notification_db', 'notification', 'ref_type',
    "`ref_type` VARCHAR(20) DEFAULT NULL COMMENT 'ARTICLE/COMMENT/USER/REPORT' AFTER `ref_id`");
CALL `mysql`.`blog_v2_add_idx`('notification_db', 'notification', 'idx_user_type_ref',
    '`user_id`, `type`, `ref_id`, `sender_id`');

-- ============================================================================
-- 5. media_db 增量变更
-- ============================================================================
CALL `mysql`.`blog_v2_add_idx`('media_db', 'media', 'idx_uploader_created', '`uploader_id`, `created_at`');

-- ============================================================================
-- 6. 新增 interaction_db（点赞、收藏、关注、举报）
-- ============================================================================
CREATE DATABASE IF NOT EXISTS `interaction_db` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
USE `interaction_db`;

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

-- 已存在 interaction_db 时补齐 content_report 抢占令牌与时间列（幂等）
ALTER TABLE `interaction_db`.`content_report`
    MODIFY COLUMN `status` VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/PROCESSING/RESOLVED/DISMISSED';
CALL `mysql`.`blog_v2_add_col`('interaction_db', 'content_report', 'claim_token',
    "`claim_token` VARCHAR(64) DEFAULT NULL COMMENT '处置抢占令牌（防并发与迟到请求干扰）' AFTER `status`");
CALL `mysql`.`blog_v2_add_col`('interaction_db', 'content_report', 'claimed_at',
    "`claimed_at` DATETIME DEFAULT NULL COMMENT '抢占时间（超时自动可重抢占）' AFTER `claim_token`");

-- 清理临时迁移存储过程
DROP PROCEDURE IF EXISTS `mysql`.`blog_v2_add_col`;
DROP PROCEDURE IF EXISTS `mysql`.`blog_v2_add_idx`;
