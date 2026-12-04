#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
batch-doctor — Console health-check cho DevHub Batch Platform (MySQL 8).

Nhận biết sớm các vấn đề nêu trong báo cáo phân tích kiến trúc CSDL
(F-01..F-14 / G1..G5) trước khi chúng phát sinh thành sự cố:
  C01 hot-path index        -> F-01, F-02, F-03
  C02 EXPLAIN findDueTasks  -> F-01
  C03 dung lượng bảng log   -> F-04 (G3)
  C04 purge/retention       -> F-04
  C05 zombie RUNNING claim  -> F-07 (co --fix)
  C06 misfire backlog       -> định mức SLO schedule adherence
  C07 stale worker          -> registry worker
  C08 connection & lock     -> F-11 / pool budget
  C09 deadlock counter      -> lock health
  C10 replication (neu co)  -> G2
  C11 security & posture    -> F-11, F-10, F-13 (root, TLS, slow log, CLAIM_SEQ, TENANT_ID)

Ví dụ:
  python3 batch_doctor.py --host 10.0.0.5 --db devhub_rbac --user batch_app
  python3 batch_doctor.py ... --json
  python3 batch_doctor.py ... --ollama http://127.0.0.1:11434 --model llama3.1
  python3 batch_doctor.py ... --fix --yes
  python3 batch_doctor.py --selftest            # kho chay khong can DB
  python3 batch_doctor.py ... --watch 60

Exit code: 0 = OK/INFO, 1 = co WARN, 2 = co CRITICAL.
"""

import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.request
from dataclasses import dataclass, field, asdict
from datetime import datetime, timezone

try:
    import pymysql
except ImportError:  # chỉ bắt buộc khi chạy thật (không cần cho --selftest)
    pymysql = None

UTC = timezone.utc


# ---------------------------------------------------------------- helpers

def now_utc():
    return datetime.now(UTC).replace(tzinfo=None)


class Color:
    def __init__(self, enabled):
        self.e = enabled

    def c(self, code, s):
        return f"\033[{code}m{s}\033[0m" if self.e else str(s)

    def ok(self, s): return self.c("32", s)
    def info(self, s): return self.c("36", s)
    def warn(self, s): return self.c("33", s)
    def crit(self, s): return self.c("31;1", s)
    def dim(self, s): return self.c("90", s)
    def head(self, s): return self.c("1;34", s)


@dataclass
class Finding:
    cid: str            # C01..C11
    ref: str            # F-01, G2, SLO... truy van về báo cáo
    title: str
    severity: str       # OK | INFO | WARN | CRITICAL
    detail: str
    recommendation: str
    evidence: dict = field(default_factory=dict)

    @property
    def rank(self):
        return {"OK": 0, "INFO": 1, "WARN": 2, "CRITICAL": 3}[self.severity]


class SkipCheck(Exception):
    """Check không chạy được (thiếu quyền/bảng) — ghi nhận, không fail."""


class Db:
    """Wrapper pymysql: tra ve list[dict] voi key lowercase."""

    def __init__(self, args):
        self.conn = pymysql.connect(
            host=args.host, port=args.port, user=args.user, password=args.password,
            database=args.db, connect_timeout=10, charset="utf8mb4",
            read_timeout=60,
            cursorclass=pymysql.cursors.DictCursor,
            ssl={"ca": args.ssl_ca} if args.ssl_ca else None,
        )

    def rows(self, sql, params=None):
        with self.conn.cursor() as cur:
            cur.execute(sql, params or ())
            return [{k.lower(): v for k, v in r.items()} for r in cur.fetchall()]

    def row1(self, sql, params=None):
        rs = self.rows(sql, params)
        return rs[0] if rs else {}

    def scalar(self, sql, params=None):
        rs = self.rows(sql, params)
        return next(iter(rs[0].values()), None) if rs else None

    def show_value(self, sql, params=None):
        """Giá trị cột Value của SHOW GLOBAL STATUS / SHOW VARIABLES.
        scalar() KHÔNG dùng được cho SHOW: key Variable_name đứng trước Value
        trong hàng, next(iter(values)) trả về tên biến chứ không phải số
        (PR #12 review fix 4)."""
        rs = self.rows(sql, params)
        return rs[0].get("value") if rs else None

    def execute(self, sql, params=None):
        with self.conn.cursor() as cur:
            affected = cur.execute(sql, params or ())
            self.conn.commit()
            return affected

    def close(self):
        try:
            self.conn.close()
        except Exception:
            pass


# ---------------------------------------------------------------- checks

def check_c01_hotpath_indexes(db, cfg):
    """C01 — index hot-path của SYS_SCHEDULED_TASKS (F-01, F-02, F-03)."""
    rows = db.rows(
        "SELECT INDEX_NAME, GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX) AS COLS "
        "FROM information_schema.statistics "
        "WHERE table_schema = DATABASE() AND table_name = 'SYS_SCHEDULED_TASKS' "
        "GROUP BY INDEX_NAME")
    idx = {r["index_name"]: [c.strip() for c in (r["cols"] or "").split(",")] for r in rows}
    out = []
    has_due = any(v[:2] == ["STATUS", "NEXT_RUN_AT"] or v[:2] == ["STATUS", "PRIORITY"]
                  for k, v in idx.items() if k != "PRIMARY")
    if has_due:
        out.append(Finding("C01", "F-01/G1", "Index hot-path findDueTasks",
                           "OK", "Đã có index composite dẫn đầu bằng (STATUS, ...).",
                           "Giữ nguyên.", {"indexes": {k: v for k, v in idx.items()}}))
    else:
        out.append(Finding(
            "C01", "F-01/G1", "Thiếu index composite cho findDueTasks", "CRITICAL",
            "findDueTasks lọc STATUS + NEXT_RUN_AT nhưng chỉ có index đơn cột — MySQL sẽ "
            "index_merge hoặc filesort khi bảng lớn (mỗi worker quét mỗi giây).",
            "ALTER TABLE SYS_SCHEDULED_TASKS ADD INDEX IDX_TASKS_DUE (STATUS, NEXT_RUN_AT, "
            "PRIORITY DESC), ALGORITHM=INPLACE, LOCK=NONE; (round 3: NEXT_RUN_AT đứng trước "
            "PRIORITY để NEXT_RUN_AT <= ? là range scan thật, không quét task chưa đến hạn).",
            {"indexes": {k: v for k, v in idx.items()}}))
    has_manual = any(v[0] == "LAST_TRIGGER_TYPE" for v in idx.values() if v)
    if not has_manual:
        out.append(Finding(
            "C01", "F-02/G1", "Thiếu index cho findPendingManualRuns", "WARN",
            "Query chạy mỗi tick dispatch khi có run thủ công, lọc LAST_TRIGGER_TYPE/STATUS "
            "mà không có index phủ — full scan.",
            "ADD INDEX IDX_TASKS_MANUAL (LAST_TRIGGER_TYPE, STATUS, LAST_TRIGGER_AT) (B1).",
            {}))
    else:
        out.append(Finding("C01", "F-02/G1", "Index findPendingManualRuns", "OK",
                           "Đã có index dẫn đầu bằng LAST_TRIGGER_TYPE.", "Giữ nguyên.", {}))
    if "IDX_REQUEUE_STATUS" in idx:
        out.append(Finding(
            "C01", "F-03/G1", "Index chết IDX_REQUEUE_STATUS", "WARN",
            "Không query nào trong TaskRepository lọc REQUEUE_ON_FAILURE — index chỉ thêm "
            "chi phí ghi trên bảng nóng nhất.",
            "DROP INDEX IDX_REQUEUE_STATUS (B1).", {}))
    return out


def check_c02_explain_finddue(db, cfg):
    """C02 — EXPLAIN FORMAT=TREE truy vấn findDueTasks (F-01)."""
    tree = db.scalar("EXPLAIN FORMAT=TREE "
                     "SELECT * FROM SYS_SCHEDULED_TASKS WHERE STATUS='SCHEDULED' "
                     "AND NEXT_RUN_AT IS NOT NULL AND NEXT_RUN_AT <= UTC_TIMESTAMP() "
                     "ORDER BY NEXT_RUN_AT ASC, PRIORITY DESC LIMIT 5")
    if tree is None:
        raise SkipCheck("EXPLAIN không trả dữ liệu")
    tree = str(tree)
    ev = {"plan": tree[:400]}
    bad = []
    if "filesort" in tree.lower():
        bad.append("filesort")
    if "index merge" in tree.lower() or "Index merge" in tree:
        bad.append("index merge")
    if "Table scan" in tree or "table scan" in tree.lower():
        bad.append("table scan")
    if bad:
        return [Finding("C02", "F-01", "Plan findDueTasks chưa tối ưu", "WARN",
                        "Plan đang chứa: " + ", ".join(bad) + " — xác nhận thiếu index composite.",
                        "Áp dụng B1 rồi chạy lại doctor để xác nhận plan sạch.",
                        ev)]
    return [Finding("C02", "F-01", "Plan findDueTasks", "OK",
                    "Range scan, không filesort.", "Giữ nguyên.", ev)]


def check_c03_log_table(db, cfg):
    """C03 — dung lượng & dự phóng SYS_TASK_EXECUTION_LOGS (F-04/G3)."""
    r = db.row1(
        "SELECT TABLE_ROWS, AVG_ROW_LENGTH, DATA_LENGTH, INDEX_LENGTH, DATA_FREE "
        "FROM information_schema.tables WHERE table_schema=DATABASE() "
        "AND table_name='SYS_TASK_EXECUTION_LOGS'")
    rows_n = r.get("table_rows", 0) or 0
    total_gb = ((r.get("data_length", 0) or 0) + (r.get("index_length", 0) or 0)) / 1e9
    ev = {"approx_rows": rows_n, "total_gb": round(total_gb, 2),
          "avg_row_bytes": r.get("avg_row_length"), "data_free_bytes": r.get("data_free")}
    ddl = str(db.scalar("SHOW CREATE TABLE SYS_TASK_EXECUTION_LOGS") or "")
    partitioned = "PARTITION BY" in ddl.upper()
    ev["partitioned"] = partitioned
    findings = []
    sev = "OK"
    detail = f"~{rows_n:,} dòng, {total_gb:.2f} GB (data+index), partitioned={partitioned}."
    if not partitioned and rows_n > 5_000_000:
        sev = "WARN"
        detail += " Bảng lớn chưa partition — purge DELETE sẽ trở thành giao dịch dài."
    elif not partitioned:
        sev = "INFO"
        detail += " Còn nhỏ nhưng nên partition theo ngày trước khi vượt ~5 triệu dòng."
    if total_gb > 100:
        sev = "CRITICAL"
    findings.append(Finding("C03", "F-04/G3", "Dung lượng bảng log", sev, detail,
                            "Triển khai G3: partition RANGE theo TO_DAYS(EXECUTED_AT), "
                            "purge = DROP PARTITION (B3).", ev))
    # dự phóng theo lưu lượng mục tiêu
    per_day = cfg.expected_per_day
    avg_kb = (r.get("avg_row_length") or 1500) / 1024.0
    year_gb = per_day * 365 * avg_kb / 1024 / 1024 * 1.6
    if not partitioned:
        findings.append(Finding(
            "C03", "F-04/G3", "Dự phóng 12 tháng nếu không partition", "WARN" if year_gb > 30 else "INFO",
            f"Ở {per_day:,} lần chạy/ngày, avg_row≈{avg_kb:.1f} KB → ~{year_gb:.0f} GB/năm "
            f"(hệ số index 60%).",
            "Không để bảng không partition vượt mốc này — lên lịch G3 sớm.",
            {"projected_year_gb": round(year_gb, 1)}))
    return findings


def check_c04_purge_retention(db, cfg):
    """C04 — hiệu quả purge/retention (F-04)."""
    oldest = db.scalar("SELECT MIN(EXECUTED_AT) FROM SYS_TASK_EXECUTION_LOGS")
    if oldest is None:
        return [Finding("C04", "F-04", "Retention bảng log", "OK",
                        "Bảng log rỗng.", "Giữ nguyên.", {})]
    age_days = (now_utc() - oldest).total_seconds() / 86400
    ret = cfg.retention_days
    ev = {"oldest_executed_at": str(oldest), "age_days": round(age_days, 1),
          "retention_days": ret}
    if age_days > ret + 2:
        return [Finding("C04", "F-04", "Purge chưa xử lý hết dữ liệu cũ", "WARN",
                        f"Dòng cũ nhất {age_days:.1f} ngày > retention {ret} ngày — purge "
                        f"đơn khối DELETE đang không theo kịp (hoặc bị tắt).",
                        "Chuyển purge theo batch LIMIT 2000 lặp (B2) rồi DROP PARTITION (G3).",
                        ev)]
    return [Finding("C04", "F-04", "Retention bảng log", "OK",
                    f"Dòng cũ nhất {age_days:.1f} ngày ≤ retention {ret} ngày.",
                    "Giữ nguyên; lên G3 khi bảng lớn.", ev)]


def check_c05_zombie_claims(db, cfg, fix=False):
    """C05 — zombie RUNNING claims (F-07), hai lớp:
      (a) RUNNING claim đã quá TIMEOUT_SECONDS;
      (b) RUNNING nhưng CLAIMED_AT IS NULL — TaskRecovery của app coi
          claimedAt == null là stale (manus review round 2: các query cũ
          bỏ sót lớp này)."""
    rows = db.rows(
        "SELECT ID, TASK_NAME, WORKER_ID, CLAIMED_AT, TIMEOUT_SECONDS, REQUEUE_ON_FAILURE "
        "FROM SYS_SCHEDULED_TASKS WHERE STATUS='RUNNING' "
        "AND (CLAIMED_AT IS NULL OR CLAIMED_AT < UTC_TIMESTAMP() - INTERVAL TIMEOUT_SECONDS SECOND)")
    no_claim = [str(r["id"]) for r in rows if r.get("claimed_at") is None]
    stale = [str(r["id"]) for r in rows if r.get("claimed_at") is not None]
    ev = {"stale_running": stale, "no_claim_running": no_claim}
    if not rows:
        return [Finding("C05", "F-07", "Zombie claim", "OK",
                        "Không có RUNNING nào vượt TIMEOUT_SECONDS hay mất CLAIMED_AT.",
                        "Giữ nguyên.", ev)]
    parts = []
    if stale:
        parts.append(f"{len(stale)} RUNNING claim quá TIMEOUT_SECONDS")
    if no_claim:
        parts.append(f"{len(no_claim)} RUNNING mất CLAIMED_AT (claimedAt == null — "
                     "TaskRecovery của app coi là stale)")
    f = Finding("C05", "F-07", "Zombie RUNNING claim (F-07)", "CRITICAL" if len(rows) > 5 else "WARN",
                "; ".join(parts) + ": worker chết hoặc crash giữa lúc set STATUS='RUNNING' "
                "và ghi CLAIMED_AT — engine leader sẽ thu hồi trong tick kế, nếu không có "
                "leader hoạt động thì kẹt vĩnh viễn.",
                "Chờ leader thu hồi, hoặc chạy --fix để đánh dấu TIMEOUT theo đúng ngữ nghĩa "
                "TaskRecovery (chỉ các dòng REQUEUE_ON_FAILURE=0; dòng requeue để engine xử lý).",
                ev)
    if fix:
        fixed = 0
        for r in rows:
            if int(r.get("requeue_on_failure") or 0) == 1:
                continue
            # PR #12 review fix 5 + round 2: UPDATE tự revalidate ĐỦ cả hai
            # lớp staleness ngay trong WHERE (claim quá timeout HOẶC mất
            # CLAIMED_AT) — dòng được leader thu hồi + worker khác claim lại
            # (hoặc heartbeat làm mới claim) giữa lúc SELECT và UPDATE sẽ
            # không khớp predicate nữa => affected=0, không đè phiên sống.
            fixed += db.execute(
                "UPDATE SYS_SCHEDULED_TASKS SET STATUS='TIMEOUT', CLAIMED_AT=NULL, "
                "LAST_TRIGGER_ID=NULL, LAST_TRIGGER_TYPE=NULL, LAST_TRIGGER_AT=NULL, "
                "LAST_TRIGGERED_BY=NULL, LAST_TRIGGER_PARAMS=NULL, PRE_RUN_STATUS=NULL "
                "WHERE ID=%s AND STATUS='RUNNING' AND REQUEUE_ON_FAILURE=0 "
                "AND (WORKER_ID IS NULL OR WORKER_ID = %s) "
                "AND (CLAIMED_AT IS NULL OR CLAIMED_AT < UTC_TIMESTAMP() - INTERVAL TIMEOUT_SECONDS SECOND)",
                (r["id"], r.get("worker_id"),))
        f.recommendation += f" [ĐÃ FIX: {fixed} dòng → TIMEOUT]"
        f.evidence["fixed"] = fixed
    return [f]


def check_c06_misfire_backlog(db, cfg):
    """C06 — backlog misfire (SLO schedule adherence)."""
    grace = cfg.misfire_grace_sec
    n = db.scalar(
        "SELECT COUNT(*) FROM SYS_SCHEDULED_TASKS WHERE STATUS='SCHEDULED' "
        "AND NEXT_RUN_AT IS NOT NULL AND NEXT_RUN_AT < UTC_TIMESTAMP() - INTERVAL %s SECOND "
        "AND (WORKER_ID IS NULL OR WORKER_ID = '')", (grace,))
    n = int(n or 0)
    ev = {"overdue_unclaimed": n, "grace_seconds": grace}
    if n > 100:
        return [Finding("C06", "SLO", "Backlog misfire lớn", "CRITICAL",
                        f"{n} task overdue chưa claim vượt grace {grace}s — dispatch loop "
                        f"chết hoặc vừa thoát downtime DB; sẽ tạo thundering herd khi hồi phục.",
                        "Kiểm tra leader/dispatcher còn sống; xem 6.2 báo cáo (quy trình sau "
                        "khôi phục: chạy lại TaskRecovery, kiểm tra misfire).", ev)]
    if n > 0:
        return [Finding("C06", "SLO", "Misfire nhẹ", "INFO",
                        f"{n} task overdue trong grace — bình thường khi đang tăng tải.",
                        "Theo dõi adherence hàng ngày (SLO bảng 2 báo cáo).", ev)]
    return [Finding("C06", "SLO", "Schedule adherence", "OK",
                    "Không có backlog overdue.", "Giữ nguyên.", ev)]


def check_c07_workers(db, cfg):
    """C07 — worker registry: ONLINE nhưng heartbeat timeout."""
    thr = cfg.stale_worker_sec
    stale = db.rows(
        "SELECT WORKER_ID, LAST_HEARTBEAT_AT FROM SYS_SCHEDULER_WORKERS "
        "WHERE STATUS='ONLINE' AND LAST_HEARTBEAT_AT < UTC_TIMESTAMP() - INTERVAL %s SECOND",
        (thr,))
    online = db.scalar("SELECT COUNT(*) FROM SYS_SCHEDULER_WORKERS WHERE STATUS='ONLINE'")
    ev = {"online": int(online or 0), "stale_but_online": [r["worker_id"] for r in stale]}
    if stale:
        return [Finding("C07", "F-08", "Worker ONLINE nhưng mất heartbeat", "WARN",
                        f"{len(stale)} worker ONLINE mà không heartbeat trong {thr}s "
                        f"(engine leader sẽ tự đánh dấu STALE trong tick kế).",
                        "Nếu lặp lại: node bị kẹt/crash — kiểm tra node và restart; "
                        "không cần sửa DB tay.", ev)]
    return [Finding("C07", "F-08", "Worker registry", "OK",
                    f"{int(online or 0)} worker ONLINE, heartbeat đều.", "Giữ nguyên.", ev)]


def check_c08_connections_locks(db, cfg):
    """C08 — connection pressure + giao dịch dài + chờ khóa (F-11, pool)."""
    out = []
    thr_c = int(db.show_value("SHOW GLOBAL STATUS LIKE 'Threads_connected'") or 0)
    thr_r = int(db.show_value("SHOW GLOBAL STATUS LIKE 'Threads_running'") or 0)
    max_c = int(db.show_value("SHOW VARIABLES LIKE 'max_connections'") or 0)
    pct = thr_c * 100.0 / max_c if max_c else 0
    ev = {"threads_connected": thr_c, "threads_running": thr_r, "max_connections": max_c}
    out.append(Finding("C08", "F-11", "Kết nối MySQL", "WARN" if pct > 80 else "OK",
                       f"Threads_connected={thr_c}/{max_c} ({pct:.0f}%), running={thr_r}.",
                       "Trên 80%: rà tổng pool = nodes × pool_size + 20% (mục 5.4 báo cáo).", ev))
    try:
        long_trx = db.rows(
            "SELECT trx_id, TIMESTAMPDIFF(SECOND, trx_started, NOW()) AS DUR, trx_rows_modified "
            "FROM information_schema.innodb_trx "
            "WHERE trx_started < NOW() - INTERVAL 60 SECOND")
    except Exception:
        long_trx = []
    if long_trx:
        out.append(Finding("C08", "F-04", "Giao dịch dài >60s", "WARN",
                           f"{len(long_trx)} transaction đang giữ undo >60s — thủ phạm thường là "
                           f"purge DELETE đơn khối hoặc khóa ngoại cascade.",
                           "Áp dụng B2 (purge batch).", {"trx": [str(r["trx_id"]) + " " + str(r["dur"]) + "s" for r in long_trx]}))
    return out


def check_c09_deadlocks(db, cfg):
    """C09 — counter deadlock (đường cơ sở)."""
    try:
        dl = int(db.scalar("SHOW GLOBAL STATUS LIKE 'Innodb_deadlocks'") or 0)
    except Exception:
        raise SkipCheck("không đọc được Innodb_deadlocks")
    ev = {"innodb_deadlocks_total": dl}
    if dl > 0:
        return [Finding("C09", "F-04", "Deadlock counter", "INFO",
                        f"Tổng cộng {dl} deadlock kể từ khởi động MySQL — thiết kế claim "
                        f"conditional-UPDATE không tạo deadlock; nguồn còn lại: purge/DDL.",
                        "Ghi đường cơ sở; deadlock tăng liên tục thì soi purge + DDL.",
                        ev)]
    return [Finding("C09", "F-04", "Deadlock counter", "OK", "Chưa có deadlock nào.",
                    "Giữ nguyên.", ev)]


def check_c10_replication(db, cfg):
    """C10 — replication nếu đã cấu hình (G2)."""
    replica = None
    for stmt in ("SHOW REPLICA STATUS", "SHOW SLAVE STATUS"):
        try:
            rs = db.rows(stmt)
            replica = rs[0] if rs else None
            break
        except Exception:
            continue
    if replica is None:
        return [Finding("C10", "G2/F-12", "Replication", "WARN" if cfg.expect_replica else "INFO",
                        "Chưa cấu hình replica — hiện trạng SPOF một instance."
                        if not cfg.expect_replica else
                        "Không đọc được trạng thái replica dù đã bật chế độ kỳ vọng.",
                        "Triển khai G2: semi-sync replica + Orchestrator; RPO ≤ 5 phút, RTO ≤ 30 phút.",
                        {})]
    lag = replica.get("seconds_behind_source", replica.get("seconds_behind_master"))
    lag = -1 if lag is None else int(lag)
    ev = {"lag_seconds": lag}
    if lag > 600:
        sev, detail = "CRITICAL", f"Replication lag {lag}s — replica đã lệch quá xa."
    elif lag > 60:
        sev, detail = "WARN", f"Replication lag {lag}s vượt mục tiêu SLO (p95 ≤ 10s)."
    else:
        sev, detail = "OK", f"Replication lag {lag}s trong mục tiêu."
    return [Finding("C10", "G2", "Replication lag", sev, detail,
                    "Lag kéo dài: kiểm tra đĩa replica,purge DELETE khối, bảng chưa partition (G3).", ev)]


def check_c11_security_posture(db, cfg):
    """C11 — bảo mật & posture (F-11, F-10, F-13, G4/G5 tiến độ)."""
    out = []
    user = str(db.scalar("SELECT CURRENT_USER()") or "")
    is_root = user.lower().startswith("root")
    out.append(Finding("C11", "F-11", "User kết nối", "CRITICAL" if is_root else "OK",
                       f"Doctor đang nối bằng {user}."
                       + (" — ứng dụng/ops chạy root vi phạm least privilege." if is_root else ""),
                       "Tạo user ứng dụng riêng không DDL; user migration riêng khi cần ALTER (G7).",
                       {"current_user": user}))
    try:
        ssl_cipher = db.scalar("SHOW STATUS LIKE 'Ssl_cipher'")
        ssl_on = bool(ssl_cipher)
    except Exception:
        ssl_on = None
    if ssl_on is False:
        out.append(Finding("C11", "F-11", "TLS phiên kết nối", "WARN",
                           "Phiên hiện tại không TLS (Ssl_cipher rỗng).",
                           "Bật sslMode=REQUIRED (FlowSQL: .ssl(true) hoặc URL sslMode). "
                           "Doctor cũng hỗ trợ --ssl-ca.", {}))
    slow_log = db.row1("SHOW VARIABLES WHERE Variable_name IN ('slow_query_log','long_query_time')")
    slow_on = str(slow_log.get("slow_query_log", "")).lower() == "on"
    out.append(Finding("C11", "G6", "Slow query log", "OK" if slow_on else "WARN",
                       f"slow_query_log={'ON' if slow_on else 'OFF'}, "
                       f"long_query_time={slow_log.get('long_query_time', '?')}.",
                       "Bật ON với long_query_time=0.2 (mục 6.3 báo cáo).", dict(slow_log)))
    cols = db.rows(
        "SELECT table_name, column_name FROM information_schema.columns "
        "WHERE table_schema=DATABASE() AND column_name IN ('CLAIM_SEQ','TENANT_ID')")
    has_seq = any(r["column_name"] == "CLAIM_SEQ" for r in cols)
    has_tenant = any(r["column_name"] == "TENANT_ID" for r in cols)
    out.append(Finding("C11", "G4/G5", "Tiến độ G4/G5 (CLAIM_SEQ / TENANT_ID)", "INFO",
                       f"CLAIM_SEQ={'có' if has_seq else 'chưa có'}; "
                       f"TENANT_ID={'có' if has_tenant else 'chưa có'}.",
                       "G4: fencing finalize (bản nhẹ: WHERE STATUS='RUNNING' AND WORKER_ID=...). "
                       "G5: thêm TENANT_ID + UK(TENANT_ID, TASK_NAME) khi chốt SaaS.", {}))
    migs = db.rows("SELECT VERSION FROM SYS_BATCH_MIGRATIONS ORDER BY VERSION")
    out.append(Finding("C11", "F-13", "Sổ migration", "INFO",
                       f"{len(migs)} version đã áp dụng: "
                       + ", ".join(m["version"] for m in migs[-5:]),
                       "Không sửa schema tay (schema drift) — mọi thay đổi qua migration.", {}))
    return out


# ---------------------------------------------------------------- reporting

def _cid(fn):
    """check_c02_explain_finddue -> C02."""
    part = fn.__name__.split("_")[1] if fn.__name__.split("_")[1].startswith("c") else "??"
    return "C" + part[1:].upper().zfill(2)


def run_checks(db, cfg, fix=False):
    results = []
    for fn in (check_c01_hotpath_indexes, check_c02_explain_finddue, check_c03_log_table,
               check_c04_purge_retention, check_c06_misfire_backlog, check_c07_workers,
               check_c08_connections_locks, check_c09_deadlocks, check_c10_replication,
               check_c11_security_posture):
        try:
            results.extend(fn(db, cfg))
        except SkipCheck as e:
            results.append(Finding(_cid(fn), "-", fn.__name__, "INFO",
                                   f"Bỏ qua: {e}", "", {}))
        except Exception as e:
            results.append(Finding(_cid(fn), "-", fn.__name__, "WARN",
                                   f"Lỗi khi chạy check: {e.__class__.__name__}: {e}",
                                   "Kiểm tra quyền SELECT/information_schema của user.", {}))
    results.extend(check_c05_zombie_claims(db, cfg, fix=fix))
    results.sort(key=lambda f: (-f.rank, f.cid))
    return results


def selftest_findings():
    """Kết quả giả lập đủ mọi mức nghiêm trọng (không cần DB)."""
    tree_ok = "-> Index range scan on SYS_SCHEDULED_TASKS using IDX_TASKS_DUE"
    return [
        Finding("C01", "F-01/G1", "Thiếu index composite cho findDueTasks", "CRITICAL",
                "[SELFTEST] Chỉ có IDX_STATUS và IDX_NEXT_RUN đơn cột.",
                "Áp dụng B1: ADD INDEX IDX_TASKS_DUE.", {"indexes": {"IDX_STATUS": ["STATUS"]}}),
        Finding("C02", "F-01", "Plan findDueTasks chưa tối ưu", "WARN",
                "[SELFTEST] Plan chứa: filesort.",
                "Áp dụng B1 rồi chạy lại doctor.", {"plan": "-> Sort: filesort (fake)"}),
        Finding("C03", "F-04/G3", "Dung lượng bảng log", "WARN",
                "[SELFTEST] ~6.200.000 dòng, 9.40 GB, partitioned=False.",
                "Triển khai G3 partition theo ngày.", {"approx_rows": 6200000, "total_gb": 9.4}),
        Finding("C04", "F-04", "Purge chưa xử lý hết dữ liệu cũ", "WARN",
                "[SELFTEST] Dòng cũ nhất 41.2 ngày > retention 30 ngày.",
                "Chuyển purge batch (B2).", {"age_days": 41.2}),
        Finding("C05", "F-07", "Zombie RUNNING claim (F-07)", "WARN",
                "[SELFTEST] 2 RUNNING đã vượt TIMEOUT_SECONDS.",
                "Chờ leader thu hồi hoặc --fix.", {"stale_running": [101, 202]}),
        Finding("C06", "SLO", "Misfire nhẹ", "INFO", "[SELFTEST] 3 task overdue trong grace.",
                "Theo dõi adherence.", {"overdue_unclaimed": 3}),
        Finding("C07", "F-08", "Worker registry", "OK", "[SELFTEST] 3 worker ONLINE.",
                "Giữ nguyên.", {"online": 3}),
        Finding("C08", "F-11", "Kết nối MySQL", "OK", "[SELFTEST] 21/200 (11%).", "Giữ nguyên.", {}),
        Finding("C09", "F-04", "Deadlock counter", "OK", "[SELFTEST] Chưa có deadlock.",
                "Giữ nguyên.", {"innodb_deadlocks_total": 0}),
        Finding("C10", "G2/F-12", "Replication", "INFO",
                "[SELFTEST] Chưa cấu hình replica — hiện trạng SPOF một instance.",
                "Triển khai G2 semi-sync replica + Orchestrator.", {}),
        Finding("C11", "F-11", "User kết nối", "CRITICAL",
                "[SELFTEST] Doctor đang nối bằng root@%. — ứng dụng/ops chạy root vi phạm least privilege.",
                "Tạo user ứng dụng riêng (G7).", {"current_user": "root@%"}),
        Finding("C11", "G6", "Slow query log", "WARN", "[SELFTEST] slow_query_log=OFF.",
                "Bật ON, long_query_time=0.2.", {}),
        Finding("C11", "G4/G5", "Tiến độ G4/G5 (CLAIM_SEQ / TENANT_ID)", "INFO",
                "[SELFTEST] CLAIM_SEQ=chưa có; TENANT_ID=chưa có.",
                "G4 fencing nhẹ; G5 khi chốt SaaS.", {}),
    ]


# ---------------------------------------------------------------- ollama

def ollama_advise(base_url, model, findings, timeout=120):
    """Gửi findings cho Ollama /api/chat (stream=false) — trả về văn bản khuyến nghị."""
    compact = [{"id": f.cid, "ref": f.ref, "severity": f.severity,
                "title": f.title, "detail": f.detail} for f in findings]
    system = (
        "Bạn là Principal DBA của hệ thống DevHub Batch Platform (MySQL 8, batch scheduler). "
        "Dưới đây là kết quả health-check dạng JSON. Hãy trả lời TIẾNG VIỆT, ngắn gọn, đúng thứ tự: "
        "1) 3 việc ưu tiên làm NGAY (ghi rõ câu SQL/hành động nếu có); "
        "2) rủi ro nếu trì hoãn; 3) một câu trạng thái tổng thể. "
        "Chỉ dựa trên dữ liệu được cung cấp, không suy diễn ngoài dữ liệu."
    )
    payload = {
        "model": model,
        "stream": False,
        "messages": [
            {"role": "system", "content": system},
            {"role": "user", "content": json.dumps(compact, ensure_ascii=False)},
        ],
        "options": {"temperature": 0.2},
    }
    req = urllib.request.Request(
        base_url.rstrip("/") + "/api/chat",
        data=json.dumps(payload).encode("utf-8"),
        headers={"Content-Type": "application/json"}, method="POST")
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        body = json.loads(resp.read().decode("utf-8"))
    return body.get("message", {}).get("content", "").strip()


# ---------------------------------------------------------------- main

def parse_args(argv):
    p = argparse.ArgumentParser(
        description="batch-doctor — health-check MySQL cho DevHub Batch Platform (báo cáo F-01..F-14/G1..G5)")
    p.add_argument("--host", default=os.environ.get("BATCH_DOCTOR_HOST", "127.0.0.1"))
    p.add_argument("--port", type=int, default=int(os.environ.get("BATCH_DOCTOR_PORT", "3306")))
    p.add_argument("--db", default=os.environ.get("BATCH_DOCTOR_DB", "devhub_rbac"))
    p.add_argument("--user", default=os.environ.get("BATCH_DOCTOR_USER", "batch_app"))
    p.add_argument("--password", default=os.environ.get("BATCH_DOCTOR_PASSWORD", ""))
    p.add_argument("--ssl-ca", default=None, help="đường dẫn CA PEM để nối TLS (F-11)")
    p.add_argument("--retention-days", type=int, default=30)
    p.add_argument("--misfire-grace-sec", type=int, default=30)
    p.add_argument("--stale-worker-sec", type=int, default=30)
    p.add_argument("--expected-per-day", type=int, default=100000,
                   help="lưu lượng mục tiêu (lần chạy/ngày) cho dự phóng dung lượng")
    p.add_argument("--expect-replica", action="store_true",
                   help="chấm WARN nếu chưa có replica (đang trong lộ trình G2)")
    p.add_argument("--fix", action="store_true",
                   help="sửa an toàn: thu hồi zombie claim (REQUEUE_ON_FAILURE=0) theo TaskRecovery")
    p.add_argument("--yes", action="store_true", help="bắt buộc kèm --fix để bỏ xác nhận")
    p.add_argument("--json", action="store_true", help="xuất JSON thay vì bảng console")
    p.add_argument("--watch", type=int, default=0, metavar="GIÂY",
                   help="chạy lại mỗi N giây (chế độ giám sát liên tục)")
    p.add_argument("--ollama", default=None, metavar="URL",
                   help="gửi findings cho Ollama để nhận khuyến nghị (vd http://127.0.0.1:11434)")
    p.add_argument("--model", default="llama3.1", help="model Ollama (mặc định llama3.1)")
    p.add_argument("--selftest", action="store_true", help="chạy bằng dữ liệu giả, không cần DB")
    return p.parse_args(argv)


def print_report(findings, cfg, advice=None):
    c = Color(sys.stdout.isatty())
    print(c.head("════════ batch-doctor — DevHub Batch Platform ════════"))
    worst = max((f.rank for f in findings), default=0)
    for f in findings:
        icon = {"OK": c.ok("[OK]"), "INFO": c.info("[INFO]"), "WARN": c.warn("[WARN]"),
                "CRITICAL": c.crit("[CRIT]")}[f.severity]
        print(f"{icon} {c.dim(f.cid + '/' + f.ref):14} {f.title}")
        print(f"      {f.detail}")
        if f.recommendation:
            print(f"      → {c.dim(f.recommendation)}")
    print(c.dim("─" * 60))
    counts = {}
    for f in findings:
        counts[f.severity] = counts.get(f.severity, 0) + 1
    print("Tổng:", " | ".join(f"{k}: {v}" for k, v in sorted(counts.items())))
    if advice:
        print(c.head("── Ollama khuyến nghị (" + cfg.model + ") ──"))
        print(advice)
    return worst


def main(argv=None):
    args = parse_args(argv if argv is not None else sys.argv[1:])
    cfg = args  # namespace dùng chung
    if args.fix and not args.yes:
        print("--fix yêu cầu kèm --yes (thao tác ghi DB).", file=sys.stderr)
        return 2

    if args.watch > 0 and not args.selftest:
        # Chế độ giám sát liên tục: chạy lại mỗi N giây, Ctrl+C để dừng.
        while True:
            code = run_once(args)
            sys.stdout.flush()
            print(Color(sys.stdout.isatty()).dim(f"── chạy lại sau {args.watch}s (Ctrl+C để dừng) ──"))
            time.sleep(args.watch)
            code = code  # exit code của vòng cuối
    else:
        code = run_once(args)
    return code


def run_once(args):
    """Một lượt kiểm tra đầy đủ; trả về exit code."""
    db = None
    findings = []
    try:
        if args.selftest:
            findings = selftest_findings()
        else:
            if pymysql is None:
                print("Thiếu pymysql: pip install pymysql (hoặc dùng --selftest).", file=sys.stderr)
                return 2
            db = Db(args)
            findings = run_checks(db, args, fix=args.fix)
    finally:
        if db:
            db.close()

    advice = None
    if args.ollama and findings:
        try:
            advice = ollama_advise(args.ollama, args.model, findings)
        except (urllib.error.URLError, TimeoutError, OSError, json.JSONDecodeError) as e:
            advice = None
            sys.stderr.write(f"⚠️  Ollama không phản hồi ({args.ollama}, model {args.model}): {e}\n"
                             "→ Tiếp tục với kết quả check (không ảnh hưởng exit code).\n")

    worst = max((f.rank for f in findings), default=0)
    if args.json:
        doc = {"generated_at": now_utc().isoformat() + "Z",
               "selftest": bool(args.selftest),
               "worst": {0: "OK", 1: "OK", 2: "WARN", 3: "CRITICAL"}[worst],
               "findings": [asdict(f) for f in findings],
               "ollama_advice": advice}
        print(json.dumps(doc, ensure_ascii=False, indent=1))
        return {0: 0, 1: 0, 2: 1, 3: 2}[worst]

    worst_print = print_report(findings, args, advice)
    return {0: 0, 1: 0, 2: 1, 3: 2}[worst_print]


if __name__ == "__main__":
    sys.exit(main())
