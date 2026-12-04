package com.devhub.batch.core.migrate;

import org.junit.jupiter.api.Test;
import vn.io.devhub.flowsql.DBType;
import vn.io.devhub.flowsql.DataSet;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PR #12 review verification: advisory-lock behavior của DatabaseMigrator
 * (F-13) — thứ tự GET_LOCK → DDL → RELEASE_LOCK, timeout, và H2 bypass.
 * Không cần MySQL thật: DataSet được fake ghi lại mọi câu SQL đã thực thi.
 */
class DatabaseMigratorTest {

    private static final String LOCK_SQL = "SELECT GET_LOCK('devhub-batch-migrate', 120)";
    private static final String RELEASE_SQL = "SELECT RELEASE_LOCK('devhub-batch-migrate')";
    private static final String REGISTRY_SQL = "CREATE TABLE IF NOT EXISTS SYS_BATCH_MIGRATIONS";

    /** Ghi lại mọi SQL; inTransaction chỉ chạy work; queryScalar trả kết quả lock. */
    static class FakeDataSet extends DataSet {
        final List<String> executed = new ArrayList<>();
        final boolean lockAcquired;
        private final DBType type;

        FakeDataSet(DBType type, boolean lockAcquired) {
            this.type = type;
            this.lockAcquired = lockAcquired;
        }

        @Override public DBType dbType() { return type; }

        @Override public Object queryScalar(String sql, Map<String, ?> params) {
            executed.add(sql);
            return lockAcquired ? 1 : 0;
        }

        @Override public List<Map<String, Object>> query(String sql, Map<String, ?> params) {
            executed.add(sql);
            return List.of();
        }

        @Override public int execute(String sql, Map<String, ?> params) {
            executed.add(sql);
            return 1;
        }

        @Override public void inTransaction(Runnable work) { work.run(); }
    }

    /** Vị trí phần tử CHỨA needle (executed ghi câu SQL đầy đủ, không equalsexact). */
    private static int indexOfContaining(List<String> list, String needle) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).contains(needle)) return i;
        }
        return -1;
    }

    @Test
    void mysqlType_locksAroundMigrationsAndReleasesInFinally() {
        FakeDataSet db = new FakeDataSet(DBType.MYSQL, true);
        List<String> applied = new DatabaseMigrator(db).migrate();

        // 7 script migration trên classpath (3 gốc + V20260818 watchlist
        // + V20261202 hot-path indexes + V20261203 claim token
        // + V20261204 batch source file).
        assertEquals(7, applied.size());
        int lockAt = indexOfContaining(db.executed, LOCK_SQL);
        int registryAt = indexOfContaining(db.executed, REGISTRY_SQL);
        assertTrue(lockAt >= 0, "phải có GET_LOCK");
        assertTrue(registryAt > lockAt, "GET_LOCK phải chạy TRƯỚC registry/DDL");
        assertEquals(RELEASE_SQL, db.executed.get(db.executed.size() - 1),
                "RELEASE_LOCK phải là câu cuối (finally), sau markApplied INSERT");
        assertTrue(applied.contains("V20261202__hotpath_indexes.sql"));
        assertTrue(applied.contains("V20261203__claim_token.sql"));
        assertTrue(applied.contains("V20261204__batch_source_file.sql"));
    }

    @Test
    void mysqlType_lockTimeoutAbortsBeforeAnyDdl() {
        FakeDataSet db = new FakeDataSet(DBType.MYSQL, false);
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new DatabaseMigrator(db).migrate());
        assertTrue(ex.getMessage().contains("migration lock timeout"));
        assertTrue(db.executed.contains(LOCK_SQL));
        assertFalse(db.executed.stream().anyMatch(s -> s.startsWith(REGISTRY_SQL)),
                "không được đụng DDL khi chưa giữ được lock");
        assertFalse(db.executed.contains(RELEASE_SQL),
                "không có lock thì không nhả lock");
        assertFalse(db.executed.stream().anyMatch(s -> s.startsWith("INSERT INTO SYS_BATCH_MIGRATIONS")),
                "không markApplied script nào");
    }

    @Test
    void h2Type_skipsAdvisoryLockEntirely() {
        FakeDataSet db = new FakeDataSet(DBType.H2, true);
        List<String> applied = new DatabaseMigrator(db).migrate();
        assertEquals(7, applied.size());
        assertFalse(db.executed.contains(LOCK_SQL), "H2 demo không có GET_LOCK");
        assertFalse(db.executed.contains(RELEASE_SQL));
        assertTrue(indexOfContaining(db.executed, REGISTRY_SQL) >= 0);
    }
}
