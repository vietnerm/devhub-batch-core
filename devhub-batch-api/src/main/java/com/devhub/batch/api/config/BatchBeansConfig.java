package com.devhub.batch.api.config;

import com.devhub.batch.core.config.BatchConfig;
import com.devhub.batch.core.migrate.DatabaseMigrator;
import com.devhub.batch.core.repository.JdbcTaskRepository;
import com.devhub.batch.core.repository.TaskRepository;
import com.devhub.batch.core.support.SchemaDiagnostics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableScheduling;
import vn.io.devhub.flowsql.DBType;
import vn.io.devhub.flowsql.DataSet;
import vn.io.devhub.flowsql.DataSetRegistry;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;

/**
 * Bridges the Spring world with the FlowSQL-based core:
 *
 *  - one shared FlowSQL {@link DataSet} ("main", built by FlowSqlAutoConfiguration
 *    from flowsql.datasources.*) is used by BOTH the API read model (DAOs)
 *    and the core engine (JdbcTaskRepository);
 *  - a core {@link BatchConfig} is built from batch.* properties, while env
 *    vars (DB_URL, BATCH_*) still override everything (BatchConfig checks env first);
 *  - {@link SchedulerLifecycle} boots the real scheduler inside the API JVM
 *    (disable with BATCH_SCHEDULER_ENABLED=false for api-only nodes).
 */
@Configuration
@EnableScheduling
@EnableConfigurationProperties(ApiProperties.class)
public class BatchBeansConfig {

    private static final Logger log = LoggerFactory.getLogger(BatchBeansConfig.class);

    @Bean
    public BatchConfig batchConfig(Environment env) {
        Properties p = new Properties();
        put(p, env, "db.url", "flowsql.datasources.main.jdbc-url", null);
        put(p, env, "db.username", "flowsql.datasources.main.username", null);
        put(p, env, "db.password", "flowsql.datasources.main.password", null);
        put(p, env, "batch.poll-interval-ms", "batch.poll-interval-ms", null);
        put(p, env, "batch.heartbeat-interval-ms", "batch.heartbeat-interval-ms", null);
        put(p, env, "batch.reconcile-interval-ms", "batch.reconcile-interval-ms", null);
        put(p, env, "batch.stale-worker-threshold-ms", "batch.stale-worker-threshold-ms", null);
        put(p, env, "batch.misfire-grace-ms", "batch.misfire-grace-ms", null);
        put(p, env, "batch.log-retention-days", "batch.log-retention-days", null);
        put(p, env, "batch.cleanup-on-startup", "batch.cleanup-on-startup", null);
        put(p, env, "batch.thread-pool-size", "batch.thread-pool-size", null);
        put(p, env, "batch.leader-lock-name", "batch.leader-lock-name", null);
        put(p, env, "batch.migrate-on-startup", "batch.migrate-on-startup", null);
        put(p, env, "batch.scheduler.enabled", "batch.scheduler-enabled", null);
        put(p, env, "worker.id", "batch.worker-id", null);
        put(p, env, "worker.owner-id", "batch.worker-owner-id", null);
        put(p, env, "worker.owner-name", "batch.worker-owner-name", null);
        put(p, env, "worker.owner-email", "batch.worker-owner-email", null);
        put(p, env, "worker.environment", "batch.worker-environment", null);
        put(p, env, "worker.location", "batch.worker-location", null);
        put(p, env, "worker.app-version", "batch.worker-app-version", null);
        return new BatchConfig(p, System.getenv());
    }

    /** Expose the shared "main" pool as a bean so DAOs/engine can inject DataSet directly. */
    @Bean
    public DataSet mainDataSet(DataSetRegistry registry) {
        return registry.get("main");
    }

    @Bean
    public TaskRepository taskRepository(DataSet db) {
        return new JdbcTaskRepository(db);
    }

    /**
     * Schema bootstrap on the FlowSQL pool (replaces spring.sql.init, which only
     * works on a Spring-managed DataSource):
     *  - H2 (demo profile): apply classpath sql/h2-schema.sql — idempotent
     *    CREATE TABLE IF NOT EXISTS, same DDL dialect as the core unit tests;
     *  - MySQL/other: the core DatabaseMigrator applies db/migration/*.sql.
     */
    @Bean
    public InitializingBean databaseMigrationInitializer(DataSet db, BatchConfig batchConfig) {
        return () -> {
            if (db.dbType() == DBType.H2) {
                applyH2Schema(db);
            } else if (batchConfig.isMigrateOnStartup()) {
                new DatabaseMigrator(db).migrate();
            }
            // Post-bootstrap verification: names the exact missing columns while
            // the operator still has the startup log open (the failing UPDATE
            // hours later is the alternative — and it hides the cause).
            SchemaDiagnostics.logIfIncomplete(db, log);
        };
    }

    @Bean
    public SchedulerLifecycle schedulerLifecycle(DataSet db, BatchConfig batchConfig) {
        return new SchedulerLifecycle(db, batchConfig);
    }

    private static void applyH2Schema(DataSet db) {
        log.info("event=schema.h2_init source=sql/h2-schema.sql");
        for (String statement : splitStatements(readSchema())) {
            db.execute(statement);
        }
    }

    private static String readSchema() {
        try (InputStream is = BatchBeansConfig.class.getResourceAsStream("/sql/h2-schema.sql");
             BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) sb.append(line).append('\n');
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read sql/h2-schema.sql", e);
        }
    }

    /** Same splitter contract as core H2Support: strip '--' comment lines, split on ';'. */
    private static List<String> splitStatements(String sql) {
        List<String> statements = new java.util.ArrayList<>();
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

    private static void put(Properties p, Environment env, String key, String springKey, String def) {
        String value = env.getProperty(springKey, def);
        if (value != null) p.setProperty(key, value);
    }
}
