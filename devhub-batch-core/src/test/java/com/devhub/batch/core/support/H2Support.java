package com.devhub.batch.core.support;

import com.devhub.batch.core.repository.JdbcTaskRepository;
import vn.io.devhub.flowsql.DataSet;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * In-memory H2 (MySQL compatibility mode) database served by a FlowSQL
 * {@link DataSet}, with the scheduler schema applied — used by fast unit
 * tests. Each instance gets a fresh database name.
 */
public final class H2Support implements AutoCloseable {

    private final DataSet db;
    private final JdbcTaskRepository repo;

    private H2Support(DataSet db, JdbcTaskRepository repo) {
        this.db = db;
        this.repo = repo;
    }

    public static H2Support create() {
        String name = "batch_" + Long.toUnsignedString(System.nanoTime());
        DataSet db = DataSet.h2(name)
                .jdbcUrl("jdbc:h2:mem:" + name
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1")
                .user("sa")
                .pass("")
                .maxPoolSize(4)
                .poolName("h2-" + name);
        applySchema(db);
        return new H2Support(db, new JdbcTaskRepository(db));
    }

    private static void applySchema(DataSet db) {
        for (String statement : splitStatements(readSchema())) {
            try {
                db.execute(statement);
            } catch (RuntimeException e) {
                throw new IllegalStateException("schema-h2.sql failed: " + statement, e);
            }
        }
    }

    private static String readSchema() {
        try (InputStream is = H2Support.class.getResourceAsStream("/schema-h2.sql");
             BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) sb.append(line).append('\n');
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read schema-h2.sql", e);
        }
    }

    static List<String> splitStatements(String sql) {
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String rawLine : sql.split("\n")) {
            String line = rawLine.trim();
            if (line.startsWith("--") || line.isEmpty()) continue;
            current.append(line).append('\n');
            if (line.endsWith(";")) {
                String statement = current.toString().trim();
                statement = statement.substring(0, statement.length() - 1).trim();
                if (!statement.isEmpty()) statements.add(statement);
                current.setLength(0);
            }
        }
        String tail = current.toString().trim();
        if (!tail.isEmpty()) statements.add(tail);
        return statements;
    }

    public JdbcTaskRepository repo() { return repo; }

    public DataSet db() { return db; }

    /** Direct FlowSQL helper for test setup/verification (named parameters). */
    public int update(String sql, Map<String, Object> params) {
        return db.execute(sql, params);
    }

    /** Returns the first column of the first row as a string (null when SQL NULL). */
    public String queryString(String sql) {
        Object value = db.queryScalar(sql, Map.of());
        return value == null ? null : String.valueOf(value);
    }

    @Override
    public void close() {
        db.close();
    }
}
