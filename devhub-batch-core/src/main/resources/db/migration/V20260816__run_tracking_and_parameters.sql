-- ============================================================
-- DevHub Batch Core — run tracking + task parameters (V2)
-- Adds:
--   SYS_SCHEDULED_TASKS.PARAMETERS          task default parameters (JSON object)
--   SYS_SCHEDULED_TASKS.LAST_TRIGGER_*      pending/active run request (runId,
--                                           MANUAL|SCHEDULED, requested at/by,
--                                           effective parameters snapshot)
--   SYS_TASK_EXECUTION_LOGS.RUN_ID          correlation id of the run request
--   SYS_TASK_EXECUTION_LOGS.TRIGGER_TYPE    MANUAL | SCHEDULED
--   SYS_TASK_EXECUTION_LOGS.PARAMETERS_SNAPSHOT masked effective parameters
-- Idempotent guarded ALTERs, mirrors V20260815 style. MySQL 8.
-- ============================================================

-- --- SYS_SCHEDULED_TASKS -----------------------------------------------------
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_SCHEDULED_TASKS' AND column_name='PARAMETERS')=0, 'ALTER TABLE SYS_SCHEDULED_TASKS ADD COLUMN PARAMETERS TEXT NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_SCHEDULED_TASKS' AND column_name='LAST_TRIGGER_ID')=0, 'ALTER TABLE SYS_SCHEDULED_TASKS ADD COLUMN LAST_TRIGGER_ID VARCHAR(64) NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_SCHEDULED_TASKS' AND column_name='LAST_TRIGGER_TYPE')=0, 'ALTER TABLE SYS_SCHEDULED_TASKS ADD COLUMN LAST_TRIGGER_TYPE VARCHAR(20) NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_SCHEDULED_TASKS' AND column_name='LAST_TRIGGER_AT')=0, 'ALTER TABLE SYS_SCHEDULED_TASKS ADD COLUMN LAST_TRIGGER_AT DATETIME NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_SCHEDULED_TASKS' AND column_name='LAST_TRIGGERED_BY')=0, 'ALTER TABLE SYS_SCHEDULED_TASKS ADD COLUMN LAST_TRIGGERED_BY VARCHAR(120) NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_SCHEDULED_TASKS' AND column_name='LAST_TRIGGER_PARAMS')=0, 'ALTER TABLE SYS_SCHEDULED_TASKS ADD COLUMN LAST_TRIGGER_PARAMS TEXT NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- --- SYS_TASK_EXECUTION_LOGS -------------------------------------------------
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_TASK_EXECUTION_LOGS' AND column_name='RUN_ID')=0, 'ALTER TABLE SYS_TASK_EXECUTION_LOGS ADD COLUMN RUN_ID VARCHAR(64) NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_TASK_EXECUTION_LOGS' AND column_name='TRIGGER_TYPE')=0, 'ALTER TABLE SYS_TASK_EXECUTION_LOGS ADD COLUMN TRIGGER_TYPE VARCHAR(20) NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_TASK_EXECUTION_LOGS' AND column_name='PARAMETERS_SNAPSHOT')=0, 'ALTER TABLE SYS_TASK_EXECUTION_LOGS ADD COLUMN PARAMETERS_SNAPSHOT TEXT NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='SYS_TASK_EXECUTION_LOGS' AND index_name='IDX_LOG_RUN')=0, 'ALTER TABLE SYS_TASK_EXECUTION_LOGS ADD INDEX IDX_LOG_RUN (RUN_ID)', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
