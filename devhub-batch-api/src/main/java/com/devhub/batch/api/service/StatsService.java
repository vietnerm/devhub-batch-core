package com.devhub.batch.api.service;

import com.devhub.batch.api.dao.LogQueryDao;
import com.devhub.batch.api.dao.StatsDao;
import com.devhub.batch.api.dao.TaskQueryDao;
import com.devhub.batch.api.dao.WorkerQueryDao;
import com.devhub.batch.api.dto.MonitorDtos.FailureTop;
import com.devhub.batch.api.dto.MonitorDtos.StatsSummary;
import com.devhub.batch.api.dto.MonitorDtos.TimelinePoint;
import org.springframework.stereotype.Service;

import com.devhub.batch.core.support.Times;
import vn.io.devhub.flowsql.Rows;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Dashboard KPI aggregation. MySQL prod: bucket giờ tính trong SQL (F-09);
 *  H2 demo: giữ đường phân nhóm Java để giữ tính tương thích. */
@Service
public class StatsService {

    // F-15: nhãn bucket phải mang ngày — nhãn HH:00 thuần trùng nhau khi
    // window > 24h và làm số liệu các ngày sau cộng đè vào ngày trước.
    private static final DateTimeFormatter TIMESTAMP_LABEL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:00");

    private final TaskQueryDao tasks;
    private final StatsDao stats;
    private final WorkerQueryDao workers;
    private final LogQueryDao logs;

    public StatsService(TaskQueryDao tasks, StatsDao stats, WorkerQueryDao workers, LogQueryDao logs) {
        this.tasks = tasks;
        this.stats = stats;
        this.workers = workers;
        this.logs = logs;
    }

    public StatsSummary summary() {
        LocalDateTime since = Times.nowUtc().minusHours(24);

        Map<String, Long> tasksByStatus = tasks.countByStatus();
        Map<String, Long> workersByStatus = stats.workersByStatus();
        Map<String, Long> executions = stats.executionsByStatus(since);

        long runningNow = tasksByStatus.getOrDefault("RUNNING", 0L);
        long workersOnline = workersByStatus.getOrDefault("ONLINE", 0L);
        long success = executions.getOrDefault("SUCCESS", 0L);
        long failed = executions.getOrDefault("FAILED", 0L);
        long timeout = executions.getOrDefault("TIMEOUT", 0L);
        long total = success + failed + timeout + executions.getOrDefault("COMPLETED", 0L);
        double successRate = success + failed + timeout > 0
                ? Math.round(1000.0 * success / (success + failed + timeout)) / 10.0
                : 100.0;
        long avgDuration = stats.avgDurationSince(since);
        List<FailureTop> topFailures = stats.topFailures(since, 5);

        return new StatsSummary(tasksByStatus, runningNow, workersByStatus, workersOnline,
                total, success, failed, timeout, successRate, avgDuration, topFailures);
    }

    public List<TimelinePoint> timeline(int hours) {
        return timeline(hours, Times.nowUtc());
    }

    /**
     * Overload cho test: mốc "hiện tại" truyền vào tường minh — test không còn
     * phụ thuộc ranh giờ (manus review round 2: StatsServiceTest chạy sát
     * XX:00 có thể flaky vì clock tick giữa lúc test tính since/label và lúc
     * service đọc lại đồng hồ nội bộ). Production dùng {@link #timeline(int)}.
     */
    List<TimelinePoint> timeline(int hours, LocalDateTime nowUtc) {
        int window = Math.max(1, Math.min(72, hours));
        LocalDateTime since = nowUtc.truncatedTo(java.time.temporal.ChronoUnit.HOURS)
                .minusHours(window - 1L);

        // Hour buckets: label -> mutable counters.
        Map<String, long[]> buckets = new LinkedHashMap<>();
        LocalDateTime cursor = since;
        for (int i = 0; i < window; i++) {
            buckets.put(TIMESTAMP_LABEL.format(cursor), new long[4]); // success, failed, timeout, total
            cursor = cursor.plusHours(1);
        }

        if (stats.supportsSqlHourBuckets()) {
            // F-09: aggregation chạy trong MySQL, chỉ ~window×4 dòng quay về Java.
            for (Map<String, Object> row : stats.executionHourBucketsSince(since)) {
                long[] bucket = buckets.get(Rows.str(row, "BUCKET"));
                if (bucket == null) continue;
                int slot = slotOf(Rows.str(row, "STATUS"));
                long count = Rows.getLong(row, "C", 0);
                if (slot >= 0) bucket[slot] += count;
                bucket[3] += count;
            }
        } else {
            // H2 demo: buckets built in Java (bảng nhỏ, giữ tính tương thích).
            for (Object[] row : stats.executionRowsSince(since)) {
                LocalDateTime executedAt = (LocalDateTime) row[0];
                String status = (String) row[1];
                long[] bucket = buckets.get(TIMESTAMP_LABEL.format(executedAt));
                if (bucket == null) continue;
                int slot = slotOf(status);
                if (slot >= 0) bucket[slot]++;
                bucket[3]++;
            }
        }

        List<TimelinePoint> points = new ArrayList<>();
        buckets.forEach((label, b) -> points.add(new TimelinePoint(label, b[0], b[1], b[2], b[3])));
        return points;
    }

    private static int slotOf(String status) {
        return switch (status) {
            case "SUCCESS", "COMPLETED" -> 0;
            case "FAILED" -> 1;
            case "TIMEOUT" -> 2;
            default -> -1;
        };
    }

    public com.devhub.batch.api.dto.MonitorDtos.LogDto latestFailure() {
        List<com.devhub.batch.api.dto.MonitorDtos.LogDto> failures = logs.recentFailures(1);
        return failures.isEmpty() ? null : failures.get(0);
    }
}
