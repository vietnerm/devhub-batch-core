-- V20261204: SYS_BATCH_SOURCE_FILE — mã nguồn batch lưu trong DB thay vì Git
-- (mở rộng "soạn thảo trên console → biên dịch động → export dự án Maven").
--
-- TASK_ID NOT NULL + FK CASCADE trùng quy ước SYS_TASK_EXECUTION_LOGS: mã nguồn
-- luôn gắn với một task thật (controller kiểm tra task tồn tại trước khi lưu)
-- và xóa task thì mã nguồn theo task biến mất, không để mồ côi.
--
-- COMPILE_STATUS: DRAFT (chưa biên dịch / vừa sửa) → COMPILED | ERROR.
-- ENTRY_CLASS: binary name của class trong FILE_PATH này extends Runner và
-- concrete (do trình quét bytecode xác định sau khi biên dịch) — null với
-- helper class. COMPILED_CLASSES: zip chứa các file .class sinh ra từ đúng
-- file nguồn này (kể cả inner class), dùng cho export và chạy động.
--
-- FILE_PATH dùng dấu "/" (com/example/DemoBatch.java) — cùng format với đường
-- dẫn src/main/java khi export.

CREATE TABLE SYS_BATCH_SOURCE_FILE (
    ID               BIGINT       PRIMARY KEY AUTO_INCREMENT,
    TASK_ID          BIGINT       NOT NULL,
    FILE_PATH        VARCHAR(500) NOT NULL,
    FILE_CONTENT     LONGTEXT     NOT NULL,
    CONTENT_HASH     CHAR(64)     NOT NULL,
    ENTRY_CLASS      VARCHAR(500) NULL,
    COMPILE_STATUS   VARCHAR(20)  NOT NULL DEFAULT 'DRAFT',
    COMPILE_LOG      MEDIUMTEXT   NULL,
    COMPILED_CLASSES LONGBLOB     NULL,
    COMPILED_AT      DATETIME     NULL,
    CREATED_AT       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UPDATED_AT       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT UK_BATCH_SOURCE UNIQUE (TASK_ID, FILE_PATH),
    FOREIGN KEY (TASK_ID) REFERENCES SYS_SCHEDULED_TASKS(ID) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX IDX_BATCH_SOURCE_TASK ON SYS_BATCH_SOURCE_FILE (TASK_ID);
