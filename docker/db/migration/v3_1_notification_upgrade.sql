-- 先在 notification_db 执行，再升级通知服务。需要 ALTER、INDEX 和存储过程权限。
USE notification_db;
SET NAMES utf8mb4;
DELIMITER $$
DROP PROCEDURE IF EXISTS blog_v31_notification_upgrade$$
CREATE PROCEDURE blog_v31_notification_upgrade()
BEGIN
  IF EXISTS (SELECT 1 FROM information_schema.columns
             WHERE table_schema = DATABASE() AND table_name = 'notification'
               AND column_name = 'title' AND character_maximum_length < 255) THEN
    ALTER TABLE notification MODIFY COLUMN title VARCHAR(255) NOT NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                 WHERE table_schema = DATABASE() AND table_name = 'notification'
                   AND column_name = 'event_id') THEN
    ALTER TABLE notification ADD COLUMN event_id VARCHAR(64) DEFAULT NULL
      COMMENT '来源事件唯一标识（v2.1，二次下架幂等去重用）' AFTER ref_type;
  END IF;
  -- 兼容早期脚本创建的同名普通索引。单条 ALTER 避免中途失去索引。
  IF EXISTS (SELECT 1 FROM information_schema.statistics
             WHERE table_schema = DATABASE() AND table_name = 'notification'
               AND index_name = 'uk_user_event' AND non_unique = 1) THEN
    ALTER TABLE notification DROP INDEX uk_user_event,
      ADD UNIQUE KEY uk_user_event (user_id, event_id);
  ELSEIF NOT EXISTS (SELECT 1 FROM information_schema.statistics
                     WHERE table_schema = DATABASE() AND table_name = 'notification'
                       AND index_name = 'uk_user_event') THEN
    ALTER TABLE notification ADD UNIQUE KEY uk_user_event (user_id, event_id);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.statistics
                 WHERE table_schema = DATABASE() AND table_name = 'notification'
                   AND index_name = 'uk_user_event' AND non_unique = 0
                 GROUP BY index_name
                 HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index) = 'user_id,event_id'
                    AND COUNT(*) = 2 AND COUNT(sub_part) = 0) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Invalid uk_user_event';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                 WHERE table_schema = DATABASE() AND table_name = 'notification'
                   AND column_name = 'event_id' AND character_maximum_length = 64
                   AND is_nullable = 'YES') THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Invalid event_id';
  END IF;
END$$
DELIMITER ;
CALL blog_v31_notification_upgrade();
DROP PROCEDURE blog_v31_notification_upgrade;
