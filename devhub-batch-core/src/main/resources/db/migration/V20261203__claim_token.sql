-- ============================================================
-- DevHub Batch Core — claim token fence (F-08, PR #12 review round 2)
-- Mỗi lần claim sinh CLAIM_TOKEN riêng (UUID); finalize (updateAfterRun)
-- chỉ nhận diện được claim phát ra nó. WORKER_ID không phân biệt được hai
-- lần claim của CÙNG một worker (old run finalize muộn sau khi chính nó
-- claim lại) — CLAIM_TOKEN thì có.
-- Idempotent guarded ALTER, mirrors V20261202 style. MySQL 8.
-- Safe online: ALGORITHM=INPLACE, LOCK=NONE.
-- ============================================================

SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='SYS_SCHEDULED_TASKS' AND column_name='CLAIM_TOKEN')=0, 'ALTER TABLE SYS_SCHEDULED_TASKS ADD COLUMN CLAIM_TOKEN VARCHAR(64) NULL, ALGORITHM=INPLACE, LOCK=NONE', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
