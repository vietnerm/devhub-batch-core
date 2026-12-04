#!/bin/bash
# Test cho sql_literal + validation trong init-app-user.sh (PR #12 review fix 3).
set -uo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
FAIL=0

assert_eq() {
  if [ "$1" = "$2" ]; then echo "PASS: $3"
  else echo "FAIL: $3 — expected [$1] got [$2]"; FAIL=1; fi
}
assert_reject() {
  if MYSQL_ROOT_PASSWORD=dummy BATCH_DB_PASSWORD="$1" bash "$DIR/init-app-user.sh" >/dev/null 2>&1; then
    echo "FAIL: phải bị từ chối — $2"; FAIL=1
  else echo "PASS: từ chối đúng — $2"; fi
}

# Lib mode: chỉ lấy hàm sql_literal, không gọi mysql.
MYSQL_ROOT_PASSWORD=dummy BATCH_DB_PASSWORD=dummy INIT_APP_USER_LIB=1 \
  source "$DIR/init-app-user.sh"

assert_eq "'abc''123'"  "$(sql_literal "abc'123")"   "single-quote được nhân đôi"
assert_eq "'a\\\\b'"    "$(sql_literal 'a\b')"       "backslash được escape"
assert_eq "'p''@ss\\\\!#'" "$(sql_literal "p'@ss\!#")" "kết hợp quote + backslash + ký tự đặc biệt"
assert_eq "''"          "$(sql_literal '')"          "chuỗi rỗng -> literal rỗng an toàn"
assert_eq "'ph%p@ss w0rd'" "$(sql_literal "ph%p@ss w0rd")" "password không có ký tự nguy hiểm giữ nguyên"

# NO_BACKSLASH_ESCAPES (manus round 2): backslash là ký tự literal — escape nó
# sẽ sinh password khác cấu hình. Mode được preset qua biến BACKSLASH_ESCAPES.
assert_eq "'a\\b'"      "$(BACKSLASH_ESCAPES=0 sql_literal 'a\b')"    "NO_BACKSLASH_ESCAPES: backslash giữ nguyên"
assert_eq "'a\\\\b'"    "$(BACKSLASH_ESCAPES=1 sql_literal 'a\b')"    "mode mặc định: backslash được escape"
assert_eq "'p''@ss\\!#'" "$(BACKSLASH_ESCAPES=0 sql_literal "p'@ss\!#")" "NO_BACKSLASH_ESCAPES: quote nhân đôi, backslash giữ nguyên"

# Validation: newline/tab phải bị từ chối, password rỗng/quá dài bị từ chối.
assert_reject $'ab\ncd'   "password chứa newline"
assert_reject $'ab\tcd'   "password chứa tab"
assert_reject ""          "password rỗng"
LONGPASS=$(printf 'x%.0s' $(seq 1 129))
assert_reject "$LONGPASS" "password > 128 ký tự"

# Happy path qua lib-mode (không đụng mysql): script đi tới được điểm lib-exit.
MYSQL_ROOT_PASSWORD=dummy BATCH_DB_PASSWORD="ok-pass'with\\quote" \
  INIT_APP_USER_LIB=1 bash "$DIR/init-app-user.sh" >/dev/null 2>&1 \
  && echo "PASS: password phức tạp đi qua validation" \
  || { echo "FAIL: password phức tạp bị chặn oan"; FAIL=1; }

# Round 3 (manus): user ĐÃ tồn tại cũng phải được đổi mật khẩu —
# CREATE USER IF NOT EXISTS giữ nguyên credential cũ. SQL phát ra phải là
# CREATE (không nhúng mật khẩu) + ALTER USER ... IDENTIFIED BY.
CAPTURE_DIR="$(mktemp -d)"
trap 'rm -rf "$CAPTURE_DIR"' EXIT
printf '#!/bin/bash\ncat > "%s/sql.txt"\n' "$CAPTURE_DIR" > "$CAPTURE_DIR/mysql"
chmod +x "$CAPTURE_DIR/mysql"
BACKSLASH_ESCAPES=1 PATH="$CAPTURE_DIR:$PATH" \
  MYSQL_ROOT_PASSWORD=dummy BATCH_DB_PASSWORD="rot-pass" \
  bash "$DIR/init-app-user.sh" >/dev/null 2>&1
SQL_EMITTED="$(cat "$CAPTURE_DIR/sql.txt" 2>/dev/null || echo "")"
if echo "$SQL_EMITTED" | grep -q "CREATE USER IF NOT EXISTS 'batch_app'@'%';"; then
  echo "PASS: CREATE USER không nhúng mật khẩu"
else
  echo "FAIL: CREATE USER phải không nhúng password (đổi mật khẩu là việc của ALTER USER)"; FAIL=1
fi
if echo "$SQL_EMITTED" | grep -q "ALTER USER 'batch_app'@'%' IDENTIFIED BY 'rot-pass';"; then
  echo "PASS: ALTER USER set mật khẩu cho cả user hiện hữu (rerun = rotation)"
else
  echo "FAIL: thiếu ALTER USER ... IDENTIFIED BY — user cũ không được đổi mật khẩu"; FAIL=1
fi
if echo "$SQL_EMITTED" | grep -q "GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON devhub_rbac"; then
  echo "PASS: GRANT scope devhub_rbac giữ nguyên"
else
  echo "FAIL: GRANT bị mất/sai"; FAIL=1
fi

if [ "$FAIL" -eq 0 ]; then echo "== TẤT CẢ PASS =="; else echo "== CÓ TEST FAIL =="; exit 1; fi
