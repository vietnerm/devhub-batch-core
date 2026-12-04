"""Unit test cho batch_doctor (không cần MySQL):
- C08 parsing cột Value của SHOW (PR #12 review fix 4);
- C05 --fix: predicate revalidate staleness + worker identity trong WHERE
  (PR #12 review fix 5), hành vi concurrency-safe.
Chạy: python3 scripts/batch-doctor/test_batch_doctor.py
"""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import batch_doctor as bd  # noqa: E402


class Cfg:
    retention_days = 30
    misfire_grace_sec = 300
    stale_worker_sec = 60


class FakeDb:
    """Db giả: trả kết quả SHOW dạng (Variable_name, Value) như MySQL thật."""

    def __init__(self, show_rows=None, fix_results=None, stale_rows=None):
        self.show_rows = show_rows or {}
        self.fix_results = list(fix_results or [])
        self.stale_rows = stale_rows or []
        self.executed = []

    def rows(self, sql, params=None):
        if sql.startswith("SHOW"):
            name = sql.split("'")[1]
            # Db.rows thật lower-case mọi key ({k.lower(): v}) — giả đúng như vậy.
            return [{"variable_name": name, "value": self.show_rows.get(name)}]
        if sql.startswith("SELECT ID, TASK_NAME"):
            return self.stale_rows
        return []

    def scalar(self, sql, params=None):  # giữ để chứng minh C08 không dùng nữa
        rs = self.rows(sql, params)
        return next(iter(rs[0].values()), None) if rs else None

    def show_value(self, sql, params=None):
        rs = self.rows(sql, params)
        return rs[0].get("value") if rs else None

    def execute(self, sql, params=None):
        self.executed.append((sql, params))
        return self.fix_results.pop(0) if self.fix_results else 1


class TestC08ValueParsing(unittest.TestCase):
    """Fix 4: SHOW trả 2 cột Variable_name/Value — scalar() trả về tên biến,
    show_value() phải trả về Value và parsing số phải thành công."""

    SHOW = {"Threads_connected": 21, "Threads_running": 3, "max_connections": 200}

    def test_c08_parses_value_column(self):
        db = FakeDb(show_rows=self.SHOW)
        out = bd.check_c08_connections_locks(db, Cfg())
        ev = out[0].evidence
        self.assertEqual(21, ev["threads_connected"])
        self.assertEqual(3, ev["threads_running"])
        self.assertEqual(200, ev["max_connections"])
        self.assertIn("21/200", out[0].detail)
        self.assertIn("10%", out[0].detail)  # 21*100/200 = 10.5 -> %.0f làm tròn xuống

    def test_c08_warns_above_80_percent(self):
        db = FakeDb(show_rows={"Threads_connected": 190, "Threads_running": 5,
                               "max_connections": 200})
        out = bd.check_c08_connections_locks(db, Cfg())
        self.assertEqual("WARN", out[0].severity)

    def test_scalar_helper_returns_name_proving_the_old_bug(self):
        db = FakeDb(show_rows=self.SHOW)
        self.assertEqual("Threads_connected",
                         db.scalar("SHOW GLOBAL STATUS LIKE 'Threads_connected'"))


class TestC05FixConcurrency(unittest.TestCase):
    """Fix 5: --fix phải revalidate staleness/claim ngay trong WHERE."""

    def _stale_rows(self, worker_id="w-a"):
        return [{"id": 101, "task_name": "job-a", "worker_id": worker_id,
                 "claimed_at": "2026-12-01 00:00:00", "timeout_seconds": 60,
                 "requeue_on_failure": 0}]

    def test_fix_sql_revalidates_staleness_and_identity(self):
        db = FakeDb(stale_rows=self._stale_rows(), fix_results=[1])
        bd.check_c05_zombie_claims(db, Cfg(), fix=True)
        sql, params = db.executed[0]
        self.assertIn("STATUS='RUNNING'", sql)
        self.assertIn("CLAIMED_AT < UTC_TIMESTAMP() - INTERVAL TIMEOUT_SECONDS SECOND", sql)
        self.assertIn("WORKER_ID = %s", sql)
        self.assertIn("REQUEUE_ON_FAILURE=0", sql)
        self.assertEqual((101, "w-a"), params)

    def test_row_reclaimed_between_select_and_update_not_stomped(self):
        # Leader thu hồi + worker B claim lại giữa lúc SELECT và UPDATE:
        # claim mới không stale nữa -> predicate không khớp -> affected=0.
        db = FakeDb(stale_rows=self._stale_rows(), fix_results=[0])
        out = bd.check_c05_zombie_claims(db, Cfg(), fix=True)
        self.assertEqual(1, len(db.executed))
        self.assertEqual(0, out[0].evidence["fixed"])
        self.assertIn("[ĐÃ FIX: 0 dòng → TIMEOUT]", out[0].recommendation)

    def test_row_requeued_by_engine_skipped(self):
        db = FakeDb(stale_rows=[dict(self._stale_rows()[0], requeue_on_failure=1)])
        out = bd.check_c05_zombie_claims(db, Cfg(), fix=True)
        self.assertEqual([], db.executed)
        self.assertEqual(0, out[0].evidence.get("fixed", 0))


class TestC05NoClaimZombies(unittest.TestCase):
    """Manus round 2: C05 phải bắt cả RUNNING mà CLAIMED_AT IS NULL —
    TaskRecovery của app coi claimedAt == null là stale, query cũ bỏ sót."""

    def _no_claim_rows(self):
        return [{"id": 202, "task_name": "job-b", "worker_id": "w-b",
                 "claimed_at": None, "timeout_seconds": 60,
                 "requeue_on_failure": 0}]

    def test_no_claim_running_rows_are_reported(self):
        db = FakeDb(stale_rows=self._no_claim_rows())
        out = bd.check_c05_zombie_claims(db, Cfg())
        self.assertEqual(1, len(out))
        ev = out[0].evidence
        self.assertEqual(["202"], ev["no_claim_running"])
        self.assertEqual([], ev["stale_running"])
        self.assertNotEqual("OK", out[0].severity)
        self.assertIn("mất CLAIMED_AT", out[0].detail)

    def test_fix_predicate_covers_both_zombie_classes(self):
        db = FakeDb(stale_rows=self._no_claim_rows(), fix_results=[1])
        out = bd.check_c05_zombie_claims(db, Cfg(), fix=True)
        sql, params = db.executed[0]
        self.assertIn("CLAIMED_AT IS NULL", sql)
        self.assertIn("CLAIMED_AT < UTC_TIMESTAMP() - INTERVAL TIMEOUT_SECONDS SECOND", sql)
        self.assertEqual(1, out[0].evidence["fixed"])
        self.assertEqual((202, "w-b"), params)

    def test_mixed_rows_split_into_two_evidence_lists(self):
        mixed = self._no_claim_rows() + [
            {"id": 203, "task_name": "job-c", "worker_id": "w-c",
             "claimed_at": "2026-12-01 00:00:00", "timeout_seconds": 60,
             "requeue_on_failure": 0}]
        db = FakeDb(stale_rows=mixed)
        out = bd.check_c05_zombie_claims(db, Cfg())
        ev = out[0].evidence
        self.assertEqual(["202"], ev["no_claim_running"])
        self.assertEqual(["203"], ev["stale_running"])
        self.assertIn("1 RUNNING claim quá TIMEOUT_SECONDS", out[0].detail)
        self.assertIn("1 RUNNING mất CLAIMED_AT", out[0].detail)


if __name__ == "__main__":
    unittest.main(verbosity=2)
