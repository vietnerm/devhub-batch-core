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

# Escape thành SQL string literal. Nhân đôi single-quote an toàn trong CẢ HAI
# sql_mode; escape backslash CHỈ đúng ở mode mặc định — dưới NO_BACKSLASH_ESCAPES
# backslash là ký tự literal, escape nó sẽ sinh password KHÁC cấu hình
# (manus review round 2). Mode được dò từ server trước khi CREATE USER; lib-mode
# test preset sẵn BACKSLASH_ESCAPES để không cần server.
if [ -z "${BACKSLASH_ESCAPES:-}" ]; then
  SQL_MODE_NOW="$(mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -N -B \
      -e "SELECT @@sql_mode" 2>/dev/null || true)"
  case ",${SQL_MODE_NOW:-}," in
    *",NO_BACKSLASH_ESCAPES,"*) BACKSLASH_ESCAPES=0 ;;
    *) BACKSLASH_ESCAPES=1 ;;
  esac
fi
sql_literal() {
  local s="$1"
  if [ "${BACKSLASH_ESCAPES:-1}" = "1" ]; then
    s="${s//\\/\\\\}"   # \  -> \\  (chỉ mode mặc định)
  fi
  s="${s//\'/\'\'}"     # '  -> ''  (cả hai mode)
  printf "'%s'" "$s"
}

# Lib mode cho test: INIT_APP_USER_LIB=1 source init-app-user.sh -> chỉ lấy hàm.
if [ "${INIT_APP_USER_LIB:-}" = "1" ]; then return 0 2>/dev/null || exit 0; fi

APP_PASS_SQL="$(sql_literal "$BATCH_DB_PASSWORD")"
# Review round 3 (PR #12): CREATE USER IF NOT EXISTS KHÔNG cập nhật credential
# user hiện hữu — trên volume tái sử dụng, script chạy xong nhưng API vẫn không
# đăng nhập được bằng BATCH_DB_PASSWORD mới. CREATE chỉ bảo đảm user tồn tại
# (không nhúng mật khẩu); ALTER USER luôn set mật khẩu cho cả user mới lẫn cũ
# → chạy lại script = xoay mật khẩu an toàn.
mysql -uroot -p"$MYSQL_ROOT_PASSWORD" <<SQL
CREATE USER IF NOT EXISTS 'batch_app'@'%';
ALTER USER 'batch_app'@'%' IDENTIFIED BY ${APP_PASS_SQL};
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON devhub_rbac.* TO 'batch_app'@'%';
FLUSH PRIVILEGES;
SQL
