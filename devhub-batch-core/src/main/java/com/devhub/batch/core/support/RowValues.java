package com.devhub.batch.core.support;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * Converts raw JDBC values from FlowSQL row maps ({@code Map<String,Object>})
 * into the {@link LocalDateTime} wall-clock type the scheduler models use.
 *
 * Different drivers hand back different object types for DATETIME/TIMESTAMP
 * columns (MySQL Connector/J returns {@link LocalDateTime}, H2 returns
 * {@link Timestamp}), so every mapper goes through this helper instead of
 * casting blindly.
 */
public final class RowValues {

    private RowValues() {}

    /** Driver-agnostic DATETIME value -> LocalDateTime (null-safe). */
    public static LocalDateTime asLocalDateTime(Object value) {
        if (value == null) return null;
        if (value instanceof LocalDateTime dt) return dt;
        if (value instanceof Timestamp ts) return ts.toLocalDateTime();
        if (value instanceof OffsetDateTime odt) return odt.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
        if (value instanceof java.util.Date d) return new Timestamp(d.getTime()).toLocalDateTime();
        if (value instanceof String s && !s.isBlank()) return LocalDateTime.parse(s.trim().replace(' ', 'T'));
        return null;
    }
}
