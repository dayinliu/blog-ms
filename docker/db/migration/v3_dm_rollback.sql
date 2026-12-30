-- ============================================================================
-- blog-ms interaction_db 私信功能（DM V3）幂等结构回滚（归档式）
-- 设计：《私信功能设计增量单》v1.0 §3.4（docker/db/migration/v3_dm_rollback.sql）
--
-- 特性：
--   1. 与正向迁移相同的 GET_LOCK 命名锁、v3_spec_dm_* 标准副本与 v3_dm_assert_table
--      漂移校验（任何漂移在改动业务表前 SIGNAL '45000'）；
--   2. 回滚为独立可执行文件：存在且无归档 → 结构校验后加入单条多表 RENAME 归档为
--      {table}_v3_archive；归档已存在 → 结构校验后幂等跳过；双表并存 → SIGNAL 禁止覆盖；
--      双缺 → 未安装/部分安装，跳过并记录；本脚本不包含任何永久删除；
--   3. 再升级：归档残留会使普通 upgrade SIGNAL 停止，须经显式恢复决策后按 §3.4.1 恢复。
--
-- 前置：MySQL 8.0.16+（强制 CHECK）；已备份互动库；
--       首选应用回滚：先关闭门户入口、发送、签票、WS 推送、outbox 消费与临时媒体清理任务；
--       结构回滚前执行业务检查（均为只读查询，预期人工核对接口语义影响后再继续）：
--
--   SELECT target_type, status, COUNT(*) AS total
--   FROM content_report WHERE target_type = 'MESSAGE' GROUP BY target_type, status;
--   SELECT COUNT(*) AS unpublished FROM dm_outbox WHERE published_at IS NULL;
--   SELECT COUNT(*) AS dm_messages FROM dm_message;
--   SELECT status, COUNT(*) AS total FROM dm_media GROUP BY status;
--
--       存在 MESSAGE 举报时保留扩展字段说明与审核证据兼容能力；执行客户端禁止 --force。
-- ============================================================================
USE interaction_db;
SET NAMES utf8mb4;
SET time_zone = '+08:00';
SET SESSION group_concat_max_len = 1048576;

-- ---------- 前置：命名锁、模式校验、归档残留检测 ----------
DELIMITER $$

DROP PROCEDURE IF EXISTS v3_dm_preflight$$
CREATE PROCEDURE v3_dm_preflight(IN p_mode VARCHAR(16))
BEGIN
  DECLARE v_lock INT;
  DECLARE v_count INT DEFAULT 0;

  SELECT GET_LOCK('blog.interaction.dm.v3', 30) INTO v_lock;
  IF v_lock IS NULL OR v_lock <> 1 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'DM V3 migration lock unavailable';
  END IF;

  IF p_mode NOT IN ('UPGRADE','ROLLBACK') THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'DM V3 invalid migration mode';
  END IF;

  IF NOT EXISTS (
    SELECT 1
    FROM information_schema.columns
    WHERE table_schema = DATABASE()
      AND table_name = 'content_report'
      AND column_name = 'target_type'
      AND data_type = 'varchar'
      AND character_maximum_length = 16
      AND is_nullable = 'NO'
      AND column_comment IN ('ARTICLE/COMMENT','ARTICLE/COMMENT/MESSAGE')
  ) THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'DM V3 content_report.target_type drift';
  END IF;

  IF p_mode = 'UPGRADE' THEN
    SELECT COUNT(*) INTO v_count
    FROM information_schema.tables
    WHERE table_schema = DATABASE()
      AND table_name IN (
        'dm_setting_v3_archive',
        'dm_block_v3_archive',
        'dm_conversation_v3_archive',
        'dm_member_v3_archive',
        'dm_message_v3_archive',
        'dm_outbox_v3_archive',
        'dm_media_v3_archive'
      );

    IF v_count > 0 THEN
      SIGNAL SQLSTATE '45000'
        SET MESSAGE_TEXT = 'DM V3 archive exists; restore or resolve first';
    END IF;
  END IF;
END$$

-- ---------- 标准副本清理：上次中断遗留副本须为空表，非空即 SIGNAL ----------
DROP PROCEDURE IF EXISTS v3_dm_cleanup_spec$$
CREATE PROCEDURE v3_dm_cleanup_spec()
BEGIN
  DECLARE v_i INT DEFAULT 0;
  DECLARE v_name VARCHAR(64);
  DECLARE v_exists INT;
  DECLARE v_error VARCHAR(128);

  WHILE v_i < 7 DO
    SET v_i = v_i + 1;
    SET v_name = CONCAT('v3_spec_', ELT(
      v_i, 'dm_setting','dm_block','dm_conversation',
      'dm_member','dm_media','dm_message','dm_outbox'));

    SELECT COUNT(*) INTO v_exists
    FROM information_schema.tables
    WHERE table_schema = DATABASE() AND table_name = v_name;

    IF v_exists > 0 THEN
      SET @dm_v3_cnt = 0;
      SET @dm_v3_cnt_sql = CONCAT('SELECT COUNT(*) INTO @dm_v3_cnt FROM `', v_name, '`');
      PREPARE dm_v3_cnt_stmt FROM @dm_v3_cnt_sql;
      EXECUTE dm_v3_cnt_stmt;
      DEALLOCATE PREPARE dm_v3_cnt_stmt;

      IF @dm_v3_cnt > 0 THEN
        SET v_error = CONCAT('DM V3 non-empty spec leftover: ', v_name);
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = v_error;
      END IF;
    END IF;

    SET @dm_v3_drop = CONCAT('DROP TABLE IF EXISTS `', v_name, '`');
    PREPARE dm_v3_drop_stmt FROM @dm_v3_drop;
    EXECUTE dm_v3_drop_stmt;
    DEALLOCATE PREPARE dm_v3_drop_stmt;
  END WHILE;
END$$

-- ---------- 结构断言：引擎/排序规则/列/索引/CHECK/外键 ----------
DROP PROCEDURE IF EXISTS v3_dm_assert_table$$
CREATE PROCEDURE v3_dm_assert_table(
  IN p_actual VARCHAR(64),
  IN p_spec VARCHAR(64)
)
BEGIN
  DECLARE v_actual LONGTEXT;
  DECLARE v_spec LONGTEXT;
  DECLARE v_error VARCHAR(128);

  IF NOT EXISTS (
    SELECT 1
    FROM information_schema.tables
    WHERE table_schema = DATABASE()
      AND table_name = p_actual
      AND table_type = 'BASE TABLE'
      AND engine = 'InnoDB'
      AND table_collation = 'utf8mb4_general_ci'
  ) THEN
    SET v_error = CONCAT('DM V3 table or collation drift: ', p_actual);
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = v_error;
  END IF;

  SELECT GROUP_CONCAT(
      JSON_ARRAY(
        ordinal_position, column_name, column_type, is_nullable,
        column_default, extra, character_set_name, collation_name,
        generation_expression
      )
      ORDER BY ordinal_position SEPARATOR '|'
    )
  INTO v_actual
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = p_actual;

  SELECT GROUP_CONCAT(
      JSON_ARRAY(
        ordinal_position, column_name, column_type, is_nullable,
        column_default, extra, character_set_name, collation_name,
        generation_expression
      )
      ORDER BY ordinal_position SEPARATOR '|'
    )
  INTO v_spec
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = p_spec;

  IF v_spec IS NULL OR NOT (BINARY v_actual <=> BINARY v_spec) THEN
    SET v_error = CONCAT('DM V3 column drift: ', p_actual);
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = v_error;
  END IF;

  SELECT GROUP_CONCAT(
      JSON_ARRAY(
        index_name, non_unique, seq_in_index, column_name,
        sub_part, index_type, collation, is_visible, expression
      )
      ORDER BY index_name, seq_in_index SEPARATOR '|'
    )
  INTO v_actual
  FROM information_schema.statistics
  WHERE table_schema = DATABASE() AND table_name = p_actual;

  SELECT GROUP_CONCAT(
      JSON_ARRAY(
        index_name, non_unique, seq_in_index, column_name,
        sub_part, index_type, collation, is_visible, expression
      )
      ORDER BY index_name, seq_in_index SEPARATOR '|'
    )
  INTO v_spec
  FROM information_schema.statistics
  WHERE table_schema = DATABASE() AND table_name = p_spec;

  IF v_spec IS NULL OR NOT (BINARY v_actual <=> BINARY v_spec) THEN
    SET v_error = CONCAT('DM V3 index drift: ', p_actual);
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = v_error;
  END IF;

  SELECT GROUP_CONCAT(
      JSON_ARRAY(cc.check_clause, tc.enforced)
      ORDER BY cc.check_clause SEPARATOR '|'
    )
  INTO v_actual
  FROM information_schema.table_constraints tc
  JOIN information_schema.check_constraints cc
    ON cc.constraint_schema = tc.constraint_schema
   AND cc.constraint_name = tc.constraint_name
  WHERE tc.table_schema = DATABASE()
    AND tc.table_name = p_actual
    AND tc.constraint_type = 'CHECK';

  SELECT GROUP_CONCAT(
      JSON_ARRAY(cc.check_clause, tc.enforced)
      ORDER BY cc.check_clause SEPARATOR '|'
    )
  INTO v_spec
  FROM information_schema.table_constraints tc
  JOIN information_schema.check_constraints cc
    ON cc.constraint_schema = tc.constraint_schema
   AND cc.constraint_name = tc.constraint_name
  WHERE tc.table_schema = DATABASE()
    AND tc.table_name = p_spec
    AND tc.constraint_type = 'CHECK';

  IF NOT (BINARY v_actual <=> BINARY v_spec) THEN
    SET v_error = CONCAT('DM V3 CHECK drift: ', p_actual);
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = v_error;
  END IF;

  IF EXISTS (
    SELECT 1
    FROM information_schema.table_constraints
    WHERE table_schema = DATABASE()
      AND table_name = p_actual
      AND constraint_type = 'FOREIGN KEY'
  ) THEN
    SET v_error = CONCAT('DM V3 unexpected foreign key: ', p_actual);
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = v_error;
  END IF;
END$$

-- ---------- 正向安装 / 反向归档 ----------
DROP PROCEDURE IF EXISTS v3_dm_apply$$
CREATE PROCEDURE v3_dm_apply(IN p_mode VARCHAR(16))
BEGIN
  DECLARE v_i INT DEFAULT 0;
  DECLARE v_name VARCHAR(64);
  DECLARE v_spec VARCHAR(64);
  DECLARE v_archive VARCHAR(64);
  DECLARE v_live INT;
  DECLARE v_old INT;
  DECLARE v_sql LONGTEXT DEFAULT '';
  DECLARE v_error VARCHAR(128);

  IF p_mode NOT IN ('UPGRADE','ROLLBACK') THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'DM V3 invalid apply mode';
  END IF;

  WHILE v_i < 7 DO
    SET v_i = v_i + 1;
    SET v_name = ELT(
      v_i, 'dm_setting','dm_block','dm_conversation',
      'dm_member','dm_media','dm_message','dm_outbox'
    );
    SET v_spec = CONCAT('v3_spec_', v_name);
    SET v_archive = CONCAT(v_name, '_v3_archive');

    SELECT COUNT(*) INTO v_live
    FROM information_schema.tables
    WHERE table_schema = DATABASE() AND table_name = v_name;

    SELECT COUNT(*) INTO v_old
    FROM information_schema.tables
    WHERE table_schema = DATABASE() AND table_name = v_archive;

    IF v_live > 0 AND v_old > 0 THEN
      SET v_error = CONCAT('DM V3 live/archive conflict: ', v_name);
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = v_error;
    END IF;

    IF v_live > 0 THEN
      CALL v3_dm_assert_table(v_name, v_spec);
    END IF;

    IF v_old > 0 THEN
      IF p_mode = 'UPGRADE' THEN
        SIGNAL SQLSTATE '45000'
          SET MESSAGE_TEXT = 'DM V3 archive blocks upgrade';
      END IF;
      CALL v3_dm_assert_table(v_archive, v_spec);
    END IF;

    IF p_mode = 'UPGRADE' AND v_live = 0 AND v_old = 0 THEN
      SET v_sql = CONCAT(
        v_sql, IF(v_sql = '', '', ', '),
        '`', v_spec, '` TO `', v_name, '`'
      );
    END IF;

    IF p_mode = 'ROLLBACK' AND v_live = 1 AND v_old = 0 THEN
      SET v_sql = CONCAT(
        v_sql, IF(v_sql = '', '', ', '),
        '`', v_name, '` TO `', v_archive, '`'
      );
    END IF;
  END WHILE;

  IF v_sql <> '' THEN
    SET @dm_v3_sql = CONCAT('RENAME TABLE ', v_sql);
    PREPARE dm_v3_stmt FROM @dm_v3_sql;
    EXECUTE dm_v3_stmt;
    DEALLOCATE PREPARE dm_v3_stmt;
  END IF;

  IF p_mode = 'UPGRADE' AND EXISTS (
    SELECT 1
    FROM information_schema.columns
    WHERE table_schema = DATABASE()
      AND table_name = 'content_report'
      AND column_name = 'target_type'
      AND column_comment = 'ARTICLE/COMMENT'
  ) THEN
    ALTER TABLE content_report
      MODIFY COLUMN target_type VARCHAR(16) NOT NULL
      COMMENT 'ARTICLE/COMMENT/MESSAGE';
  END IF;
END$$

DELIMITER ;

-- ---------- 执行入口 ----------
CALL v3_dm_preflight('ROLLBACK');
CALL v3_dm_cleanup_spec();

-- ---------- 七张标准空表副本（结构 = 设计 §3.2，仅表名映射 v3_spec_dm_*，不含 IF NOT EXISTS） ----------
CREATE TABLE v3_spec_dm_setting (
  user_id BIGINT NOT NULL,
  receive_policy VARCHAR(20) NOT NULL DEFAULT 'ALL',
  updated_at DATETIME(3) NOT NULL
    DEFAULT CURRENT_TIMESTAMP(3)
    ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (user_id),
  CHECK (receive_policy IN ('ALL','FOLLOWING_ONLY','NONE'))
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;

CREATE TABLE v3_spec_dm_block (
  blocker_id BIGINT NOT NULL,
  blocked_id BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (blocker_id, blocked_id),
  KEY idx_dm_block_reverse (blocked_id, blocker_id),
  CHECK (blocker_id <> blocked_id)
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;

CREATE TABLE v3_spec_dm_conversation (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_lo BIGINT NOT NULL,
  user_hi BIGINT NOT NULL,
  lo_first_sent_at DATETIME(3) NULL,
  hi_first_sent_at DATETIME(3) NULL,
  unlocked_at DATETIME(3) NULL,
  last_message_id BIGINT NULL,
  last_message_at DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL
    DEFAULT CURRENT_TIMESTAMP(3)
    ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_dm_pair (user_lo, user_hi),
  CHECK (user_lo < user_hi)
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;

CREATE TABLE v3_spec_dm_member (
  conversation_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  peer_id BIGINT NOT NULL,
  last_read_id BIGINT NOT NULL DEFAULT 0,
  cleared_up_to_id BIGINT NOT NULL DEFAULT 0,
  is_hidden TINYINT(1) NOT NULL DEFAULT 0,
  unread_count INT UNSIGNED NOT NULL DEFAULT 0,
  last_message_at DATETIME(3) NULL,
  PRIMARY KEY (conversation_id, user_id),
  KEY idx_dm_inbox (
    user_id, is_hidden, last_message_at, conversation_id
  ),
  CHECK (user_id <> peer_id),
  CHECK (is_hidden IN (0,1)),
  CHECK (cleared_up_to_id >= 0),
  CHECK (last_read_id >= cleared_up_to_id)
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;

CREATE TABLE v3_spec_dm_media (
  id BIGINT NOT NULL AUTO_INCREMENT,
  object_key VARCHAR(255) NOT NULL,
  uploader_id BIGINT NOT NULL,
  peer_id BIGINT NOT NULL,
  content_type VARCHAR(64) NOT NULL,
  size_bytes BIGINT UNSIGNED NOT NULL,
  status VARCHAR(8) NOT NULL DEFAULT 'TEMP',
  expires_at DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_dm_object_key (object_key),
  KEY idx_dm_media_expire (status, expires_at, id),
  KEY idx_dm_media_owner (uploader_id, peer_id, status),
  CHECK (uploader_id <> peer_id),
  CHECK (size_bytes BETWEEN 1 AND 5242880),
  CHECK (content_type IN (
    'image/jpeg', 'image/png', 'image/webp', 'image/gif'
  )),
  CHECK (
    (status = 'TEMP' AND expires_at IS NOT NULL)
    OR
    (status = 'BOUND' AND expires_at IS NULL)
  )
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;

CREATE TABLE v3_spec_dm_message (
  id BIGINT NOT NULL AUTO_INCREMENT,
  conversation_id BIGINT NOT NULL,
  sender_id BIGINT NOT NULL,
  recipient_id BIGINT NOT NULL,
  client_msg_id CHAR(36) NOT NULL,
  request_digest BINARY(32) NOT NULL,
  msg_type VARCHAR(8) NOT NULL,
  text_body VARCHAR(1000) NULL,
  media_id BIGINT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  recalled_at DATETIME(3) NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_dm_client (sender_id, client_msg_id),
  UNIQUE KEY uk_dm_media (media_id),
  KEY idx_dm_history (conversation_id, id),
  KEY idx_dm_unread (
    conversation_id, recipient_id, recalled_at, id
  ),
  CHECK (sender_id <> recipient_id),
  CHECK (
    (msg_type = 'TEXT'
      AND text_body IS NOT NULL
      AND CHAR_LENGTH(text_body) BETWEEN 1 AND 1000
      AND media_id IS NULL)
    OR
    (msg_type = 'IMAGE'
      AND media_id IS NOT NULL
      AND text_body IS NULL)
  )
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;

CREATE TABLE v3_spec_dm_outbox (
  id BIGINT NOT NULL AUTO_INCREMENT,
  event_id CHAR(36) NOT NULL,
  event_type VARCHAR(32) NOT NULL,
  conversation_id BIGINT NOT NULL,
  message_id BIGINT NULL,
  recipient_id BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  next_attempt_at DATETIME(3) NOT NULL
    DEFAULT CURRENT_TIMESTAMP(3),
  attempts INT UNSIGNED NOT NULL DEFAULT 0,
  published_at DATETIME(3) NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_dm_event (event_id),
  KEY idx_dm_pending (published_at, next_attempt_at, id)
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;

-- ---------- 校验 + 安装 + 清理 ----------
CALL v3_dm_apply('ROLLBACK');

DROP TABLE IF EXISTS
  v3_spec_dm_setting,
  v3_spec_dm_block,
  v3_spec_dm_conversation,
  v3_spec_dm_member,
  v3_spec_dm_media,
  v3_spec_dm_message,
  v3_spec_dm_outbox;

DROP PROCEDURE IF EXISTS v3_dm_apply;
DROP PROCEDURE IF EXISTS v3_dm_assert_table;
DROP PROCEDURE IF EXISTS v3_dm_cleanup_spec;
DROP PROCEDURE IF EXISTS v3_dm_preflight;

DO RELEASE_LOCK('blog.interaction.dm.v3');
