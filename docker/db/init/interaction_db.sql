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
  `target_type`      VARCHAR(16)  NOT NULL COMMENT 'ARTICLE/COMMENT/MESSAGE',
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

-- ============================================================================
-- 私信功能（设计增量单 v1.0）：七张私信表，统一 InnoDB / utf8mb4_general_ci / DATETIME(3)
-- ============================================================================
SET time_zone = '+08:00';

CREATE TABLE IF NOT EXISTS `dm_setting` (
  `user_id`        BIGINT      NOT NULL COMMENT '用户ID',
  `receive_policy` VARCHAR(20) NOT NULL DEFAULT 'ALL' COMMENT 'ALL/FOLLOWING_ONLY/NONE',
  `updated_at`     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`),
  CHECK (`receive_policy` IN ('ALL','FOLLOWING_ONLY','NONE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='私信接收隐私设置';

CREATE TABLE IF NOT EXISTS `dm_block` (
  `blocker_id` BIGINT      NOT NULL COMMENT '拉黑方用户ID',
  `blocked_id` BIGINT      NOT NULL COMMENT '被拉黑用户ID',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`blocker_id`, `blocked_id`),
  KEY `idx_dm_block_reverse` (`blocked_id`, `blocker_id`),
  CHECK (`blocker_id` <> `blocked_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='私信单向拉黑关系';

CREATE TABLE IF NOT EXISTS `dm_conversation` (
  `id`                 BIGINT      NOT NULL AUTO_INCREMENT,
  `user_lo`            BIGINT      NOT NULL COMMENT '用户对较小ID',
  `user_hi`            BIGINT      NOT NULL COMMENT '用户对较大ID',
  `lo_first_sent_at`   DATETIME(3) NULL COMMENT 'user_lo 首次成功发送时间',
  `hi_first_sent_at`   DATETIME(3) NULL COMMENT 'user_hi 首次成功发送时间',
  `unlocked_at`        DATETIME(3) NULL COMMENT '永久解锁时间（任一方回复或等待期回关）',
  `last_message_id`    BIGINT      NULL COMMENT '当前最后一条消息ID',
  `last_message_at`    DATETIME(3) NULL COMMENT '最后一条消息时间',
  `created_at`         DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_at`         DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_dm_pair` (`user_lo`, `user_hi`),
  CHECK (`user_lo` < `user_hi`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='私信会话（有序用户对）';

CREATE TABLE IF NOT EXISTS `dm_member` (
  `conversation_id`  BIGINT      NOT NULL COMMENT '会话ID',
  `user_id`          BIGINT      NOT NULL COMMENT '成员用户ID',
  `peer_id`          BIGINT      NOT NULL COMMENT '对端用户ID',
  `last_read_id`     BIGINT      NOT NULL DEFAULT 0 COMMENT '本人单调阅读游标',
  `cleared_up_to_id` BIGINT      NOT NULL DEFAULT 0 COMMENT '本人单侧删除清除水位',
  `is_hidden`        TINYINT(1)  NOT NULL DEFAULT 0 COMMENT '本人是否隐藏该会话',
  `unread_count`     INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '本人未读数',
  `last_message_at`  DATETIME(3) NULL COMMENT '本人视角最后消息时间（排序）',
  PRIMARY KEY (`conversation_id`, `user_id`),
  KEY `idx_dm_inbox` (`user_id`, `is_hidden`, `last_message_at`, `conversation_id`),
  CHECK (`user_id` <> `peer_id`),
  CHECK (`is_hidden` IN (0,1)),
  CHECK (`cleared_up_to_id` >= 0),
  CHECK (`last_read_id` >= `cleared_up_to_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='私信会话成员（收件箱视角）';

CREATE TABLE IF NOT EXISTS `dm_media` (
  `id`           BIGINT       NOT NULL AUTO_INCREMENT,
  `object_key`   VARCHAR(255) NOT NULL COMMENT '私有桶对象键 dm/yyyy/MM/{uuid}.{ext}',
  `uploader_id`  BIGINT       NOT NULL COMMENT '上传者ID',
  `peer_id`      BIGINT       NOT NULL COMMENT '指定接收者ID',
  `content_type` VARCHAR(64)  NOT NULL COMMENT 'image/jpeg|image/png|image/webp|image/gif',
  `size_bytes`   BIGINT UNSIGNED NOT NULL COMMENT '字节数 1..5242880',
  `status`       VARCHAR(8)   NOT NULL DEFAULT 'TEMP' COMMENT 'TEMP/BOUND',
  `expires_at`   DATETIME(3)  NULL COMMENT 'TEMP 过期时间（BOUND 为 NULL）',
  `created_at`   DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_dm_object_key` (`object_key`),
  KEY `idx_dm_media_expire` (`status`, `expires_at`, `id`),
  KEY `idx_dm_media_owner` (`uploader_id`, `peer_id`, `status`),
  CHECK (`uploader_id` <> `peer_id`),
  CHECK (`size_bytes` BETWEEN 1 AND 5242880),
  CHECK (`content_type` IN ('image/jpeg','image/png','image/webp','image/gif')),
  CHECK ((`status` = 'TEMP' AND `expires_at` IS NOT NULL) OR (`status` = 'BOUND' AND `expires_at` IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='私信图片媒体业务态（对象本体在 MinIO 私有桶）';

CREATE TABLE IF NOT EXISTS `dm_message` (
  `id`              BIGINT       NOT NULL AUTO_INCREMENT,
  `conversation_id` BIGINT       NOT NULL COMMENT '会话ID',
  `sender_id`       BIGINT       NOT NULL COMMENT '发送者ID',
  `recipient_id`    BIGINT       NOT NULL COMMENT '接收者ID',
  `client_msg_id`   CHAR(36)     NOT NULL COMMENT '客户端消息UUID（小写标准格式）',
  `request_digest`  BINARY(32)   NOT NULL COMMENT '请求摘要 SHA-256（接收者+类型+规范化正文/媒体ID）',
  `msg_type`        VARCHAR(8)   NOT NULL COMMENT 'TEXT/IMAGE',
  `text_body`       VARCHAR(1000) NULL COMMENT '文本正文（IMAGE 为 NULL）',
  `media_id`        BIGINT       NULL COMMENT '私信媒体ID（TEXT 为 NULL）',
  `created_at`      DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `recalled_at`     DATETIME(3) NULL COMMENT '撤回时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_dm_client` (`sender_id`, `client_msg_id`),
  UNIQUE KEY `uk_dm_media` (`media_id`),
  KEY `idx_dm_history` (`conversation_id`, `id`),
  KEY `idx_dm_unread` (`conversation_id`, `recipient_id`, `recalled_at`, `id`),
  CHECK (`sender_id` <> `recipient_id`),
  CHECK ((`msg_type` = 'TEXT' AND `text_body` IS NOT NULL
          AND CHAR_LENGTH(`text_body`) BETWEEN 1 AND 1000 AND `media_id` IS NULL)
      OR (`msg_type` = 'IMAGE' AND `media_id` IS NOT NULL AND `text_body` IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='私信消息';

CREATE TABLE IF NOT EXISTS `dm_outbox` (
  `id`              BIGINT       NOT NULL AUTO_INCREMENT,
  `event_id`        CHAR(36)     NOT NULL COMMENT '事件UUID（幂等去重）',
  `event_type`      VARCHAR(32)  NOT NULL COMMENT 'MESSAGE_CREATED/MESSAGE_RECALLED/READ_UPDATED/PERMISSION_CHANGED/CONVERSATION_CLEARED/SESSION_REVOKED',
  `conversation_id` BIGINT       NOT NULL COMMENT '会话ID',
  `message_id`      BIGINT       NULL COMMENT '关联消息ID',
  `recipient_id`    BIGINT       NOT NULL COMMENT '事件接收用户ID（单用户维度）',
  `created_at`      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `next_attempt_at` DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `attempts`        INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '已尝试次数',
  `published_at`    DATETIME(3)  NULL COMMENT '投递成功时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_dm_event` (`event_id`),
  KEY `idx_dm_pending` (`published_at`, `next_attempt_at`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='私信实时事件 outbox（提交后可靠投递）';
