-- ============================================================================
-- blog-ms v2.0 -> v1.0 紧急回滚脚本（仅按需手工执行，保留存量业务行）
-- ============================================================================
SET NAMES utf8mb4;

-- 1. 兼容映射 v2.0 新增状态值回 v1.0 合法枚举（避免回滚后 v1.0 出现未知状态）
UPDATE `article_db`.`article`
SET `status` = 'OFFLINE'
WHERE `status` IN ('TAKEDOWN', 'PENDING_REVIEW');

-- 2. 移除 v2.0 新增表/字段/索引并恢复 v1.0 列默认值（保留原有业务行）
ALTER TABLE `user_db`.`user`
    DROP INDEX `idx_status`,
    DROP COLUMN `token_version`,
    DROP COLUMN `banned_at`,
    DROP COLUMN `ban_reason`,
    DROP COLUMN `status`;

DROP TABLE IF EXISTS `article_db`.`article_sync_outbox`;

ALTER TABLE `article_db`.`article`
    DROP INDEX `idx_review_status`,
    DROP INDEX `idx_author_status`,
    DROP INDEX `idx_status_published`,
    DROP COLUMN `published_at`,
    DROP COLUMN `comment_count_ver`,
    DROP COLUMN `comment_count`,
    DROP COLUMN `favorite_count_ver`,
    DROP COLUMN `favorite_count`,
    DROP COLUMN `like_count_ver`,
    DROP COLUMN `like_count`,
    DROP COLUMN `takedown_by`,
    DROP COLUMN `takedown_at`,
    DROP COLUMN `takedown_reason`,
    DROP COLUMN `review_status`,
    MODIFY COLUMN `status` VARCHAR(16) NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/PUBLISHED/OFFLINE';

ALTER TABLE `comment_db`.`comment`
    DROP COLUMN `reply_to_user_id`,
    MODIFY COLUMN `status` VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/APPROVED/REJECTED';

ALTER TABLE `notification_db`.`notification`
    DROP INDEX `idx_user_type_ref`,
    DROP COLUMN `ref_type`,
    DROP COLUMN `sender_id`;

ALTER TABLE `media_db`.`media`
    DROP INDEX `idx_uploader_created`;

-- DROP DATABASE IF EXISTS `interaction_db`; -- 如确认彻底放弃 v2.0 互动数据再取消注释执行
