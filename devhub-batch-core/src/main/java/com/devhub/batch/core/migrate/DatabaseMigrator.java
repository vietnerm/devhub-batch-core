package com.devhub.batch.core.migrate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import vn.io.devhub.flowsql.DBType;
import vn.io.devhub.flowsql.DataSet;
import vn.io.devhub.flowsql.Rows;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import static vn.io.devhub.flowsql.DataSet.params;

/**
 * Minimal versioned SQL migration runner (Flyway-style file naming, no
 * dependency): executes classpath db/migration/*.sql in lexical order once,
 * tracking applied versions in SYS_BATCH_MIGRATIONS.
 *
 * The whole run shares one connection via the FlowSQL thread-bound
 * transaction — required because the guarded MySQL ALTERs pack
 * SET/PREPARE/EXECUTE/DEALLOCATE sequences that must run on the same session.
 */
public final class DatabaseMigrator {

    private static final Logger log = LoggerFactory.getLogger(DatabaseMigrator.class);
    private static final String BASE = "db/migration";

    private final DataSet db;

    public DatabaseMigrator(DataSet db) {
        this.db = db;
    }

    public synchronized List<String> migrate() {
        List<String> applied = new ArrayList<>();
        db.inTransaction(() -> {
            // F-13: N node khởi động cùng lúc không được chạy guarded-ALTER song
            // song — advisory lock giữ trên chính kết nối của thread-bound
            // transaction FlowSQL (điều kiện thiết kế trong javadoc class).
            boolean lockSupported = db.dbType() != DBType.H2; // H2 demo/IT: không có GET_LOCK
            if (lockSupported) {
                Object got = db.queryScalar("SELECT GET_LOCK('devhub-batch-migrate', 120)", Map.of());
                if (!(got instanceof Number n) || n.intValue() != 1) {
                    throw new IllegalStateException("migration lock timeout: node khác đang migrate");
                }
            }
            try {
                ensureRegistry();
                Set<String> done = alreadyApplied();
                for (String script : scanScripts()) {
                    if (done.contains(script)) continue;
                    apply(script);
                    markApplied(script);
                    applied.add(script);
                    log.info("event=migration.applied version={}", script);
                }
            } finally {
                if (lockSupported) {
                    db.execute("SELECT RELEASE_LOCK('devhub-batch-migrate')");
                }
            }
        });
        return applied;
    }

    private void ensureRegistry() {
        db.execute("CREATE TABLE IF NOT EXISTS SYS_BATCH_MIGRATIONS ("
                + "VERSION VARCHAR(190) PRIMARY KEY, "
                + "APPLIED_AT DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP)");
    }

    private Set<String> alreadyApplied() {
        Set<String> done = new TreeSet<>();
        for (java.util.Map<String, Object> row : db.query("SELECT VERSION FROM SYS_BATCH_MIGRATIONS")) {
            done.add(Rows.str(row, "VERSION"));
        }
        return done;
    }

    private void apply(String script) {
        String sql = readResource(BASE + "/" + script);
        for (String statement : splitStatements(sql)) {
            db.execute(statement);
        }
    }

    private void markApplied(String script) {
        db.execute("INSERT INTO SYS_BATCH_MIGRATIONS (VERSION) VALUES (:version)", params("version", script));
    }

    private String readResource(String path) {
        try (InputStream is = DatabaseMigrator.class.getClassLoader().getResourceAsStream(path);
             BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) sb.append(line).append('\n');
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read migration resource: " + path, e);
        }
    }

    /**
     * Splits on ';' outside single-quoted string literals, ignoring '--'
     * comment lines. Splitting per statement (not per line) is required for
     * the guarded ALTER lines, which pack SET/PREPARE/EXECUTE/DEALLOCATE on
     * one line — executed as separate statements on the same connection.
     */
    static List<String> splitStatements(String sql) {
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inString = false;
        for (String rawLine : sql.split("\n")) {
            String line = rawLine.trim();
            if (line.startsWith("--") || line.isEmpty()) continue;
            for (int i = 0; i < line.length(); i++) {
                char ch = line.charAt(i);
                current.append(ch);
                if (ch == '\'') {
                    // '' is an escaped quote inside a string literal
                    if (inString && i + 1 < line.length() && line.charAt(i + 1) == '\'') {
                        current.append('\'');
                        i++;
                    } else {
                        inString = !inString;
                    }
                } else if (ch == ';' && !inString) {
                    String statement = current.toString().trim();
                    statement = statement.substring(0, statement.length() - 1).trim();
                    if (!statement.isEmpty()) statements.add(statement);
                    current.setLength(0);
                }
            }
            current.append('\n');
        }
        String tail = current.toString().trim();
        if (!tail.isEmpty()) statements.add(tail);
        return statements;
    }

    private List<String> scanScripts() {
        TreeSet<String> names = new TreeSet<>();
        ClassLoader cl = Thread.currentThread().getContextClassLoader() != null
                ? Thread.currentThread().getContextClassLoader()
                : DatabaseMigrator.class.getClassLoader();
        try {
            Enumeration<URL> urls = cl.getResources(BASE);
            while (urls.hasMoreElements()) {
                URL url = urls.nextElement();
                if ("jar".equals(url.getProtocol())) {
                    collectFromJar(url, names);
                } else {
                    collectFromDirectory(url, names);
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("Cannot scan migration scripts", e);
        }
        return new ArrayList<>(names);
    }

    private void collectFromJar(URL url, TreeSet<String> names) throws Exception {
        JarURLConnection conn = (JarURLConnection) url.openConnection();
        conn.setUseCaches(false);
        try (JarFile jar = conn.getJarFile()) {
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (name.startsWith(BASE + "/") && name.endsWith(".sql")) {
                    names.add(name.substring(BASE.length() + 1));
                }
            }
        }
    }

    private void collectFromDirectory(URL url, TreeSet<String> names) throws Exception {
        File dir = new File(url.toURI());
        File[] files = dir.listFiles((d, n) -> n.endsWith(".sql"));
        if (files != null) for (File f : files) names.add(f.getName());
    }
}
