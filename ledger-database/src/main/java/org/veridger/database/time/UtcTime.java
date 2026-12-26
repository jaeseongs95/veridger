// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.time;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The single place that maps between {@link Instant} and a TIMESTAMP (without time zone) column that holds UTC.
 * It uses JDBC 4.2 {@link LocalDateTime}, which carries no zone, so neither the JVM default zone nor the database
 * session zone takes part in the conversion. Values are cut to microseconds, the precision of the columns, so a
 * value read back equals the value written.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class UtcTime {

    public static @Nullable LocalDateTime toDb(@Nullable Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    public static @Nullable Instant fromDb(@Nullable LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    public static @Nullable Instant read(ResultSet rs, String column) throws SQLException {
        return fromDb(rs.getObject(column, LocalDateTime.class));
    }

    /** The time in a column that is NOT NULL. */
    public static Instant readPresent(ResultSet rs, String column) throws SQLException {
        return Objects.requireNonNull(read(rs, column), column);
    }
}
