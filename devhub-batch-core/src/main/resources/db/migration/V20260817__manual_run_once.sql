-- ============================================================
-- DevHub Batch Core — one-shot manual run for failed/paused tasks (V3)
-- Adds:
--   SYS_SCHEDULED_TASKS.PRE_RUN_STATUS  status a row held before a one-shot
--                                       manual run claimed it; restored when
--                                       the run finishes (PAUSED stays paused,
--                                       ERROR/TIMEOUT/DEAD keep diagnostics,
--                                       the schedule is never silently resumed).
-- Also re-guards every V20260816 column: databases whose V20260816 run was
-- interrupted (or was never applied because BATCH_MIGRATE_ON_STARTUP=false)
-- get the missing run-tracking columns here instead of failing
-- requestManualRun with "unknown column" at run time.
-- Idempotent guarded ALTERs, mirrors V20260816 style. MySQL 8.
-- ============================================================

-- --- SYS_SCHEDULED_TASKS -----------------------------------------------------
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_SCHEDULED_TASKS' AND column_name='PARAMETERS')=0, 'ALTER TABLE SYS_SCHEDULED_TASKS ADD COLUMN PARAMETERS TEXT NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_SCHEDULED_TASKS' AND column_name='LAST_TRIGGER_ID')=0, 'ALTER TABLE SYS_SCHEDULED_TASKS ADD COLUMN LAST_TRIGGER_ID VARCHAR(64) NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_SCHEDULED_TASKS' AND column_name='LAST_TRIGGER_TYPE')=0, 'ALTER TABLE SYS_SCHEDULED_TASKS ADD COLUMN LAST_TRIGGER_TYPE VARCHAR(20) NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_SCHEDULED_TASKS' AND column_name='LAST_TRIGGER_AT')=0, 'ALTER TABLE SYS_SCHEDULED_TASKS ADD COLUMN LAST_TRIGGER_AT DATETIME NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_SCHEDULED_TASKS' AND column_name='LAST_TRIGGERED_BY')=0, 'ALTER TABLE SYS_SCHEDULED_TASKS ADD COLUMN LAST_TRIGGERED_BY VARCHAR(120) NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_SCHEDULED_TASKS' AND column_name='LAST_TRIGGER_PARAMS')=0, 'ALTER TABLE SYS_SCHEDULED_TASKS ADD COLUMN LAST_TRIGGER_PARAMS TEXT NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_SCHEDULED_TASKS' AND column_name='PRE_RUN_STATUS')=0, 'ALTER TABLE SYS_SCHEDULED_TASKS ADD COLUMN PRE_RUN_STATUS VARCHAR(20) NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- --- SYS_TASK_EXECUTION_LOGS -------------------------------------------------
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_TASK_EXECUTION_LOGS' AND column_name='RUN_ID')=0, 'ALTER TABLE SYS_TASK_EXECUTION_LOGS ADD COLUMN RUN_ID VARCHAR(64) NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_TASK_EXECUTION_LOGS' AND column_name='TRIGGER_TYPE')=0, 'ALTER TABLE SYS_TASK_EXECUTION_LOGS ADD COLUMN TRIGGER_TYPE VARCHAR(20) NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_TASK_EXECUTION_LOGS' AND column_name='PARAMETERS_SNAPSHOT')=0, 'ALTER TABLE SYS_TASK_EXECUTION_LOGS ADD COLUMN PARAMETERS_SNAPSHOT TEXT NULL', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='SYS_TASK_EXECUTION_LOGS' AND index_name='IDX_LOG_RUN')=0, 'ALTER TABLE SYS_TASK_EXECUTION_LOGS ADD INDEX IDX_LOG_RUN (RUN_ID)', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- Drain stale PRE_RUN_STATUS values left by interrupted one-shot runs of
-- older builds (the column did not exist before, so this is a no-op on
-- fresh installs — kept for idempotent re-runs after manual fixes).
UPDATE SYS_SCHEDULED_TASKS SET PRE_RUN_STATUS = NULL WHERE STATUS NOT IN ('RUNNING');
