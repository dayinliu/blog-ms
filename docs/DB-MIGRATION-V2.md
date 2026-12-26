# blog-ms 数据库增量变更与无损迁移方案（v2.0）

> 版本：v2.0（待用户评审冻结）  
> 核心原则：**零数据丢失、可幂等重复执行、服务独立建库禁止跨库 join**。  
> 迁移目标：在保留运行中 `blog-ms-mysql-1` 容器 `mysql-data` 卷全部存量数据（`admin`/`testtttt` 用户、既有文章/分类/评论/媒体）的前提下无损升级；同时同步更新 `docker/db/init/` 供全新部署一次建库。

---

## 1. 库表变更总览

| 数据库 | 归属服务 | 变更性质 | 变更明细 | 存量数据兼容策略 |
|---|---|---|---|---|
| `user_db` | `user-service` | 增量 `ALTER` | `user` 表新增 `status`、`ban_reason`、`banned_at` 及 `idx_status` | 存量用户默认 `status='ACTIVE'`、`ban_reason=NULL`、`banned_at=NULL` |
| `article_db` | `article-service` | 增量 `ALTER` | `article` 表扩展 `status` 长度至 `VARCHAR(20)`；新增 `review_status`、`takedown_reason`、`takedown_at`、`takedown_by`、`published_at`、`like_count`、`favorite_count`、`comment_count` 及复合索引 | 存量 `PUBLISHED` 文章回填 `published_at = created_at`、`review_status = 'APPROVED'`，并用 `comment_db` 实际 `APPROVED` 评论数校准 `comment_count` |
| `comment_db` | `comment-service` | 增量 `ALTER` | `comment` 表默认值由 `PENDING` 改为 `APPROVED`；新增 `reply_to_user_id BIGINT DEFAULT NULL` 及索引 | 存量 `comment` 行保持原有 `status` 不变（兼容管理后台查看） |
| `notification_db` | `notification-service` | 增量 `ALTER` | `notification.type` 由 `VARCHAR(10)` 扩至 `VARCHAR(30)`；新增 `sender_id`、`ref_type` 及幂等辅助索引 | 存量记录 `sender_id=NULL`、`ref_type=NULL` 完全兼容 |
| `media_db` | `media-service` | 增量索引 | `media` 表新增 `idx_uploader_created (uploader_id, created_at)` 支撑「我的媒体」分页 | 存量媒体完全保留 |
| **`interaction_db`** | **`interaction-service`** | **新增独立库** | 新建 `article_like`、`article_favorite`、`user_follow`、`content_report` 4 张表 | 全新库，零冲突 |

---

## 2. 精确 DDL 设计

### 2.1 `user_db` 增量变更

```sql
USE user_db;
-- 新增封禁状态与原因列（幂等迁移脚本中通过 information_schema 判断后执行）
ALTER TABLE `user`
  ADD COLUMN `status`     VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/BANNED' AFTER `role`,
  ADD COLUMN `ban_reason` VARCHAR(255) DEFAULT NULL COMMENT '封禁原因' AFTER `status`,
  ADD COLUMN `banned_at`  DATETIME     DEFAULT NULL COMMENT '封禁时间' AFTER `ban_reason`,
  ADD INDEX  `idx_status` (`status`);
```

### 2.2 `article_db` 增量变更

```sql
USE article_db;
ALTER TABLE `article`
  MODIFY COLUMN `status` VARCHAR(20) NOT NULL DEFAULT 'DRAFT'
    COMMENT 'DRAFT/PUBLISHED/OFFLINE/TAKEDOWN/PENDING_REVIEW',
  ADD COLUMN `review_status`   VARCHAR(20)  NOT NULL DEFAULT 'UNREVIEWED' COMMENT 'UNREVIEWED/APPROVED/REJECTED' AFTER `status`,
  ADD COLUMN `takedown_reason` VARCHAR(255) DEFAULT NULL COMMENT '管理员违规下架原因' AFTER `review_status`,
  ADD COLUMN `takedown_at`     DATETIME     DEFAULT NULL COMMENT '违规下架时间' AFTER `takedown_reason`,
  ADD COLUMN `takedown_by`     BIGINT       DEFAULT NULL COMMENT '执行下架的管理员ID' AFTER `takedown_at`,
  ADD COLUMN `published_at`    DATETIME     DEFAULT NULL COMMENT '首次/最新发布时间' AFTER `view_count`,
  ADD COLUMN `like_count`      BIGINT       NOT NULL DEFAULT 0 COMMENT '点赞数（事件同步）' AFTER `view_count`,
  ADD COLUMN `favorite_count`  BIGINT       NOT NULL DEFAULT 0 COMMENT '收藏数（事件同步）' AFTER `like_count`,
  ADD COLUMN `comment_count`   BIGINT       NOT NULL DEFAULT 0 COMMENT '已展示评论数（事件同步）' AFTER `favorite_count`,
  ADD INDEX  `idx_status_published` (`status`, `published_at`),
  ADD INDEX  `idx_author_status` (`author_id`, `status`, `updated_at`),
  ADD INDEX  `idx_review_status` (`review_status`, `created_at`);

-- 存量数据回填（幂等）
UPDATE `article`
SET `published_at` = COALESCE(`published_at`, `created_at`),
    `review_status` = 'APPROVED'
WHERE `status` = 'PUBLISHED' AND `published_at` IS NULL;
```

### 2.3 `comment_db` 增量变更

```sql
USE comment_db;
ALTER TABLE `comment`
  MODIFY COLUMN `status` VARCHAR(16) NOT NULL DEFAULT 'APPROVED' COMMENT 'APPROVED/REJECTED/PENDING',
  ADD COLUMN `reply_to_user_id` BIGINT DEFAULT NULL COMMENT '被回复的用户ID（子回复展示 @昵称）' AFTER `parent_id`;
```

### 2.4 `notification_db` 增量变更

```sql
USE notification_db;
ALTER TABLE `notification`
  MODIFY COLUMN `type` VARCHAR(30) NOT NULL COMMENT 'COMMENT/REPLY/LIKE/FAVORITE/FOLLOW/ARTICLE/TAKEDOWN/REPORT_RESULT/SYSTEM',
  ADD COLUMN `sender_id` BIGINT      DEFAULT NULL COMMENT '触发者用户ID' AFTER `user_id`,
  ADD COLUMN `ref_type`  VARCHAR(20) DEFAULT NULL COMMENT 'ARTICLE/COMMENT/USER/REPORT' AFTER `ref_id`,
  ADD INDEX  `idx_user_type_ref` (`user_id`, `type`, `ref_id`, `sender_id`);
```

### 2.5 `media_db` 增量变更

```sql
USE media_db;
ALTER TABLE `media`
  ADD INDEX `idx_uploader_created` (`uploader_id`, `created_at`);
```

### 2.6 新增 `interaction_db`（`docker/db/init/interaction_db.sql`）

```sql
CREATE DATABASE IF NOT EXISTS interaction_db DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
USE interaction_db;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `article_like` (
  `id`         BIGINT   NOT NULL AUTO_INCREMENT,
  `user_id`    BIGINT   NOT NULL COMMENT '点赞用户ID',
  `article_id` BIGINT   NOT NULL COMMENT '文章ID',
  `author_id`  BIGINT   NOT NULL COMMENT '文章作者ID（冗余，用于快速统计作者总获赞数）',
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
```

---

## 3. 迁移执行、幂等保证与回滚方案

1. **脚本落盘位置**：
   - `docker/db/migration/v2_upgrade.sql`：使用 MySQL 存储过程检查 `information_schema.COLUMNS` / `STATISTICS` 后按需 `ALTER`，支持对运行中的 `blog-ms-mysql-1` 多次重复执行且零报错；末尾自动根据 `comment_db` 校准 `article_db.article.comment_count`。
   - `docker/db/migration/v2_rollback.sql`：保留备用回滚脚本（仅删除新增列/索引/新建表，不删除原有业务数据）。
   - 同步更新 `docker/db/init/{user,article,comment,notification,media}_db.sql` 并新增 `docker/db/init/interaction_db.sql`，确保全新空卷初始化结果与增量升级后 schema 100% 一致。
2. **迁移前备份与核验**：
   - 执行升级前在宿主机外临时导出只读逻辑备份检查点（不含密钥打印），迁移完成后校验 6 个库表结构与存量 `admin`/`testtttt`/文章/分类/评论/媒体行数完整无损。
