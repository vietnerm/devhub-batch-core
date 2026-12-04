# Provisioning user MySQL cho batch-api (`batch_app`)

## Vì sao `batch_app` có quyền DDL?

Core `DatabaseMigrator` chạy migration (Flyway-style, `db/migration/*.sql`) ngay
trong tiến trình API khi `BATCH_MIGRATE_ON_STARTUP=true` (mặc định của compose).
Do đó `batch_app` cần DML **+ DDL giới hạn trong schema `devhub_rbac`**:
`SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES`.

Giới hạn an toàn vẫn giữ nguyên: không root, không quyền server-level, không
đụng schema khác. Nếu chính sách vận hành yêu cầu user runtime DML-only thuần:
đặt `BATCH_MIGRATE_ON_STARTUP=false` trong `.env` rồi chạy migration out-of-band
bằng một user DDL riêng (ví dụ `batch_migrate`).

## Volume MỚI (khởi tạo lần đầu)

Không cần làm gì: compose mount
`./scripts/mysql/init-app-user.sh:/docker-entrypoint-initdb.d/10-init-app-user.sh`
và entrypoint của MySQL sẽ thực thi nó khi tạo datadir trống.

## Volume CŨ (datadir đã có dữ liệu — init scripts bị bỏ qua)

Chạy lại script thủ công với đúng biến môi trường (file vẫn được mount vào
container `mysql`, chỉ là không được tự chạy):

```bash
docker compose exec \
  -e MYSQL_ROOT_PASSWORD="$MYSQL_ROOT_PASSWORD" \
  -e BATCH_DB_PASSWORD="$BATCH_DB_PASSWORD" \
  mysql bash /docker-entrypoint-initdb.d/10-init-app-user.sh
```

Script idempotent (`CREATE USER IF NOT EXISTS` + `GRANT`) — chạy lại an toàn,
và sẽ nâng quyền user cũ lên đủ bộ DDL nếu user đã tồn tại từ phiên bản trước.

## Ràng buộc mật khẩu (PR #12 review fix 3)

`BATCH_DB_PASSWORD`:
- 1..128 ký tự, không chứa xuống dòng/tab (script từ chối và thoát != 0);
- mọi ký tự khác đều được chấp nhận — script escape backslash (`\` → `\\`)
  trước rồi nhân đôi single-quote (`'` → `''`), an toàn ở cả hai chế độ
  `NO_BACKSLASH_ESCAPES`. Test: `bash scripts/mysql/test-init-app-user.sh`.

## Kiểm chứng sau khi up

```bash
docker compose exec mysql mysql -ubatch_app -p"$BATCH_DB_PASSWORD" devhub_rbac \
  -e "SELECT 1; CREATE TABLE _probe(x INT); DROP TABLE _probe;"
# SELECT 1 phải chạy được; CREATE/DROP chứng tỏ DDL scope hoạt động.
docker compose logs api | grep "migration.applied"
```
