# Kế hoạch: Cây nhánh Job Board load từ package + trang Danh mục Job (Registry)

> Trạng thái: **ĐÃ DUYỆT — đã triển khai xong (xem report kèm: `docs/job-registry-package-tree-report.md`).
> Các điểm mở ở mục 7 áp dụng phương án khuyến nghị.**

---

## 1. Mục tiêu (theo yêu cầu của anh)

1. **Cây nhánh trên Job Board phải được load từ package của job**, không còn suy luận từ tên task:
   - `com.devhub.batch.api.demo.DemoHelloJob` → nhánh **site = DEMO**
   - `com.devhub.batch.api.AA.A0.AAA0_0100` → nhánh **site = AA → hệ thống = A0 → chức năng = AAA0_0100**
2. **Một chương trình quét batch java đã đăng ký (job registry/catalog)**: biết trong chương trình có những task java nào, tham số gì — hiển thị trên **một trang riêng**, và **link được về trang console hiện tại để lên schedule** cho job đó.

---

## 2. Hiện trạng code (em đã đọc, có bằng chứng cụ thể)

| Vấn đề | Hiện trạng | File |
| --- | --- | --- |
| Nguồn cây nhánh | Dựng từ regex **tên task** `^([A-Z]{2})([A-Z0-9]{2})_(\d{4})_(.+)$` → site/module/system/function; không khớp thì rơi nhóm OTHER/GEN | `devhub-batch-web/src/lib/board-tree.ts` (dòng 12, 65–100) |
| Dữ liệu package | **Đã có sẵn**: `SYS_SCHEDULED_TASKS.BEAN_CLASS` lưu FQN của job; `TaskDto` trả `beanClass` về web nhưng **chưa được dùng** để dựng cây | `ScheduledTask.java` (dòng 15), `TaskDtos.java` (dòng 13), `batch-types.ts` (dòng 8) |
| Cách job chạy | Job là class thường **extends `Runner`**, KHÔNG phải Spring bean — `TaskJob.invokeHandler()` dùng `Class.forName(beanClass)` + reflection | `TaskJob.java` (dòng 210–227), `Runner.java` |
| Nhập BEAN_CLASS khi tạo task | Text input tự do + **hardcode** mảng `DEMO_BEANS` 4 class demo ngay trong component | `task-form-dialog.tsx` (dòng 41–46, 364–378) |
| Tham số job | JSON tự do (flat object), mask ở `TaskParams`; **chưa có metadata per-job** (kiểu/bắt buộc/mặc định) | `TaskParams.java` |
| Trang web | Next.js App Router chỉ có **1 route** `src/app/page.tsx` → `AppShell` → OpsConsole | `devhub-batch-web/src/app/` |
| Quy ước lint | React 19 cấm setState-in-effect; AGENTS.md cảnh báo Next.js 16 có API khác tài liệu cũ — phải đối chiếu `node_modules/next/dist/docs/` khi code | `devhub-batch-web/AGENTS.md` |

Hệ quả: nhánh trên giao diện phụ thuộc vào việc **đặt tên task đúng chuẩn**, còn package thật của job (nguồn chân lý duy nhất) thì bị bỏ qua.

---

## 3. Thiết kế đề xuất

### 3.1 Quy tắc phân nhánh từ package (điểm cần anh xác nhận đầu tiên)

Bỏ prefix `com.devhub.batch.api.`, phần còn lại tách theo `.`:

- **site** = segment đầu tiên
- **hệ thống (system)** = segment thứ hai (không có → nhóm `GEN`/"chung")
- **chức năng (function)** = segment thứ ba nếu có; nếu không có thì dùng **tên class**
- Segment sâu hơn mức 3 (nếu sau này có) gộp vào nhánh chức năng dạng đường dẫn `A1/A2`
- Class **không nằm dưới** `com.devhub.batch.api` → nhóm `OTHER` (task vẫn hiển thị, không vỡ UI)

| FQN (BEAN_CLASS) | Site | Hệ thống | Chức năng |
| --- | --- | --- | --- |
| `com.devhub.batch.api.demo.DemoHelloJob` | **DEMO** | GEN | DemoHelloJob |
| `com.devhub.batch.api.AA.A0.AAA0_0100` (class tên `AAA0_0100`) | **AA** | **A0** | **AAA0_0100** |
| `com.devhub.batch.api.AA.A0.AAA0_0100.JobImpl` (class nằm trong package chức năng) | **AA** | **A0** | **AAA0_0100** |
| `com.devhub.batch.api.AA.A0.A1.AAA0_0100.JobImpl` (sâu hơn 3 mức) | AA | A0 | A1/AAA0_0100 |
| `com.company.legacy.OldJob` | OTHER | GEN | OldJob |

Quy tắc này xử lý đúng **cả hai ví dụ của anh**, kể cả 2 biến thể đặt class (class trùng mã chức năng, hoặc class nằm trong package chức năng).

**Nơi đặt quy tắc — chỉ MỘT chỗ**: parser `JobTaxonomy` (Java, module `devhub-batch-api`). Backend tự parse và trả thẳng `jobSite / jobSystem / jobFunction` trong `TaskDto` → frontend **không tự viết lại rule bằng TS** (tránh lệch nhau giữa Java/TS). Trang catalog dùng lại cùng parser đó.

### 3.2 Thành phần A — Backend: parser + mở rộng TaskDto

- Thêm `api/service/JobTaxonomy.java`: `parse(beanClass)` → record `JobBranch(site, system, function)` + hàm `deriveFunctionCode()` (gợi ý mã chức năng khi tạo task mới).
- `TaskDtos.TaskDto` thêm 3 field `jobSite`, `jobSystem`, `jobFunction` (null-safe với beanClass rỗng); cập nhật `TaskDto.fromModel` và `TaskRowMapper.fromRow` (MapStruct hand-written default method — sửa 1 chỗ).
- Không đổi DB, không đổi core engine — cây suy luận runtime từ `BEAN_CLASS` hiện có.

### 3.3 Thành phần B — Backend: Job Catalog (quét registry)

Vì job **không phải Spring bean**, em quét **classpath** (không quét được qua Spring context):

- `api/service/JobCatalogService.java` dùng `ClassPathScanningCandidateComponentProvider` + `AssignableTypeFilter(Runner.class)` (spring-context có sẵn, **không thêm dependency**):
  - Base packages cấu hình: `batch.job-scan.base-packages` (mặc định `com.devhub.batch.api`) trong `ApiProperties`.
  - Loại abstract/synthetic; kết quả **cache trong bộ nhớ**, chỉ quét lại khi gọi refresh.
- Metadata tham số — thêm 2 annotation **optional** vào module core (job chỉ phụ thuộc core qua `Runner`, không tạo dependency mới):
  - `@BatchJob(name = "...", description = "...")` — gắn trên class job
  - `@BatchParam(name, type, required, defaultValue, masked, description)` — repeatable
  - Job chưa gắn annotation → hiển thị "tham số JSON tự do" + mô tả contract `TaskParams` hiện hành (không bắt buộc phải sửa job cũ ngay).
- Mỗi descriptor trả về: `className`, `simpleName`, `jobSite/jobSystem/jobFunction`, `name/description`, `params[]`, `usage[]` (các task đang dùng job này — query read-only `SELECT ID, TASK_NAME, STATUS FROM SYS_SCHEDULED_TASKS WHERE BEAN_CLASS = :fqn` qua `TaskQueryDao`, đúng nguyên tắc "API không UPDATE vào SYS_ tables").
- **Cảnh báo orphan**: task trong DB trỏ `BEAN_CLASS` không còn tồn tại trên classpath (job bị đổi tên/sửa package) → trang catalog liệt kê để ops biết schedule đang "mù".
- REST:
  - `GET /api/jobs/catalog` — mọi role đã đăng nhập (VIEWER xem được)
  - `POST /api/jobs/catalog/refresh` — chỉ ADMIN (quét lại sau khi deploy bản mới)

Response mẫu:

```json
{
  "generatedAt": "2026-12-02T09:30:00Z",
  "basePackages": ["com.devhub.batch.api"],
  "items": [
    {
      "className": "com.devhub.batch.api.demo.DemoHelloJob",
      "simpleName": "DemoHelloJob",
      "branch": { "site": "DEMO", "system": "GEN", "function": "DemoHelloJob" },
      "name": "Demo hello",
      "description": "Demo batch: deterministic happy-path job",
      "params": [],
      "paramsDeclared": false,
      "usage": [ { "taskId": 7, "taskName": "ZZA0_1303_Catalog_BR_FullIndex", "status": "ERROR" } ]
    }
  ],
  "orphans": [
    { "taskName": "ZZA0_1308_Supplier_Feed_Dead", "missingClass": "com.devhub.batch.api.ZZ.A0.ZZA0_1308.OldFeedJob" }
  ]
}
```

### 3.4 Thành phần C — Web: Job Board dựng cây 3 nhánh từ package

- `board-tree.ts` viết lại `buildBoard()`: dùng `task.jobSite / jobSystem / jobFunction` trả từ backend; giữ nguyên logic đếm trạng thái (done/scheduled/active/failed) và tìm kiếm.
- Cây gọn còn **3 mức**: `Nhánh site` → `Nhánh hệ thống` → `Nhánh module/chức năng` (thay cho 4 mức site→module→system→function hiện nay); task không có nhánh → nhóm `OTHER`.
- `job-board.tsx`: cập nhật `KIND_LABEL` + icon theo kind mới; không đổi tương tác (mở/collapse, filter trạng thái).

```
▼ Nhánh site: ZZ            ● 4  ◐ 3  ✕ 4
  ▼ Nhánh hệ thống: A0
    ▼ Nhánh chức năng: ZZA0_1302
        • ZZA0_1302_Sched_Advocin_Daily        Scheduled · cron 0 0 4 * * *
        • ZZA0_1302_Once_Rebuild               Completed
```

### 3.5 Thành phần D — Web: trang "Danh mục Job" mới + link lên lịch

- Route mới `src/app/jobs/page.tsx` (App Router); nav trên top bar thành 2 tab: **Job Board** (`/`) và **Danh mục Job** (`/jobs`).
- Tách phần auth gate + WebSocket bridge của `AppShell` thành `ConsoleChrome` (client component) dùng chung cho cả 2 trang — tránh lặp logic đăng nhập; tuân thủ rule React 19 (auth đọc localStorage qua `useSyncExternalStore` như hiện tại, không setState-in-effect).
- Nội dung trang (dùng shadcn/ui hiện có):
  - Nhóm theo nhánh site → hệ thống → chức năng; ô tìm kiếm theo class/tên/mô tả.
  - Mỗi job: FQN + nhánh + mô tả (`@BatchJob`), **bảng tham số khai báo** (tên, kiểu, bắt buộc, mặc định, masked), badge số task đang dùng, click mở danh sách task (link sang board).
  - Badge trạng thái class: `OK` / `KHÔNG TỒN TẠI` (orphan).
  - Nút **"Lên lịch cho job này"**: link về `/?job=<FQN>` (chỉ ADMIN; VIEWER ẩn nút).
- Console đọc query `?job=` lúc mount (useState initializer — không vi phạm lint), mở sẵn dialog tạo task **prefill**: `beanClass` = FQN, `functionCode` gợi ý từ nhánh chức năng, `parameters` = JSON dựng từ `defaultValue` của `@BatchParam`. Admin vẫn sửa được mọi trường trước khi lưu.

### 3.6 Cập nhật form tạo task

- `BEAN_CLASS` đổi thành **chọn từ danh sách catalog** (`/api/jobs/catalog`) + vẫn cho nhập tay (job mới chưa deploy).
- Xóa mảng `DEMO_BEANS` hardcode trong `task-form-dialog.tsx`.

### 3.7 Dữ liệu demo (để board demo không sập về 1 nhánh)

14 task seed hiện trỏ `beanClass = com.devhub.batch.api.demo.*` — nếu chỉ đổi rule thì board demo đổ hết về nhánh DEMO. Đề xuất:

- Thêm các **subclass demo đặt đúng package chuẩn**, ví dụ:
  - `com.devhub.batch.api.GO.A4.GOA4_0200.DemoDocReminderJob`
  - `com.devhub.batch.api.ZZ.A0.ZZA0_1302.DemoSyncOrdersJob`
  - `com.devhub.batch.api.ZZ.A0.ZZA0_1401.DemoInsuranceJob`
  (kế thừa class demo cũ, không viết lại logic; function = segment 3 → board demo render đúng cây `GO → A4`, `ZZ → A0` như trước nhưng **nguồn là package**).
- `DemoSeeder` trỏ `beanClass` sang các class mới; 4 class demo cũ giữ nguyên (test + backward-compat với DB cũ).

---

## 4. Phân giai triển khai

| Giai đoạn | Nội dung | File chính | Ước lượng |
| --- | --- | --- | --- |
| **G1 — Nền tảng phân nhánh** | `JobTaxonomy` + unit test (đủ 2 ví dụ của anh); TaskDto/RowMapper thêm 3 field; board-tree + job-board dùng field mới; demo subclasses + seeder | `JobTaxonomy.java`, `JobTaxonomyTest.java`, `TaskDtos.java`, `TaskRowMapper.java`, `board-tree.ts`, `job-board.tsx`, `DemoSeeder.java` + class mới | ~0.5 ngày |
| **G2 — Catalog backend** | `@BatchJob`/`@BatchParam` (core); `JobCatalogService` (scan + cache + orphan + usage); `GET /api/jobs/catalog`, `POST /api/jobs/catalog/refresh`; `ApiProperties` thêm base-packages; test tích hợp H2 | `BatchJob.java`, `BatchParam.java`, `JobCatalogService.java`, `JobCatalogController.java`, `ApiProperties.java`, test | ~1 ngày |
| **G3 — Web** | Route `/jobs` + `job-catalog.tsx`; `ConsoleChrome` tách dùng chung; nav 2 tab; link `/?job=` prefill; form chọn BEAN_CLASS từ catalog | `app/jobs/page.tsx`, `console-chrome.tsx`, `job-catalog.tsx`, `ops-console.tsx`, `task-form-dialog.tsx`, `batch-types.ts`, `batch-api.ts` | ~1 ngày |
| **G4 — Hoàn thiện** | README cập nhật (kiến trúc phân nhánh + endpoint mới); chạy demo end-to-end; `mvn test`, `eslint`, `tsc --noEmit`, `next build` xanh | `README.md`, scripts CI | ~0.5 ngày |

Không cần Flyway migration, không đổi `devhub-batch-core` engine, không đổi API hiện có (chỉ thêm field + endpoint mới) → rủi ro hồi quy thấp.

---

## 5. Kiểm thử & tiêu chí nghiệm thu

**Test tự động:**
- `JobTaxonomyTest`: 2 ví dụ anh đưa + biến thể class-in-package + sâu hơn 3 mức + ngoài prefix + beanClass rỗng.
- `JobCatalogServiceTest` (H2): quét đúng các Runner class trong demo package; đọc annotation `@BatchParam`; usage/orphan mapping đúng; cache + refresh.
- Web: `eslint .`, `tsc --noEmit`, `next build` xanh (đúng CI hiện hành).

**Nghiệm thu theo yêu cầu của anh:**
1. Job Board hiển thị nhánh site/hệ thống/chức năng **load từ package** `BEAN_CLASS` — không còn regex taskName. `DemoHelloJob` → nhánh DEMO.
2. Job dạng `com.devhub.batch.api.AA.A0.AAA0_0100` → nhánh AA → A0 → AAA0_0100.
3. Trang Danh mục Job quét được mọi batch java đã đăng ký (kể cả chưa có schedule), hiện rõ **tham số** của từng job.
4. Từ Danh mục Job link về console được, mở sẵn form lên lịch với đúng job + tham số mặc định.
5. Task lệch chuẩn vẫn hiển thị (nhóm OTHER); task trỏ class không tồn tại bị cảnh báo trên trang catalog.
6. Việc lên lịch mới không đổi hành vi scheduler (pause/edit gate, one-shot run…) — chỉ thêm lớp phân loại + tra cứu.

---

## 6. Rủi ro & biện pháp

| Rủi ro | Biện pháp |
| --- | --- |
| Task cũ trỏ package demo → cây demo thay đổi | Seeder trỏ sang subclass đặt đúng package chuẩn (mục 3.7); task Production không đổi DB nên không ảnh hưởng |
| Quy tắc Java/TS lệch nhau | Parser chỉ nằm ở backend; frontend chỉ render field nhận được |
| Classpath scan chậm/nhiều package lạ | Giới hạn `base-packages` cấu hình; cache kết quả; refresh thủ công ADMIN |
| Job chưa khai báo tham số | Hiển thị "JSON tự do" + contract `TaskParams`; không chặn việc lên lịch |

---

## 7. Các điểm cần anh duyệt trước khi làm

1. **Quy tắc 3 nhánh** tại mục 3.1 (site = segment 1, hệ thống = segment 2, chức năng = segment 3 hoặc tên class) — đúng ý anh chưa?
2. Package **sâu hơn 3 mức** gộp vào nhánh chức năng dạng đường dẫn (`A1/A2`) — chấp nhận, hay cần nhánh module con riêng mức 4?
3. **Demo**: thêm subclass đặt đúng package chuẩn để giữ cây GO/ZZ giàu nhánh (khuyến nghị) — hay để toàn bộ demo rơi về nhánh DEMO cho đơn giản?
4. **Metadata tham số**: thêm annotation `@BatchJob`/`@BatchParam` trong core (khuyến nghị) — hay giai đoạn đầu chỉ hiển thị "tham số JSON tự do", annotation để sau?
5. **Phân quyền**: trang Danh mục Job cho VIEWER xem được (khuyến nghị), nút "Lên lịch" + refresh catalog chỉ ADMIN — đúng không?
6. **Route/menu**: `/jobs` với tên menu "Danh mục Job" — anh muốn tên khác (vd "Registry Batch", "Kho job") không?
7. **Form tạo task**: BEAN_CLASS chọn từ catalog (khuyến nghị) nhưng vẫn cho nhập tay — giữ hay chặn nhập tay?
