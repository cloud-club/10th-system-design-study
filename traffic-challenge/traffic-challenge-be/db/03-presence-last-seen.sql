SET @ddl = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'presence_sessions'
      AND SEQ_IN_INDEX = 1 AND COLUMN_NAME = 'last_seen' AND IS_VISIBLE = 'YES'
), 'DO 0', 'CREATE INDEX idx_presence_last_seen ON presence_sessions(last_seen)');
PREPARE migration FROM @ddl;
EXECUTE migration;
DEALLOCATE PREPARE migration;
