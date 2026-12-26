-- article_db · article-service（契约 v2.0，Lead 维护）
CREATE DATABASE IF NOT EXISTS article_db DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
USE article_db;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `article` (
  `id`              BIGINT        NOT NULL AUTO_INCREMENT,
  `title`           VARCHAR(120)  NOT NULL,
  `summary`         VARCHAR(255)  DEFAULT NULL COMMENT '摘要/引言',
  `content`         MEDIUMTEXT    NOT NULL COMMENT 'Markdown 原文',
  `cover_url`       VARCHAR(255)  DEFAULT NULL,
  `author_id`       BIGINT        NOT NULL,
  `author_name`     VARCHAR(50)   DEFAULT NULL COMMENT '作者名冗余',
  `category_id`     BIGINT        DEFAULT NULL,
  `status`          VARCHAR(20)   NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/PUBLISHED/OFFLINE/TAKEDOWN/PENDING_REVIEW',
  `review_status`   VARCHAR(20)   NOT NULL DEFAULT 'UNREVIEWED' COMMENT 'UNREVIEWED/APPROVED/REJECTED',
  `takedown_reason` VARCHAR(255)  DEFAULT NULL COMMENT '管理员违规下架原因',
  `takedown_at`     DATETIME      DEFAULT NULL COMMENT '违规下架时间',
  `takedown_by`     BIGINT        DEFAULT NULL COMMENT '执行下架的管理员ID',
  `top`             TINYINT       NOT NULL DEFAULT 0 COMMENT '置顶',
  `view_count`      BIGINT        NOT NULL DEFAULT 0 COMMENT '浏览量（Redis 自增后回写）',
  `like_count`         BIGINT        NOT NULL DEFAULT 0 COMMENT '点赞数（事件同步）',
  `like_count_ver`     BIGINT        NOT NULL DEFAULT 0 COMMENT '点赞数同步版本（防乱序覆盖）',
  `favorite_count`     BIGINT        NOT NULL DEFAULT 0 COMMENT '收藏数（事件同步）',
  `favorite_count_ver` BIGINT        NOT NULL DEFAULT 0 COMMENT '收藏数同步版本（防乱序覆盖）',
  `comment_count`      BIGINT        NOT NULL DEFAULT 0 COMMENT '已展示评论数（事件同步）',
  `comment_count_ver`  BIGINT        NOT NULL DEFAULT 0 COMMENT '评论数同步版本（防乱序覆盖）',
  `published_at`    DATETIME      DEFAULT NULL COMMENT '发布时间',
  `deleted`         TINYINT       NOT NULL DEFAULT 0,
  `version`         INT           NOT NULL DEFAULT 0 COMMENT '乐观锁',
  `created_at`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_status_created` (`status`, `created_at`),
  KEY `idx_status_published` (`status`, `published_at`),
  KEY `idx_category` (`category_id`),
  KEY `idx_author` (`author_id`),
  KEY `idx_author_status` (`author_id`, `status`, `updated_at`),
  KEY `idx_review_status` (`review_status`, `created_at`)
) ENGINE=InnoDB COMMENT='文章';

CREATE TABLE IF NOT EXISTS `article_category` (
  `id`         BIGINT       NOT NULL AUTO_INCREMENT,
  `name`       VARCHAR(30)  NOT NULL,
  `created_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_name` (`name`)
) ENGINE=InnoDB COMMENT='分类';

CREATE TABLE IF NOT EXISTS `article_tag` (
  `id`         BIGINT      NOT NULL AUTO_INCREMENT,
  `name`       VARCHAR(30) NOT NULL,
  `created_at` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_name` (`name`)
) ENGINE=InnoDB COMMENT='标签';

CREATE TABLE IF NOT EXISTS `article_tag_rel` (
  `tag_id`     BIGINT NOT NULL,
  `article_id` BIGINT NOT NULL,
  PRIMARY KEY (`tag_id`, `article_id`),
  KEY `idx_article` (`article_id`)
) ENGINE=InnoDB COMMENT='文章-标签关联';

-- 默认分类
INSERT INTO `article_category` (`name`) SELECT '技术' WHERE NOT EXISTS (SELECT 1 FROM `article_category` WHERE `name`='技术');
INSERT INTO `article_category` (`name`) SELECT '生活' WHERE NOT EXISTS (SELECT 1 FROM `article_category` WHERE `name`='生活');
INSERT INTO `article_category` (`name`) SELECT '旅行' WHERE NOT EXISTS (SELECT 1 FROM `article_category` WHERE `name`='旅行');

CREATE TABLE IF NOT EXISTS `article_sync_outbox` (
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
