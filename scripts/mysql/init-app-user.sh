#!/bin/bash
# F-11/G7: tạo user ứng dụng least privilege cho API (không root, không DDL).
# Chạy bởi docker-entrypoint-initdb.d trong lần khởi tạo datadir đầu tiên —
# file .sh được entrypoint thực thi với đầy đủ biến môi trường (file .sql thì không).
set -euo pipefail
: "${MYSQL_ROOT_PASSWORD:?MYSQL_ROOT_PASSWORD must be set}"
: "${BATCH_DB_PASSWORD:?BATCH_DB_PASSWORD must be set}"

mysql -uroot -p"$MYSQL_ROOT_PASSWORD" <<SQL
CREATE USER IF NOT EXISTS 'batch_app'@'%' IDENTIFIED BY '$BATCH_DB_PASSWORD';
GRANT SELECT, INSERT, UPDATE, DELETE ON devhub_rbac.* TO 'batch_app'@'%';
FLUSH PRIVILEGES;
SQL
