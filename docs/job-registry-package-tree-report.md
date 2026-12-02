# REPORT — Job Registry & phân nhánh theo package

> Đọc kèm: `docs/plan-job-registry-va-phan-nhanh-package.md` (kế hoạch gốc).
> Trạng thái: **HOÀN THÀNH 4/4 giai đoạn (G1–G4), đã verify end-to-end, PR đã merge.**
> Báo cáo này ghi lại những gì đã làm, quyết định đã áp dụng, kết quả verify và
> hướng làm tiếp — đọc plan + report này là đủ ngữ cảnh để tiếp tục.

---

## 1. Kết quả so với kế hoạch

| Giai đoạn | Nội dung | Trạng thái |
| --- | --- | --- |
| G1 | `JobTaxonomy` + TaskDto thêm `jobSite/jobSystem/jobFunction`; board-tree dựng cây 3 nhánh từ package; demo subclasses + seeder | ✅ xong |
| G2 | `@BatchJob`/`@BatchParam` (core); `JobClassScanner` + `JobCatalogService`; `GET /api/jobs/catalog`, `POST /api/jobs/catalog/refresh`; `ApiProperties.jobScanBasePackages`; `TaskQueryDao.allWithBeanClass` | ✅ xong |
| G3 | Trang `/jobs` "Danh mục Job"; `ConsoleChrome` tách dùng chung (auth + WS + nav 2 tab); link `/?job=<FQN>` prefill; form tạo task chọn BEAN_CLASS từ catalog | ✅ xong |
| G4 | README cập nhật; docs plan+report; gates xanh (mvn test / eslint / tsc / next build / no-base64) | ✅ xong |

## 2. Quyết định đã áp dụng (7 điểm mở trong plan → phương án khuyến nghị)

1. **Quy tắc 3 nhánh**: site = segment 1 sau `com.devhub.batch.api`, hệ thống = segment 2
   (thiếu → `GEN`), chức năng = segment 3 hoặc tên class; class ngoài prefix → `OTHER`.
2. **Package sâu hơn 3 mức** → gộp vào nhánh chức năng dạng đường dẫn (`A1/AAA0_0100`).
3. **Demo**: thêm 14 subclass đặt đúng package chuẩn (`GO.A4.GOA4_0200.*`, `ZZ.A0.ZZA0_13xx/1401.*`),
   logic kế thừa class demo gốc; thêm task thứ 15 `DEMO_Welcome_Hello` dùng
   `com.devhub.batch.api.demo.DemoHelloJob` nguyên bản để board có đúng nhánh DEMO (ví dụ chuẩn của anh).
4. **Metadata tham số**: thêm `@BatchJob`/`@BatchParam` (repeatable) trong module core; scanner
   đọc qua reflection, đi lên hierarchy nên **subclass kế thừa metadata của class gốc**.
   Job chưa khai báo → hiển thị "tham số JSON tự do theo contract TaskParams".
5. **Phân quyền**: `GET /api/jobs/catalog` mọi role (VIEWER xem được); `POST /api/jobs/catalog/refresh` chỉ ADMIN (`@PreAuthorize`).
6. **Route/menu**: `/jobs` + "Danh mục Job".
7. **Form tạo task**: BEAN_CLASS chọn từ catalog (kèm gợi ý code/tham số) **và vẫn nhập tay được**.

## 3. File đã thêm / sửa

**Thêm (core):** `devhub-batch-core/src/main/java/com/devhub/batch/core/BatchJob.java`,
`BatchParam.java`, `BatchParams.java`.

**Thêm (api):** `service/JobTaxonomy.java`, `service/JobClassScanner.java`,
`service/JobCatalogService.java`, `controller/JobsCatalogController.java`,
`dto/JobCatalogDtos.java`; test: `JobTaxonomyTest.java` (11 test),
`JobClassScannerTest.java` (4 test).

**Thêm (api, demo theo package chuẩn):** 14 subclass 1 dòng —
`GO/A4/GOA4_0200/DemoDocReminderJob`, `ZZ/A0/ZZA0_130{1..9}/*` (9 class),
`ZZ/A0/ZZA0_1401/*` (4 class) — script tạo: `/home/z/my-project/scripts/create-demo-subclasses.sh`.

**Thêm (web):** `app/jobs/page.tsx`, `components/batch/job-catalog.tsx`,
`components/batch/console-chrome.tsx`, `lib/job-catalog-utils.ts`.

**Sửa:** `dto/TaskDtos.java` (+3 field nhánh), `dao/map/TaskRowMapper.java`,
`dao/TaskQueryDao.java`, `config/ApiProperties.java`, `demo/DemoSeeder.java`
(15 task, beanClass theo package), `demo/DemoHelloJob|DemoSyncOrdersJob|DemoFlakeJob|DemoHealthCheckJob.java`
(gắn @BatchJob/@BatchParam), `web: lib/batch-types.ts`, `lib/board-tree.ts` (viết lại — bỏ regex taskName),
`components/batch/job-board.tsx` (KIND_LABEL 3 nhánh), `components/batch/app-shell.tsx` (thin wrapper),
`components/batch/ops-console.tsx` (prefill `?job=`), `components/batch/task-form-dialog.tsx`
(prefill + catalog picker, bỏ DEMO_BEANS hardcode), `README.md`, `docs/*`.

**Không đổi:** core engine (Scheduler/TaskJob/Repository), DB schema (không cần migration),
các endpoint hiện có (chỉ thêm field + endpoint mới).

## 4. Kết quả verify (đã chạy thật)

- `mvn test`: **112 test xanh** (core 82 + api 30, gồm 15 test mới). Không fail.
- `npx eslint .`: 0 lỗi. `npx tsc --noEmit`: 0 lỗi. `npm run build` (Next.js): xanh, route `/` + `/jobs`.
- `scripts/check-no-base64.sh`: pass (hex policy giữ nguyên).
- **E2E demo profile (H2, port 18080)**:
  - `GET /api/tasks` → 15 task, nhánh đúng chuẩn: `DEMO_Welcome_Hello → DEMO/GEN/DemoHelloJob`;
    `GOA4_0200_* → GO/A4/GOA4_0200`; `ZZA0_13xx → ZZ/A0/ZZA0_13xx` (đúng 2 ví dụ trong plan).
  - `GET /api/jobs/catalog` → `jobCount=18, orphanCount=0`; nhánh + tham số kế thừa đúng
    (VD `DemoOrderSyncJob` ở `ZZ/A0/ZZA0_1302` mang 4 tham số của `DemoSyncOrdersJob`).
  - Phân quyền: VIEWER GET catalog `200`, POST refresh `403`; ADMIN refresh `200`.
- Lệnh dựng môi trường verify (sandbox không có Maven/JDK sẵn):
  JDK21 + Maven tarball tại `/home/z/my-project/tools/`; chạy
  `JAVA_HOME=/home/z/my-project/tools/jdk21 /home/z/my-project/tools/maven/bin/mvn -B -ntp test`.

## 5. Cách hoạt động (tóm tắt kiến trúc)

1. `JobTaxonomy.parse(beanClass)` — parser duy nhất trong hệ thống. `TaskDto.fromModel`
   và `TaskRowMapper.fromRow` gọi nó → mọi TaskDto trả về web đều có `jobSite/jobSystem/jobFunction`.
2. `board-tree.ts` chỉ dựng cây từ 3 field đó (fallback OTHER/GEN cho dữ liệu thiếu) — 3 mức
   site → hệ thống → module/chức năng, đếm trạng thái giữ nguyên logic cũ.
3. `JobClassScanner.scan(basePackages)` dùng `ClassPathScanningCandidateComponentProvider`
   + `AssignableTypeFilter(Runner.class)` (spring-context có sẵn, không thêm dependency);
   kết quả **cache**, orphan + usage tính fresh mỗi request từ 1 query read-only
   (`TaskQueryDao.allWithBeanClass`).
4. `ConsoleChrome` (client component, render-prop) giữ auth gate + WebSocket bridge + nav —
   dùng chung cho `/` và `/jobs`; render prop chỉ hợp lệ vì cả hai trang đều client component.
5. Prefill: Danh mục Job → `/?job=<FQN>` → OpsConsole đọc query trong useState initializer
   (không vi phạm React-19 no-setState-in-effect), resolve metadata từ catalog (async callback),
   dọn query bằng `history.replaceState`, mở TaskFormDialog prefill.

## 6. Việc có thể làm tiếp (không bắt buộc, chưa hứa)

- WebSocket đẩy sự kiện `catalog` khi deploy mới (hiện có nút quét lại ADMIN + polling 15s).
- Level test cao hơn: MockMvc/controller test cho `/api/jobs/*` (hiện có unit test scanner + taxonomy).
- Trang catalog: nhóm collapse theo site, export CSV, link "Xem trong board" với bộ lọc nhánh.
- Nếu production dùng nhiều module jar: cấu hình thêm base package qua
  `batch.api.job-scan-base-packages` (đã hỗ trợ list).
- Backlog cũ đã xong hết (PR #5): requestManualRun diagnostics, one-shot run, filter-leave explanation.

## 7. Điểm cần nhớ khi làm tiếp

- Quy tắc phân nhánh **chỉ nằm trong `JobTaxonomy`** — KHÔNG viết lại rule phía TS;
  `job-catalog-utils.ts` chỉ sinh gợi ý (suggestion) cho form prefill.
- Job KHÔNG phải Spring bean — không dùng `getBeansOfType`; scanner quét classpath theo
  `ApiProperties.jobScanBasePackages`.
- Demo seeder phải trỏ `beanClass` vào class đặt đúng package chuẩn, nếu không board demo
  sẽ sập hết về nhánh DEMO.
- React 19 lint: cấm setState đồng bộ trong effect body — setState chỉ trong async callback
  (pattern `useBatchPolling`) hoặc useState initializer.
- Next.js 16 (AGENTS.md cảnh báo API khác tài liệu cũ) — đọc `node_modules/next/dist/docs/`
  trước khi dùng API router mới.
- CI GitHub Actions dùng Temurin 25 + Testcontainers MySQL (`mvn verify`) — sandbox không có
  Docker nên verify full IT sẽ chạy ở CI, không chạy local.
