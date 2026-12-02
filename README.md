# DevHub Batch Platform

Monorepo gồm 3 lớp độc lập cho hệ thống batch scheduler:

```
devhub-batch/
├── devhub-batch-core/   Engine scheduler thuần JDBC (Scheduler, TaskJob,
│                        Repository, Misfire/Planner, AES-GCM + HexCodec).
│                        Không dính HTTP/framework — chạy standalone CLI hoặc thư viện.
├── devhub-batch-api/    Spring Boot 3 facade: REST + WebSocket, JWT (hex-HMAC),
│                        read model JDBC, scheduler chạy embedded.
├── devhub-batch-web/    Next.js 16 + shadcn/ui Ops Console: dashboard, tasks,
│                        log viewer realtime, workers, tạo task với cron preview,
│                        Danh mục Job (registry) + link lên lịch.
├── scripts/             CI gates (no-Base64 policy CVE-2026-114938).
└── docker-compose.yml   MySQL 8 + API + Web, một lệnh dựng full stack.
```

## Luồng dữ liệu

```
Web (Next.js)  ──REST/WS──▶  API (Spring Boot 3)  ──TaskRepository──▶  Core engine
                                   │                                    │
                                   └──────── JdbcTemplate read ─────────┤
                                                                        ▼
                                                            MySQL 8 / H2 (demo)
                                              SYS_SCHEDULED_TASKS · SYS_TASK_EXECUTION_LOGS
                                              SYS_SCHEDULER_WORKERS · SYS_BATCH_MIGRATIONS
```

Nguyên tắc: **ghi** phải đi qua `TaskRepository` của core (validation cron,
NEXT_RUN_AT planning Y5, claim atomic Y1); API chỉ thêm read model (phân trang,
thống kê) và KHÔNG BAO GIỜ issue UPDATE riêng vào SYS_ tables.

## Phân nhánh Job theo package + Danh mục Job (registry)

Cây nhánh trên Job Board **load từ package của job** (`SYS_SCHEDULED_TASKS.BEAN_CLASS`),
không suy luận từ tên task. Quy tắc nằm ở MỘT chỗ — `JobTaxonomy` (api), kết quả trả
kèm mỗi TaskDto (`jobSite / jobSystem / jobFunction`), web chỉ render:

```
com.devhub.batch.api.demo.DemoHelloJob        → site DEMO · system GEN   · function DemoHelloJob
com.devhub.batch.api.AA.A0.AAA0_0100          → site AA   · system A0    · function AAA0_0100
com.devhub.batch.api.AA.A0.AAA0_0100.JobImpl  → site AA   · system A0    · function AAA0_0100
com.devhub.batch.api.AA.A0.A1.AAA0_0100.JobImpl → site AA · system A0    · function A1/AAA0_0100
com.company.legacy.OldJob                     → site OTHER (task vẫn hiển thị)
```

Trang **Danh mục Job** (`/jobs`, menu trên top bar) là registry quét classpath:

- `JobClassScanner` tìm mọi class `extends Runner` dưới
  `batch.api.job-scan.base-packages` (mặc định `com.devhub.batch.api`) — job
  không phải Spring bean nên quét classpath là cách duy nhất;
- metadata mỗi job khai báo bằng annotation optional trong core:
  `@BatchJob(name, description)` + `@BatchParam(name, type, required,
  defaultValue, masked, description)` (repeatable, subclass kế thừa);
- hiển thị: nhánh site → hệ thống → chức năng, tham số khai báo, các task
  đang dùng, và **cảnh báo orphan** (task trỏ BEAN_CLASS không còn tồn tại —
  schedule sẽ fail khi tới hạn);
- nút **"Lên lịch cho job này"** (ADMIN) link về `/?job=<FQN>`: Job Board mở
  sẵn form tạo task prefill beanClass + functionCode gợi ý + tham số mặc định
  từ `@BatchParam`; form cũng cho chọn job từ danh sách thay vì gõ tay FQN.

## Bảo mật

- Token đăng nhập: `v1.<hex(payload)>.<hex(HMAC-SHA256)>` — hex 100%, đúng chính
  sách cấm JDK Base64 decoder của CVE-2026-114938 (`scripts/check-no-base64.sh`
  chặn ở CI). Secrets cấu hình dạng hex/`enc:<hex>`, không Base64.
- 2 vai trò: **ADMIN** (tạo/sửa/xóa/pause/resume/trigger) và **VIEWER** (chỉ xem).
- **Tài khoản demo chỉ tồn tại trong profile `demo`** (application-demo.yml).
  Các profile khác KHÔNG còn mật khẩu mặc định: user cấu hình không có mật
  khẩu → bị bỏ qua, không ai đăng nhập được → console mở luồng
  **First-run Setup** (`GET /api/setup/status` → `setupRequired=true`).
- **First-run Setup** (bắt buộc trước production): mã bootstrap một lần
  `BATCH_SETUP_TOKEN` mở `POST /api/setup/bootstrap` — tạo admin đầu tiên
  (BCrypt, persist `data/setup-state.json`, chmod 600) rồi **khóa setup vĩnh
  viễn** (`409 SETUP_LOCKED`). `POST /api/setup/db-test` kiểm tra kết nối +
  schema DB (chỉ đọc) trước khi dùng thật.
- **Production fail-fast:** profile `production` thiếu `DB_URL` /
  `DB_USERNAME` / `BATCH_DB_PASSWORD` / secret JWT riêng / tài khoản admin →
  ứng dụng dừng khởi động và in đúng tên biến còn thiếu
  (`ProductionStartupGuard`). Profile khác được audit WARN trong log
  (`StartupSecurityAuditor`). Production cấm H2, cấm bật cùng `demo`.
- **Đổi mật khẩu:** nút "Đổi mật khẩu" trên console hoặc
  `POST /api/auth/change-password` — kiểm tra mật khẩu hiện tại, BCrypt và
  persist override (sống qua restart).
- Dockerfile API dùng `eclipse-temurin:25.0.5.1_2-jre` + `-XX:-UseBASE64Intrinsics`.

## Chạy demo nhanh (không cần MySQL)

```bash
mvn -B -ntp -pl devhub-batch-api -am package -DskipTests
java -Dslf4j.provider=ch.qos.logback.classic.spi.LogbackServiceProvider \
     -jar devhub-batch-api/target/devhub-batch-api.jar --spring.profiles.active=demo
# API: http://localhost:8080 — H2 file ./data/batch-demo, seed 15 task + ~600 log
# (nhánh DEMO/GO/ZZ dựng từ package của job class)
# Tài khoản: admin/admin123, viewer/viewer123
```

Web: xem `devhub-batch-web/README.md` (`bun install && bun run dev`).

**DB demo cũ bị thiếu task theo package mới?** `DemoTaskTopUp` (profile demo,
idempotent) bổ túc tự động: giữ nguyên task đang có, thêm task mẫu còn thiếu
cho `GO/A4` + `ZZ/A0/ZZA0_13xx–1401` ở trạng thái **PAUSED** — xuất hiện trên
Job Board nhưng scheduler không tự chạy lịch; muốn chạy thử thì bấm "Chạy ngay"
(run một lần, xong trả lại PAUSED). Log: `event=demo.topup added=…`.

## Chạy production stack

Xem **[docs/DEPLOYMENT.md](docs/DEPLOYMENT.md)** — hướng dẫn đầy đủ:
profile `production` (fail-fast khi thiếu cấu hình an toàn), luồng
**First-run Setup** (kiểm tra DB → tạo admin đầu tiên bằng mã bootstrap một
lần → khóa setup), checklist an toàn trước khi quảng bá.

```bash
mvn -B -ntp -DskipTests package
export MYSQL_ROOT_PASSWORD=... BATCH_API_JWT_SECRET_HEX=<64 hex> ...
docker compose up -d --build
# web: http://localhost:3000 · api: http://localhost:8080
```

> Stack compose trên dùng profile `mysql` với giá trị mặc định để dựng nhanh —
> **chỉ dùng local/staging**. Môi trường thật đặt
> `SPRING_PROFILES_ACTIVE=production` theo docs/DEPLOYMENT.md; thiếu cấu hình
> an toàn ứng dụng sẽ dừng khởi động và in đúng tên biến còn thiếu.

## API v1

| Method | Path | Vai trò |
|---|---|---|
| POST | `/api/auth/login` | public |
| POST | `/api/auth/change-password` (body `{currentPassword, newPassword}`) | authenticated |
| GET | `/api/setup/status` (setupRequired/bootstrapTokenConfigured/setupLocked) | public |
| POST | `/api/setup/db-test` (header `X-Setup-Token`, chỉ đọc — kiểm tra DB + schema) | setup gate |
| POST | `/api/setup/bootstrap` (header `X-Setup-Token` — tạo admin đầu tiên, sau đó khóa vĩnh viễn) | setup gate |
| GET | `/api/tasks?page&size&status&q&sort&dir` | authenticated |
| GET | `/api/tasks/{id}` | authenticated |
| GET | `/api/tasks/{id}/logs?page&size&status&from&to&runId` | authenticated |
| POST | `/api/tasks` | ADMIN |
| PUT | `/api/tasks/{id}` (body gồm `resumeAfterSave`) | ADMIN |
| POST | `/api/tasks/{id}/pause` · `/resume` | ADMIN |
| POST | `/api/tasks/{id}/reactivate` (ERROR/TIMEOUT/DEAD → SCHEDULED, tường minh) | ADMIN |
| POST | `/api/tasks/{id}/trigger` (body tuỳ chọn `{"parameters": ...}`) → `TriggerResponse{runId,restoreStatus,status=REQUESTED}` | ADMIN |
| DELETE | `/api/tasks/{id}` | ADMIN |
| GET | `/api/jobs/catalog` (job registry: class + nhánh package + tham số + task đang dùng + orphan) | authenticated |
| POST | `/api/jobs/catalog/refresh` (quét lại classpath sau deploy) | ADMIN |
| GET | `/api/diagnostics/schema` (so khớp cột DB với mã nguồn) | ADMIN |
| GET | `/api/workers` | authenticated |
| GET | `/api/stats/summary` · `/api/stats/timeline?hours` · `/api/stats/latest-failure` | authenticated |
| POST | `/api/cron/check` (trả 5 lần chạy kế tiếp) | authenticated |
| WS | `/ws/events?token=...` (event: `task`, `log`, `workers`, `task_removed`) | authenticated |

## Run tracking & parameters (data contract)

- **Chạy ngay ≠ đã chạy.** `POST /trigger` chỉ *tiếp nhận* yêu cầu và sinh
  `runId` (`RyyyyMMddHHmmss-<12 hex>`). Response `status=REQUESTED`; scheduler
  claim → worker chạy → execution log mang đúng `runId` đó (cột `RUN_ID` trong
  `SYS_TASK_EXECUTION_LOGS`), kèm `TRIGGER_TYPE=MANUAL|SCHEDULED` và snapshot
  tham số hiệu lực.
- **Chạy thử MỘT lần cho task lỗi/tạm dừng.** `POST /trigger` được nhận ở cả
  `PAUSED/ERROR/TIMEOUT/DEAD` (policy trong `TaskService.RUNNABLE_STATUSES`):
  yêu cầu chỉ ghi trigger stamp (`LAST_TRIGGER_*`), KHÔNG đổi STATUS, KHÔNG
  động `NEXT_RUN_AT`; scheduler có queue riêng (`findPendingManualRuns`) claim
  chúng; khi chạy xong, `PRE_RUN_STATUS` (captured lúc claim) được khôi phục —
  PAUSED ở lại PAUSED, task lỗi giữ diagnostic, lịch không bao giờ tự bật lại.
  Response mang `restoreStatus` để UI hiển thị đúng ngữ nghĩa này. `RUNNING` → 409
  `TASK_STATE_CONFLICT`; khi còn yêu cầu chờ → 409 `RUN_REQUEST_PENDING`
  (không ghi đè runId cũ). Quay lại lịch là thao tác tường minh:
  `POST /reactivate` (chỉ ERROR/TIMEOUT/DEAD, tính lại `NEXT_RUN_AT`).
- **Edit lifecycle (Pause → Edit → Resume):** sửa chỉ được khi task ở
  `PAUSED` (hoặc `ERROR/TIMEOUT/DEAD` để xử lý sự cố). `SCHEDULED` → 409 kèm
  hướng dẫn pause; `RUNNING` → 409 khóa. Lưu **giữ nguyên trạng thái** (không
  tự resume); chỉ `resumeAfterSave=true` (nút "Lưu & tiếp tục lịch") mới
  resume sau khi người dùng xác nhận. Đổi cron/timezone tính lại `NEXT_RUN_AT`
  ngay cả khi đang PAUSED (`updatePlannedNextRun`).
- **Parameters:** mặc định của task lưu `SYS_SCHEDULED_TASKS.PARAMETERS`
  (JSON object); lần Chạy ngay có thể override từng key (merge nông, override
  thắng). Runner nhận snapshot qua `Runner.execute(taskName, parametersJson)`
  / `getParameters()` — bean cũ không đổi vẫn chạy được.
- **Secret masking:** giá trị của key nhạy cảm (password/token/api key/
  credential...) bị che `***MASKED***` trước khi lưu vào task/log/UI. Secret
  phải truyền bằng tham chiếu (ví dụ `vault:...`), không inline. Snapshot
  trong log an toàn để xem và tái hiện.
- **Log history:** `GET /api/tasks/{id}/logs` phân trang, lọc theo
  `status` (SUCCESS/FAILED/TIMEOUT), khoảng thời gian (`from`/`to` UTC
  `yyyy-MM-ddTHH:mm:ss`) và `runId`. `RESULT` là output Runner (log buffer) —
  chưa gồm stdout/stderr console; nếu cần console log thật thì phải thiết kế
  thu thập riêng (kèm giới hạn dung lượng + masking).
- **Lỗi database có mã:** mọi lỗi repository trả JSON
  `{status, code, message, timestamp}` — `code` phân loại
  (`DB_SCHEMA_MISMATCH`, `DB_ERROR`, `TASK_STATE_CONFLICT`,
  `RUN_REQUEST_PENDING`, `UNIQUE_VIOLATION`, `VALIDATION`...). Chi tiết SQL
  (SQLState, vendor errorCode, nguyên nhân gốc, taskId/runId) chỉ nằm ở log
  server (`event=repo.<op>_failed`), không bao giờ trả cho client.
- **Schema verification:** `SchemaDiagnostics` đối chiếu cột thực tế của
  `SYS_SCHEDULED_TASKS`/`SYS_TASK_EXECUTION_LOGS` với mã nguồn: log WARN lúc
  startup, endpoint `GET /api/diagnostics/schema` cho ADMIN, và quy lỗi thiếu
  cột về `DB_SCHEMA_MISMATCH` thay vì 500 chung chung. H2 demo tự nâng cấp
  bảng cũ bằng `ADD COLUMN IF NOT EXISTS`; MySQL qua migration
  `V20260816` + `V20260817` (guarded, idempotent).

## CI

`.github/workflows/ci.yml`: Temurin **25.0.5.1** (patched JDK) → no-Base64 gate →
`mvn verify` (unit + Testcontainers MySQL IT) → docker build API + Web.

## Ghi chú kỹ thuật

- Core jar là shaded CLI jar nên mang theo `slf4j-simple`; API ép provider Logback
  bằng `-Dslf4j.provider=ch.qos.logback.classic.spi.LogbackServiceProvider`.
- Demo profile dùng H2 MODE=MySQL với `sql/h2-schema.sql` (schema MySQL migrations
  V20260815 + V20260816 dùng PREPARE/EXECUTE chỉ chạy được trên MySQL thật).
- Realtime không cắm hook vào core: poller tail `SYS_TASK_EXECUTION_LOGS` theo ID
  tăng dần + diff fingerprint 2 bảng còn lại (bảng nhỏ; production lớn nên thêm
  version column/trigger).
- Timestamps lưu wall-clock Asia/Ho_Chi_Minh; API set `user.timezone` mặc định,
  container đặt `TZ` tương ứng.
