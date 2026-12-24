// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.jdbc;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.springframework.core.convert.converter.Converter;
import org.springframework.data.convert.ReadingConverter;
import org.springframework.data.convert.WritingConverter;

/**
 * Every converter between Java values and columns, in one place. Times go through {@link UtcTime} only. Value
 * records are stored as their text; JSON documents are stored as their text in a long text column.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class LedgerConverters {

    static List<Object> all() {
        List<Object> converters = new ArrayList<>();
        converters.add(new InstantWriter());
        converters.add(new LocalDateTimeReader());
        converters.add(new TimestampReader());
        pair(converters, ProjectId.class, ProjectId::new, ProjectId::value);
        pair(converters, ProjectCode.class, ProjectCode::new, ProjectCode::value);
        pair(converters, IssueId.class, IssueId::new, IssueId::value);
        pair(converters, SpecId.class, SpecId::new, SpecId::value);
        pair(converters, TaskId.class, TaskId::new, TaskId::value);
        pair(converters, CriterionId.class, CriterionId::new, CriterionId::value);
        pair(converters, CodeValue.class, CodeValue::new, CodeValue::value);
        pair(converters, Sha256.class, Sha256::new, Sha256::hex);
        // the constructor, not parse: a stored key may be older than the rule on its characters
        pair(converters, OperationKey.class, OperationKey::new, OperationKey::toString);
        pair(converters, AuthorId.class, AuthorId::new, AuthorId::value);
        pair(converters, ActorId.class, ActorId::ofStored, ActorId::value);
        pair(converters, JsonDocument.class, JsonDocument::new, JsonDocument::text);
        return converters;
    }

    private static <T> void pair(List<Object> into, Class<T> type, Function<String, T> read, Function<T, String> write) {
        into.add(new StringValueReader<>(type, read));
        into.add(new StringValueWriter<>(type, write));
    }

    /** Instant to the zone-less UTC LocalDateTime, bound with JDBC 4.2 setObject. */
    @NullMarked
    @WritingConverter
    static final class InstantWriter implements Converter<Instant, LocalDateTime> {
        @Override
        public LocalDateTime convert(Instant source) {
            return Objects.requireNonNull(UtcTime.toDb(source));
        }
    }

    /** For drivers that return LocalDateTime from getObject. */
    @NullMarked
    @ReadingConverter
    static final class LocalDateTimeReader implements Converter<LocalDateTime, Instant> {
        @Override
        public Instant convert(LocalDateTime source) {
            return Objects.requireNonNull(UtcTime.fromDb(source));
        }
    }

    /**
     * For drivers that return java.sql.Timestamp from getObject. The driver built it from the stored wall clock in
     * the JVM (or session) zone, so toLocalDateTime() restores the stored wall clock; that is exact when both
     * zones are UTC, which the startup guard checks.
     */
    @NullMarked
    @ReadingConverter
    static final class TimestampReader implements Converter<Timestamp, Instant> {
        @Override
        public Instant convert(Timestamp source) {
            return Objects.requireNonNull(UtcTime.fromDb(source.toLocalDateTime()));
        }
    }
}
