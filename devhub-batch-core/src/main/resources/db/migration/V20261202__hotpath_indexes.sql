-- ============================================================
-- DevHub Batch Core — hot-path indexes (G1) [F-01, F-02, F-03]
-- findDueTasks/findPendingManualRuns composite + drop dead index.
-- Idempotent guarded ALTERs, mirrors V20260815 style. MySQL 8.
-- Safe online: ALGORITHM=INPLACE, LOCK=NONE — chạy sau snapshot
-- XtraBackup, ngoài giờ cao điểm (mục 7.1 báo cáo).
-- ============================================================

-- IDX_TASKS_DUE: phủ WHERE STATUS='SCHEDULED' AND NEXT_RUN_AT <= ?
--   và ORDER BY NEXT_RUN_AT ASC, PRIORITY DESC.
--   Round 3 (PR #12 review): cột NEXT_RUN_AT phải đứng TRƯỚC PRIORITY để
--   điều kiện NEXT_RUN_AT <= ? thành range scan thật trên index — query chỉ
--   chạm các task ĐÃ đến hạn, không quét qua đám SCHEDULED chưa đến hạn
--   (bản (STATUS, PRIORITY DESC, NEXT_RUN_AT) cũ phải đi qua mọi entry
--   SCHEDULED theo thứ tự priority rồi mới lọc due bằng ICP). Thứ tự dispatch
--   đổi theo: đến hạn trước, priority chỉ là tiebreak cùng mốc giờ — chống
--   đói các task quá hạn lâu thay vì ưu tiên task cao cấp chưa đến giờ.
SET @sql = IF((SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='SYS_SCHEDULED_TASKS' AND index_name='IDX_TASKS_DUE')=0, 'ALTER TABLE SYS_SCHEDULED_TASKS ADD INDEX IDX_TASKS_DUE (STATUS, NEXT_RUN_AT, PRIORITY DESC), ALGORITHM=INPLACE, LOCK=NONE', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- IDX_TASKS_MANUAL: phủ findPendingManualRuns
--   WHERE LAST_TRIGGER_TYPE='MANUAL' ... AND STATUS IN (...) ORDER BY LAST_TRIGGER_AT.
SET @sql = IF((SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='SYS_SCHEDULED_TASKS' AND index_name='IDX_TASKS_MANUAL')=0, 'ALTER TABLE SYS_SCHEDULED_TASKS ADD INDEX IDX_TASKS_MANUAL (LAST_TRIGGER_TYPE, STATUS, LAST_TRIGGER_AT), ALGORITHM=INPLACE, LOCK=NONE', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- IDX_REQUEUE_STATUS: index chết — không query nào lọc REQUEUE_ON_FAILURE (F-03).
SET @sql = IF((SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='SYS_SCHEDULED_TASKS' AND index_name='IDX_REQUEUE_STATUS')>0, 'ALTER TABLE SYS_SCHEDULED_TASKS DROP INDEX IDX_REQUEUE_STATUS, ALGORITHM=INPLACE, LOCK=NONE', 'SELECT 1'); PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- Kiểm chứng sau khi áp dụng (chạy tay, không nằm trong migration):
--   EXPLAIN FORMAT=TREE SELECT * FROM SYS_SCHEDULED_TASKS
--     WHERE STATUS='SCHEDULED' AND NEXT_RUN_AT <= UTC_TIMESTAMP()
--     ORDER BY NEXT_RUN_AT ASC, PRIORITY DESC LIMIT 5;
--   Kỳ vọng: range scan trên IDX_TASKS_DUE, KHÔNG còn "filesort"/"Index merge".
--   (batch-doctor C01/C02 tự kiểm tra hai điều này; IT MySqlMigrationsIT còn
--   chứng minh thêm với dữ liệu đại diện — 10k task chưa đến hạn + đám due —
--   số dòng index thực tế đọc phải giới hạn trong đám due, không quét hết.)
