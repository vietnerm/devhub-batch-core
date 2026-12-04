package com.devhub.batch.api.service;

import com.devhub.batch.api.dao.StatsDao;
import com.devhub.batch.api.dto.MonitorDtos.TimelinePoint;
import com.devhub.batch.core.support.Times;
import org.junit.jupiter.api.Test;
import vn.io.devhub.flowsql.DataSet;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PR #12 review verification (F-09/F-15): hai đường bucket giờ của timeline —
 * SQL aggregation (MySQL prod) và phân nhóm Java (H2 demo) — phải cho cùng
 * kết quả, và nhãn bucket phải mang ngày để window 72h không cộng đè.
 */
class StatsServiceTest {

    private static final DateTimeFormatter LABEL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:00");

    /** Fake StatsDao: chọn đường SQL/H2, trả dữ liệu canned — không cần DB. */
    static class FakeStatsDao extends StatsDao {
        boolean sqlPath;
        List<Map<String, Object>> bucketRows = List.of();
        List<Object[]> rawRows = List.of();

        FakeStatsDao() {
            // db/mapper không được đụng tới vì mọi method truy vấn đều bị override.
            super(null, null);
        }

        @Override public boolean supportsSqlHourBuckets() { return sqlPath; }
        @Override public List<Map<String, Object>> executionHourBucketsSince(LocalDateTime since) { return bucketRows; }
        @Override public List<Object[]> executionRowsSince(LocalDateTime since) { return rawRows; }
    }

    @Test
    void sqlPathBucketsMatchJavaPathBuckets() {
        int window = 48;
        // Mốc "hiện tại" cố định truyền vào service (overload timeline(hours,
        // now)) — manus round 2: chạy sát ranh giờ XX:00, clock tick giữa lúc
        // test tính label và lúc service đọc Times.nowUtc() nội bộ từng làm
        // test flaky. Giờ đây cả setup lẫn service dùng chung một mốc.
        LocalDateTime now = Times.nowUtc();
        LocalDateTime since = now.truncatedTo(ChronoUnit.HOURS).minusHours(window - 1L);
        String l0 = LABEL.format(since);
        String l1 = LABEL.format(since.plusHours(1));

        FakeStatsDao sqlDao = new FakeStatsDao();
        sqlDao.sqlPath = true;
        sqlDao.bucketRows = List.of(
                Map.of("BUCKET", l0, "STATUS", "SUCCESS", "C", 5L),
                Map.of("BUCKET", l0, "STATUS", "FAILED", "C", 2L),
                Map.of("BUCKET", l1, "STATUS", "TIMEOUT", "C", 1L));
        List<TimelinePoint> sqlPoints = new StatsService(null, sqlDao, null, null).timeline(window, now);

        FakeStatsDao javaDao = new FakeStatsDao();
        javaDao.rawRows = List.of(
                new Object[]{since, "SUCCESS"}, new Object[]{since, "SUCCESS"},
                new Object[]{since, "SUCCESS"}, new Object[]{since, "SUCCESS"},
                new Object[]{since, "SUCCESS"},
                new Object[]{since, "FAILED"}, new Object[]{since, "FAILED"},
                new Object[]{since.plusHours(1), "TIMEOUT"});
        List<TimelinePoint> javaPoints = new StatsService(null, javaDao, null, null).timeline(window, now);

        // Hai đường phải cho cùng bucket (đây là "compare MySQL vs Java fallback").
        assertEquals(javaPoints, sqlPoints);
        TimelinePoint p0 = sqlPoints.get(0);
        assertEquals(5, p0.success());
        assertEquals(2, p0.failed());
        assertEquals(0, p0.timeout());
        assertEquals(7, p0.total());
        assertEquals(1, sqlPoints.get(1).total());
        assertEquals(window, sqlPoints.size());
    }

    @Test
    void labelsCarryDateSoWideWindowsStayUnique() {
        FakeStatsDao dao = new FakeStatsDao();
        List<TimelinePoint> points = new StatsService(null, dao, null, null).timeline(72, Times.nowUtc());
        assertEquals(72, points.size());
        // F-15: 72 nhãn phải đôi một khác nhau (nhãn HH:00 thuần chỉ có 24 giá trị).
        assertEquals(72, points.stream().map(TimelinePoint::hour).distinct().count());
        assertTrue(points.get(0).hour().matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:00"));
    }
}
