package com.devhub.batch.api.dao;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import vn.io.devhub.flowsql.DataSet;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SourceFileDao trên H2 thật với đúng schema của hệ thống (sql/h2-schema.sql
 * toàn vẹn — bao gồm bảng mới V20261204 SYS_BATCH_SOURCE_FILE). Che phủ:
 * upsert content, compile result (byte[] BLOB), list meta không kéo BLOB,
 * và FK CASCADE về SYS_SCHEDULED_TASKS (xóa task → mã nguồn biến mất).
 * Mỗi test tự tạo task riêng — không phụ thuộc thứ tự chạy.
 */
class SourceFileDaoH2Test {

    private static DataSet db;
    private static SourceFileDao dao;

    @BeforeAll
    static void bootstrap() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:source-" + System.nanoTime()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        db = new DataSet(ds);
        applySchema("/sql/h2-schema.sql");
        dao = new SourceFileDao(db);
    }

    /** Schema file chỉ gồm CREATE/ALTER + comment '--' — tách theo ';' là đủ. */
    private static void applySchema(String resource) throws Exception {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                SourceFileDaoH2Test.class.getResourceAsStream(resource), StandardCharsets.UTF_8))) {
            StringBuilder cleaned = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("--")) continue;
                cleaned.append(line).append('\n');
            }
            for (String statement : cleaned.toString().split(";")) {
                if (!statement.isBlank()) db.execute(statement.trim());
            }
        }
    }

    private static long newTask(String name) {
        Object key = db.insert("INSERT INTO SYS_SCHEDULED_TASKS (TASK_NAME, BEAN_CLASS) VALUES (:n, :c)",
                DataSet.params("n", name, "c", "com.devhub.demo.SampleJob"));
        return ((Number) key).longValue();
    }

    @Test
    void insertFindUpdate_roundTripWithHashAndDraftReset() {
        long taskId = newTask("sync-orders");
        String sample = """
                package com.devhub.demo;

                import com.devhub.batch.core.Runner;

                public class SampleJob extends Runner {
                    @Override public void run() { log("hi"); }
                }
                """;
        dao.insert(taskId, "com/devhub/demo/SampleJob.java", sample, "hash-v1");
        assertEquals(1, dao.countByTask(taskId));

        SourceFileDao.SourceRow row = dao.find(taskId, "com/devhub/demo/SampleJob.java");
        assertNotNull(row);
        assertEquals("hash-v1", row.contentHash());
        assertEquals("DRAFT", row.compileStatus());
        assertTrue(row.content().contains("SampleJob extends Runner"));
        assertNull(row.compiledClasses());

        // Ghi đè nội dung → về DRAFT, compile result cũ bị xóa
        dao.updateCompileResult(row.id(), "com.devhub.demo.SampleJob", "COMPILED", "ok",
                new byte[]{1, 2, 3});
        assertEquals("COMPILED", dao.find(taskId, "com/devhub/demo/SampleJob.java").compileStatus());
        dao.updateContent(taskId, "com/devhub/demo/SampleJob.java", sample, "hash-v2");
        SourceFileDao.SourceRow afterEdit = dao.find(taskId, "com/devhub/demo/SampleJob.java");
        assertEquals("DRAFT", afterEdit.compileStatus());
        assertEquals("hash-v2", afterEdit.contentHash());
        assertNull(afterEdit.compiledClasses());
        assertNull(afterEdit.entryClass());
    }

    @Test
    void listMeta_carriesStatusAndBytesWithoutContent() {
        long taskId = newTask("list-meta");
        dao.insert(taskId, "com/devhub/demo/A.java", "public class A {}", "hash-a");
        dao.insert(taskId, "com/devhub/demo/B.java", "public class B {}", "hash-b");
        List<com.devhub.batch.api.dto.SourceDtos.SourceFileMeta> metas = dao.listMeta(taskId);
        assertEquals(2, metas.size());
        assertTrue(metas.stream().allMatch(m -> m.contentBytes() != null && m.contentBytes() > 0));
        assertTrue(metas.stream().allMatch(m -> "DRAFT".equals(m.compileStatus())));
        assertTrue(metas.stream().allMatch(m -> m.updatedAt() != null));
    }

    @Test
    void delete_returnsRowcount_andUnknownFileReturnsZero() {
        long taskId = newTask("delete-row");
        dao.insert(taskId, "com/devhub/demo/Del.java", "class Del {}", "hash-del");
        assertEquals(1, dao.delete(taskId, "com/devhub/demo/Del.java"));
        assertEquals(0, dao.delete(taskId, "com/devhub/demo/Del.java"));
    }

    @Test
    void compiledClassBlob_survivesRoundTrip() {
        long taskId = newTask("blob-round");
        dao.insert(taskId, "com/devhub/demo/BlobJob.java", "class BlobJob {}", "hash-blob");
        SourceFileDao.SourceRow row = dao.find(taskId, "com/devhub/demo/BlobJob.java");
        byte[] classes = {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE};
        dao.updateCompileResult(row.id(), "com.devhub.demo.BlobJob", "COMPILED", "entry", classes);
        assertArrayEquals(classes, dao.find(taskId, "com/devhub/demo/BlobJob.java").compiledClasses());
    }

    @Test
    void fkCascade_deletingTaskRemovesSources() {
        long taskId = newTask("cascade-victim");
        dao.insert(taskId, "com/devhub/demo/ToBeCascaded.java", "class ToBeCascaded {}", "hash-x");
        assertEquals(1, dao.countByTask(taskId));
        db.execute("DELETE FROM SYS_SCHEDULED_TASKS WHERE ID = :id", DataSet.params("id", taskId));
        assertEquals(0, dao.countByTask(taskId), "FK CASCADE phải xóa sạch file nguồn theo task");
    }
}
