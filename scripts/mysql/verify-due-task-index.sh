#!/bin/bash
# Bằng chứng round 3 (PR #12): index IDX_TASKS_DUE (STATUS, NEXT_RUN_AT,
# PRIORITY DESC) giới hạn scan theo thời gian đến hạn với dữ liệu đại diện.
# Cách đo: Handler_read_next (số dòng index đọc lần lượt) trong CÙNG session
# quanh câu SQL findDueTasks thật — 10k task SCHEDULED chưa đến hạn + 100 due.
# Chạy: scripts/mysql/verify-due-task-index.sh [MYSQL_BIN_DIR] [PORT]
set -euo pipefail
BIN_DIR="${1:-/home/z/my-project/work/mysql-dist/mysql-8.0.28-linux-glibc2.17-x86_64-minimal/bin}"
PORT="${2:-13306}"
BASE=/tmp/verify-due-idx
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
MIG_DIR="$ROOT/devhub-batch-core/src/main/resources/db/migration"
# mysql 8.0.28 binary cần libssl/libcrypto 1.1 (bundle lib/private) + libaio.
export LD_LIBRARY_PATH="$(dirname "$BIN_DIR")/lib/private:/home/z/my-project/work/libaio/extracted/usr/lib/x86_64-linux-gnu:/home/z/my-project/work/libaio/extracted/lib/x86_64-linux-gnu${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"

rm -rf "$BASE"; mkdir -p "$BASE/data"
"$BIN_DIR/mysqld" --no-defaults --initialize-insecure --datadir="$BASE/data" \
  --basedir="$(dirname "$BIN_DIR")" >/dev/null 2>&1
"$BIN_DIR/mysqld" --no-defaults --datadir="$BASE/data" --port="$PORT" --socket="$BASE/mysql.sock" \
  --bind-address=127.0.0.1 --mysqlx=OFF >/dev/null 2>&1 &
MQPID=$!
trap 'kill $MQPID 2>/dev/null || true' EXIT
for i in $(seq 1 60); do
  "$BIN_DIR/mysql" --no-defaults -h127.0.0.1 -P"$PORT" -uroot -e "SELECT 1" >/dev/null 2>&1 && break
  sleep 0.5
done
MYSQL=("$BIN_DIR/mysql" --no-defaults -h127.0.0.1 -P"$PORT" -uroot)

echo "== 1) Áp dụng migrations (theo thứ tự tên file) =="
"${MYSQL[@]}" -e "CREATE DATABASE IF NOT EXISTS devhub_rbac CHARACTER SET utf8mb4"
for f in "$MIG_DIR"/V*.sql; do
  echo "  - $(basename "$f")"
  "${MYSQL[@]}" devhub_rbac < "$f"
done

echo "== 2) Dữ liệu đại diện: 10.000 SCHEDULED chưa đến hạn + 100 due =="
"${MYSQL[@]}" devhub_rbac <<'SQL'
SET SESSION cte_max_recursion_depth = 20000;
INSERT INTO SYS_SCHEDULED_TASKS (TASK_NAME, BEAN_CLASS, SCHEDULE_TYPE, CRON_EXPRESSION, STATUS, PRIORITY, NEXT_RUN_AT)
WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n < 10000)
SELECT CONCAT('bulk_future_', n), 'com.devhub.batch.core.support.NoopRunner', 'RECURRING', '0 0 0 1 1 *',
       'SCHEDULED', n % 10, DATE_ADD(NOW(), INTERVAL 120 + (n % 2000) MINUTE) FROM seq;
INSERT INTO SYS_SCHEDULED_TASKS (TASK_NAME, BEAN_CLASS, SCHEDULE_TYPE, CRON_EXPRESSION, STATUS, PRIORITY, NEXT_RUN_AT)
WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n < 100)
SELECT CONCAT('bulk_due_', n), 'com.devhub.batch.core.support.NoopRunner', 'RECURRING', '0 0 0 1 1 *',
       'SCHEDULED', n % 10, DATE_SUB(NOW(), INTERVAL 1 MINUTE) FROM seq;
SELECT CONCAT('  tong SCHEDULED = ', COUNT(*), ' | due = ', SUM(NEXT_RUN_AT <= NOW()))
FROM SYS_SCHEDULED_TASKS WHERE STATUS='SCHEDULED';
SQL

echo "== 3) Cột index IDX_TASKS_DUE thực tế =="
"${MYSQL[@]}" devhub_rbac -N -B -e "SHOW INDEX FROM SYS_SCHEDULED_TASKS WHERE Key_name='IDX_TASKS_DUE'" \
  | awk '{printf "  seq_in_index=%s col=%s\n", $4, $5}'

echo "== 4) Handler_read_next quanh câu SQL findDueTasks (cùng session) =="
"${MYSQL[@]}" devhub_rbac -N -B <<'SQL' > "$BASE/measure.txt"
SHOW SESSION STATUS LIKE 'Handler_read_next';
SELECT COUNT(*) FROM (SELECT * FROM SYS_SCHEDULED_TASKS WHERE STATUS = 'SCHEDULED'
  AND NEXT_RUN_AT IS NOT NULL AND NEXT_RUN_AT <= NOW()
  ORDER BY NEXT_RUN_AT ASC, PRIORITY DESC LIMIT 5) t;
SHOW SESSION STATUS LIKE 'Handler_read_next';
SQL
BEFORE=$(awk -F'\t' '$1=="Handler_read_next"{print $2; exit}' "$BASE/measure.txt")
AFTER=$(awk -F'\t' '$1=="Handler_read_next"{v=$2} END{print v}' "$BASE/measure.txt")
ROWS=$(sed -n '2p' "$BASE/measure.txt")
echo "  rows trả về (LIMIT 5)     : $ROWS"
echo "  Handler_read_next trước  : $BEFORE"
echo "  Handler_read_next sau    : $AFTER"
echo "  => dòng index thực tế đọc : $((AFTER - BEFORE))"

echo "== 5) Đối chứng: câu SQL CŨ (ORDER BY PRIORITY DESC trước) đọc bao nhiêu =="
"${MYSQL[@]}" devhub_rbac -N -B <<'SQL' > "$BASE/measure-old.txt"
SHOW SESSION STATUS LIKE 'Handler_read_next';
SELECT COUNT(*) FROM (SELECT * FROM SYS_SCHEDULED_TASKS WHERE STATUS = 'SCHEDULED'
  AND NEXT_RUN_AT IS NOT NULL AND NEXT_RUN_AT <= NOW()
  ORDER BY PRIORITY DESC, NEXT_RUN_AT ASC LIMIT 5) t;
SHOW SESSION STATUS LIKE 'Handler_read_next';
SQL
OLD_BEFORE=$(awk -F'\t' '$1=="Handler_read_next"{print $2; exit}' "$BASE/measure-old.txt")
OLD_AFTER=$(awk -F'\t' '$1=="Handler_read_next"{v=$2} END{print v}' "$BASE/measure-old.txt")
echo "  => câu CŨ đọc: $((OLD_AFTER - OLD_BEFORE)) dòng index (cùng dữ liệu)"

if [ "$((AFTER - BEFORE))" -le 305 ]; then
  echo "== PASS: range scan chỉ đọc cỡ đám due (~5..105), KHÔNG quét 10k task chưa đến hạn =="
else
  echo "== FAIL: scan đọc $((AFTER - BEFORE)) dòng — index không giới hạn theo due time =="
  exit 1
fi
