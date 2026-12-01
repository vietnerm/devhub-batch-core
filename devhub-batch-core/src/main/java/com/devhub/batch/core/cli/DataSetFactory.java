package com.devhub.batch.core.cli;

import com.devhub.batch.core.config.BatchConfig;
import vn.io.devhub.flowsql.DBType;
import vn.io.devhub.flowsql.DataSet;

/** FlowSQL {@link DataSet} factory for the standalone CLI and daemon. */
public final class DataSetFactory {

    private DataSetFactory() {}

    public static DataSet create(BatchConfig config) {
        String url = config.getDbUrl();
        DataSet db = new DataSet(resolveDbType(url))
                .jdbcUrl(url)
                .user(config.getDbUsername())
                .pass(config.getDbPassword())
                .maxPoolSize(Math.max(2, config.getDbPoolSize()))
                .minIdle(1)
                .poolName("devhub-batch-core");
        return db;
    }

    /** Infers the FlowSQL database type from the JDBC URL (driver + init SQL depend on it). */
    static DBType resolveDbType(String url) {
        if (url == null) return DBType.MYSQL;
        String u = url.toLowerCase();
        if (u.startsWith("jdbc:h2:")) return DBType.H2;
        if (u.startsWith("jdbc:mariadb:")) return DBType.MARIADB;
        if (u.startsWith("jdbc:postgresql:") || u.startsWith("jdbc:postgres:")) return DBType.POSTGRESQL;
        return DBType.MYSQL;
    }
}
