-- ============================================================
-- Engagement suite (1/2): per-user watchlist ("Dashboard của riêng tôi")
-- Pin tasks/workers để dashboard hiển thị widget cá nhân và cảnh báo
-- bất thường (task fail, worker mất heartbeat) theo phạm vi người dùng.
--
-- USERNAME tham chiếu tài khoản console (AuthService): tài khoản sống trong
-- cấu hình + setup-state.json nên không có bảng SYS_USERS để FK tới — ràng
-- buộc enforce ở tầng service (authen bắt buộc trước khi gọi API).
-- ENTITY_ID giữ VARCHAR(120) chung cho cả hai loại entity:
--   TASK   → chữ số của SYS_SCHEDULED_TASKS.ID (BIGINT)
--   WORKER → SYS_SCHEDULER_WORKERS.WORKER_ID (VARCHAR(120))
-- ============================================================

CREATE TABLE IF NOT EXISTS SYS_USER_WATCHLIST (
    ID          BIGINT       PRIMARY KEY AUTO_INCREMENT,
    USERNAME    VARCHAR(120) NOT NULL,
    ENTITY_TYPE VARCHAR(20)  NOT NULL,
    ENTITY_ID   VARCHAR(120) NOT NULL,
    CREATED_AT  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY UK_USER_WATCH (USERNAME, ENTITY_TYPE, ENTITY_ID),
    INDEX IDX_WATCH_USER (USERNAME, ENTITY_TYPE)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
