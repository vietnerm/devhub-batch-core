package com.devhub.batch.api.dao;

import com.devhub.batch.api.dao.map.MonitorRowMapper;
import com.devhub.batch.api.dto.MonitorDtos.WorkerDto;
import org.springframework.stereotype.Repository;
import vn.io.devhub.flowsql.DataSet;

import java.util.List;

/** Read model over SYS_SCHEDULER_WORKERS (worker registry, heartbeat-based). */
@Repository
public class WorkerQueryDao {

    private final DataSet db;
    private final MonitorRowMapper monitorMapper;

    public WorkerQueryDao(DataSet db, MonitorRowMapper monitorMapper) {
        this.db = db;
        this.monitorMapper = monitorMapper;
    }

    public List<WorkerDto> listAll() {
        String sql = """
                SELECT WORKER_ID, OWNER_ID, OWNER_NAME, MACHINE_NAME, HOSTNAME, PRIVATE_IP, PUBLIC_IP,
                       OS_NAME, OS_ARCH, JAVA_VERSION, APP_VERSION, ENVIRONMENT, LOCATION, STATUS,
                       CURRENT_TASK_ID, CURRENT_TASK_NAME, STARTED_AT, LAST_HEARTBEAT_AT, LAST_ERROR
                FROM SYS_SCHEDULER_WORKERS
                ORDER BY CASE STATUS WHEN 'ONLINE' THEN 0 WHEN 'STALE' THEN 1 ELSE 2 END,
                         LAST_HEARTBEAT_AT DESC
                """;
        return monitorMapper.workerFromRows(db.query(sql));
    }
}
