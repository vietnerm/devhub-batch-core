#!/bin/bash
# F-11/G7 (PR #12 review fix 2+3): cấp user ứng dụng cho API.
#  - batch_app: DML + DDL GIỚI HẠN TRONG SCHEMA devhub_rbac — đủ để core
#    DatabaseMigrator tự chạy migration khi BATCH_MIGRATE_ON_STARTUP=true
#    (CREATE/ALTER/INDEX/DROP/REFERENCES scope 1 schema; không root, không
#    cross-db, không quyền ở cấp server). Muốn DML-only thuần: đặt
#    BATCH_MIGRATE_ON_STARTUP=false và chạy migration bằng user DDL riêng.
#  - Chạy bởi docker-entrypoint-initdb.d trong lần khởi tạo datadir ĐẦU TIÊN;
#    datadir cũ (volume đã có dữ liệu) bỏ qua init scripts — cách cấp quyền
#    thủ công xem scripts/mysql/README.md.
set -euo pipefail
: "${MYSQL_ROOT_PASSWORD:?MYSQL_ROOT_PASSWORD must be set}"
: "${BATCH_DB_PASSWORD:?BATCH_DB_PASSWORD must be set}"

# Review fix 3: chặn password rỗng/quá dài/chứa ký tự điều khiển; phần còn lại
# được escape an toàn thành SQL literal (không phụ thuộc bảng alphabet).
if [ -z "$BATCH_DB_PASSWORD" ] || [ "${#BATCH_DB_PASSWORD}" -gt 128 ]; then
  echo "BATCH_DB_PASSWORD phải từ 1..128 ký tự (đang: ${#BATCH_DB_PASSWORD})" >&2
  exit 1
fi
case "$BATCH_DB_PASSWORD" in
  *$'\n'*|*$'\r'*|*$'\t'*)
    echo "BATCH_DB_PASSWORD không được chứa ký tự xuống dòng/tab" >&2
    exit 1 ;;
esac

# Escape thành SQL string literal an toàn trong cả hai chế độ
# NO_BACKSLASH_ESCAPES: escape backslash TRƯỚC, nhân đôi single-quote SAU.
sql_literal() {
  local s="$1"
  s="${s//\\/\\\\}"   # \  -> \\
  s="${s//\'/\'\'}"   # '  -> ''
  printf "'%s'" "$s"
}

# Lib mode cho test: INIT_APP_USER_LIB=1 source init-app-user.sh -> chỉ lấy hàm.
if [ "${INIT_APP_USER_LIB:-}" = "1" ]; then return 0 2>/dev/null || exit 0; fi

APP_PASS_SQL="$(sql_literal "$BATCH_DB_PASSWORD")"
mysql -uroot -p"$MYSQL_ROOT_PASSWORD" <<SQL
CREATE USER IF NOT EXISTS 'batch_app'@'%' IDENTIFIED BY ${APP_PASS_SQL};
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON devhub_rbac.* TO 'batch_app'@'%';
FLUSH PRIVILEGES;
SQL
