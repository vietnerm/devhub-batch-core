# Hướng dẫn triển khai Production — DevHub Batch Platform

Tài liệu này cho người triển khai: cấu hình môi trường thật, luồng **First-run
Setup** (cài đặt ban đầu), checklist an toàn trước khi đưa vào dùng thật và
phân biệt rõ **Demo** với **Production**.

---

## 1. Demo vs Production — phân biệt bắt buộc

| Tiêu chí | Profile `demo` (mặc định) | Profile `production` |
|---|---|---|
| Database | H2 file `./data/batch-demo` (MODE=MySQL) | **MySQL 8 bắt buộc** qua `DB_URL` |
| Tài khoản mặc định | `admin/admin123`, `viewer/viewer123` | **Không có** — admin tạo bằng env hoặc First-run Setup |
| JWT secret | Giá trị mặc định trong file cấu hình | **Bắt buộc** đặt `BATCH_API_JWT_SECRET_HEX` riêng |
| Dữ liệu mẫu | Seed 15 task + ~600 log khi DB trống | **Không bao giờ seed** |
| Thiếu cấu hình an toàn | Chạy bình thường (tiện demo) | **DỪNG KHỞI ĐỘNG**, báo đúng tên biến còn thiếu |
| Task demo bổ túc | `DemoTaskTopUp` thêm task mẫu PAUSED cho DB demo cũ | Không có |

> Profile `demo` chỉ dùng để chạy thử trên máy cá nhân / link demo công khai.
> **Không đưa dữ liệu hay thông tin DB thật vào instance demo.**
>
> Profile `mysql` (docker-compose) dùng cho stack local/staging — giữ được giá
 trị mặc định để dựng nhanh, nhưng `StartupSecurityAuditor` sẽ WARN trong log
> những cấu hình còn không an toàn. Môi trường thật dùng profile `production`.

## 2. Yêu cầu môi trường (profile `production`)

Bật bằng biến môi trường:

```bash
SPRING_PROFILES_ACTIVE=production
```

Biến bắt buộc — thiếu bất kỳ biến nào dưới đây, ứng dụng sẽ **không khởi động**
và in ra đúng danh sách biến còn thiếu (fail-fast, `ProductionStartupGuard`):

| Biến | Ý nghĩa | Cách sinh |
|---|---|---|
| `DB_URL` | JDBC URL MySQL, vd `jdbc:mysql://mysql-host:3306/devhub_rbac` | — |
| `DB_USERNAME` | User kết nối MySQL | — |
| `BATCH_DB_PASSWORD` | Mật khẩu user MySQL | — |
| `BATCH_API_JWT_SECRET_HEX` | Secret HMAC cho access token, hex ≥ 64 ký tự (32 bytes) | `openssl rand -hex 32` |
| `BATCH_API_ADMIN_PASSWORD` **hoặc** `BATCH_API_ADMIN_PASSWORD_HASH` **hoặc** `BATCH_SETUP_TOKEN` | Nguồn tài khoản admin đầu tiên | xem mục 3 |

Cấm ở production (guard sẽ chặn):

- `DB_URL` trỏ tới H2;
- `BATCH_API_JWT_SECRET_HEX` còn là giá trị mặc định trong file cấu hình;
- mật khẩu admin/viewer còn là `admin123` / `viewer123`;
- bật `production` cùng lúc với `demo`.

Biến khuyến nghị:

| Biến | Ý nghĩa |
|---|---|
| `BATCH_API_CORS_ORIGINS` | Giới hạn origin của web console (vd `https://batch.congty.vn`) — nếu không đặt sẽ WARN vì mặc định `*` |
| `BATCH_SETUP_STATE_DIR` | Thư mục lưu trạng thái setup (mặc định `./data`) — nên mount volume bền vững |
| `BATCH_API_ADMIN_PASSWORD_HASH` | BCrypt hash thay vì mật khẩu gốc (sinh bằng bước ở mục 3) |
| `BATCH_SCHEDULER_ENABLED=false` | Chạy node API thuần (nhiều node load-balance, scheduler bật 1 node) |

## 3. Luồng First-run Setup (cài đặt ban đầu)

Người dùng mới triển khai đi theo đúng thứ tự sau:

### Bước 0 — Chọn cách cấp tài khoản admin đầu tiên

Có **3 cách** (chọn một):

1. **Env trực tiếp:** `BATCH_API_ADMIN_PASSWORD=<mật khẩu>` — app tự nạp user
   `admin` với mật khẩu này (BCrypt ở bộ nhớ).
2. **Env dạng hash:** `BATCH_API_ADMIN_PASSWORD_HASH=<bcrypt hash>` — không đặt
   mật khẩu gốc vào biến môi trường. Sinh hash:

   ```bash
   # Dùng htpasswd (apache2-utils) hoặc bất kỳ công cụ BCrypt nào:
   htpasswd -bnBC 10 "" 'MẬT_KHẨU_CỦA_BẠN' | tr -d ':\n'
   # → $2y$10$... (chấp nhận $2a$/$2b$/$2y$)
   ```

3. **First-run Setup qua console (khuyến nghị cho cài mới):** đặt mã bootstrap
   một lần, mở web console, wizard sẽ dẫn từng bước:

   ```bash
   # Sinh mã một lần và đặt vào môi trường API trước khi khởi động:
   export BATCH_SETUP_TOKEN=$(openssl rand -hex 24)
   ```

### Bước 1 — Kiểm tra kết nối DB trước khi dùng thật

Vào web console: khi API báo `setupRequired=true` (chưa có admin dùng được),
màn hình **"Cài đặt ban đầu — First-run Setup"** tự mở, gồm:

- nhập **JDBC URL / DB user / DB password**, bấm **Kiểm tra kết nối** — endpoint
  `POST /api/setup/db-test` chỉ SELECT đếm bảng hệ thống (không ghi/xóa gì),
  trả về: kết nối OK/failed, tên + phiên bản database, schema đã có chưa
  (`SYS_SCHEDULED_TASKS`), số task hiện có, bảng migration đã có chưa;
- chưa có schema? App sẽ tự tạo khi khởi động (MySQL: `DatabaseMigrator` áp
  `db/migration/*.sql`; H2 demo: `sql/h2-schema.sql`).

Có thể gọi API trực tiếp:

```bash
curl -X POST http://api-host:8080/api/setup/db-test \
  -H 'Content-Type: application/json' \
  -H "X-Setup-Token: $BATCH_SETUP_TOKEN" \
  -d '{"jdbcUrl":"jdbc:mysql://mysql-host:3306/devhub_rbac","username":"batch_user","password":"..."}'
```

### Bước 2 — Tạo tài khoản quản trị đầu tiên

Trên cùng màn hình: nhập tên tài khoản (3–32 ký tự, chữ/số/`. _ -`), mật khẩu
mới (tối thiểu **10 ký tự**) rồi bấm **Hoàn tất setup & đăng nhập**.

Hệ thống thực hiện:

- BCrypt mật khẩu và lưu vào `data/setup-state.json` (atomic write, chmod 600,
  KHÔNG lưu mật khẩu gốc);
- nạp user vào bộ nhớ ngay lập tức và trả access token để vào console luôn;
- **KHÓA setup vĩnh viễn** (`bootstrapLocked: true`): mọi request sau đó tới
  `POST /api/setup/bootstrap` → `409 SETUP_LOCKED`. Muốn mở lại phải xóa file
  `setup-state.json` trực tiếp trên máy chủ.

Gọi API trực tiếp:

```bash
curl -X POST http://api-host:8080/api/setup/bootstrap \
  -H 'Content-Type: application/json' \
  -H "X-Setup-Token: $BATCH_SETUP_TOKEN" \
  -d '{"username":"nguyenvan-a","password":"MẬT_KHẨU_MỚI","confirm":"MẬT_KHẨU_MỚI"}'
```

Sau khi setup xong **hãy gỡ `BATCH_SETUP_TOKEN` khỏi môi trường**.

### Bước 3 — Đổi mật khẩu / quản lý tài khoản

- **Đổi mật khẩu cho chính mình:** nút **Đổi mật khẩu** trên top bar console
  (hoặc `POST /api/auth/change-password` với `{currentPassword, newPassword}`).
  Mật khẩu mới được persist vào `setup-state.json` nên sống qua restart.
  Token cũ vẫn hợp tới hạn (stateless HMAC) — đăng nhập lại nếu muốn.
- **Danh sách user / vai trò:** hiện tại user đến từ cấu hình + override file
  (`admin` = ADMIN, `viewer` = VIEWER). Muốn thêm user khác, khai báo thêm
  entry trong `batch.api.users` (yml/env). Trang quản lý user/role đầy đủ là
  hạng mục kế tiếp.

## 4. Docker compose cho production

```yaml
services:
  api:
    environment:
      SPRING_PROFILES_ACTIVE: production
      DB_URL: jdbc:mysql://mysql:3306/devhub_rbac
      DB_USERNAME: batch_user
      BATCH_DB_PASSWORD: ${MYSQL_PASSWORD}          # bắt buộc, không mặc định
      BATCH_API_JWT_SECRET_HEX: ${JWT_SECRET_HEX}   # openssl rand -hex 32
      BATCH_SETUP_TOKEN: ${SETUP_TOKEN}             # chỉ trong lần cài đầu
      BATCH_SETUP_STATE_DIR: /data/setup            # volume bền vững
      BATCH_API_CORS_ORIGINS: https://batch.congty.vn
    volumes:
      - api-setup-state:/data/setup
```

Lưu ý volume: `setup-state.json` chứa BCrypt hash của admin tạo qua setup —
phải nằm trên volume bền vững, nếu không container dựng lại sẽ mất tài khoản
(đúng như mất file H2 `./data` hiện nay).

## 5. Checklist trước khi quảng bá / giao cho người dùng khác cài

- [ ] `SPRING_PROFILES_ACTIVE=production` (không dùng `demo`/`mysql` cho thật).
- [ ] MySQL thật + `DB_URL/DB_USERNAME/BATCH_DB_PASSWORD` riêng, user DB có
      quyền đủ tạo bảng (`CREATE TABLE`) trong schema được cấp.
- [ ] `BATCH_API_JWT_SECRET_HEX` riêng, ≥ 64 hex, không trùng file cấu hình.
- [ ] Không còn `admin123`/`viewer123` ở bất kỳ biến nào.
- [ ] Admin đầu tiên đã tạo (env hoặc First-run Setup), mật khẩu ≥ 10 ký tự.
- [ ] `BATCH_SETUP_TOKEN` đã gỡ khỏi môi trường sau khi setup.
- [ ] `BATCH_API_CORS_ORIGINS` giới hạn đúng origin console.
- [ ] `setup-state.json` nằm trên volume bền vững, chmod 600.
- [ ] Đã chạy `GET /api/diagnostics/schema` (ADMIN) để đối chiếu cột DB.
- [ ] Instance demo công khai **không** chứa dữ liệu thật.

## 6. Hành vi khởi động theo profile (tóm tắt)

| Tình huống | Kết quả |
|---|---|
| `demo`, DB H2 trống | Seed 15 task + log + worker mẫu; demo users admin/viewer |
| `demo`, DB H2 còn task cũ | `demo.seed_skipped` + `DemoTaskTopUp` thêm task thiếu (PAUSED) |
| `production`, thiếu biến bắt buộc | **Không khởi động**, log in đúng tên biến còn thiếu |
| `production`, đủ biến | Khởi động, migrate MySQL, không seed gì |
| `mysql` (compose) với giá trị mặc định | Chạy được (local), log WARN các cấu hình không an toàn |
| Không có admin dùng được | Console mở màn hình First-run Setup thay cho màn đăng nhập |
