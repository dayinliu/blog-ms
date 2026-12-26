-- media_db · media-service（契约 v2.0，Lead 维护）
CREATE DATABASE IF NOT EXISTS media_db DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
USE media_db;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `media` (
  `id`            BIGINT       NOT NULL AUTO_INCREMENT,
  `object_key`    VARCHAR(255) NOT NULL COMMENT 'MinIO 对象键',
  `url`           VARCHAR(255) NOT NULL COMMENT '访问 URL',
  `original_name` VARCHAR(255) DEFAULT NULL,
  `content_type`  VARCHAR(50)  DEFAULT NULL,
  `size`          BIGINT       NOT NULL DEFAULT 0 COMMENT '字节数',
  `uploader_id`   BIGINT       NOT NULL,
  `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_object_key` (`object_key`),
  KEY `idx_uploader_created` (`uploader_id`, `created_at`)
) ENGINE=InnoDB COMMENT='媒体文件';
