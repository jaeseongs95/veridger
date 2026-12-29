// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.format.annotation.DateTimeFormat;
import org.veridger.application.read.DateRange;
import org.veridger.application.read.DateRange.Column;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/** Calendar dates in the browser's time zone, and the sort links for a paged table. */
public record ListDateFilter(@Nullable String dateField,
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) @Nullable LocalDate dateFrom,
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) @Nullable LocalDate dateTo, @Nullable String dateZone,
        @Nullable String sort, @Nullable String direction) {

    /** The dates of a filter: the years that ISO 8601 writes with four digits, as the date input of a browser does. */
    private static final LocalDate FIRST_DAY = LocalDate.of(1, 1, 1);
    private static final LocalDate LAST_DAY = LocalDate.of(9999, 12, 31);

    public record SortLink(String href, @Nullable String ariaSort, String arrow) {
    }

    /** The same filter, with the newest rows first when the address names no order. */
    ListDateFilter newestFirst() {
        return sort == null
                ? new ListDateFilter(dateField, dateFrom, dateTo, dateZone, ListDateColumn.CREATED.wireValue(), SortDirection.DESC.wireValue())
                : this;
    }

    public boolean hasRange() {
        return dateFrom != null || dateTo != null;
    }

    DateRange query(boolean history) {
        requireWithin("dateFrom", dateFrom, FIRST_DAY);
        requireWithin("dateTo", dateTo, dateFrom == null ? FIRST_DAY : dateFrom);
        Column rangeField = hasRange()
                ? dateColumn(dateField == null ? ListDateColumn.CREATED.wireValue() : dateField, history, "dateField")
                : null;
        Column sortField = sort == null ? null : dateColumn(sort, history, "sort");
        SortDirection parsedDirection = direction == null ? null
                : SortDirection.fromWireValue(direction).orElseThrow(() -> ValidationException.invalid("direction",
                        ValidationReason.UNKNOWN_VALUE, SortDirection.wireValues(), direction));
        ZoneId zone = hasRange() ? zone() : ZoneOffset.UTC;
        return new DateRange(rangeField, dateFrom == null ? null : dateFrom.atStartOfDay(zone).toInstant(),
                dateTo == null ? null : dateTo.plusDays(1).atStartOfDay(zone).toInstant(),
                sortField, sortField != null && parsedDirection == SortDirection.ASC);
    }

    void populate(Map<String, @Nullable Object> model, String path, Map<String, @Nullable String> filters, @Nullable Integer limit,
            @Nullable ListDateColumn defaultSort) {
        filters.put("dateField", dateField);
        filters.put("dateFrom", dateFrom == null ? null : dateFrom.toString());
        filters.put("dateTo", dateTo == null ? null : dateTo.toString());
        filters.put("dateZone", dateZone);
        filters.put("sort", sort);
        filters.put("direction", direction);
        ListDateColumn active = defaultSort;
        if (sort != null) {
            Optional<ListDateColumn> parsed = ListDateColumn.fromWireValue(sort);
            active = parsed.isPresent() ? parsed.orElseThrow() : null;
        }
        model.put("createdSort", sortLink(path, filters, limit, ListDateColumn.CREATED, active));
        if (!"/history".equals(path)) {
            model.put("updatedSort", sortLink(path, filters, limit, ListDateColumn.UPDATED, active));
        }
    }

    private SortLink sortLink(String path, Map<String, @Nullable String> filters, @Nullable Integer limit,
            ListDateColumn column, @Nullable ListDateColumn active) {
        boolean sorted = column == active;
        boolean ascending = sorted && sort != null
                && SortDirection.fromWireValue(direction).filter(d -> d == SortDirection.ASC).isPresent();
        SortDirection currentDirection = ascending ? SortDirection.ASC : SortDirection.DESC;
        SortDirection nextDirection = sorted && !ascending ? SortDirection.ASC : SortDirection.DESC;
        Map<String, @Nullable String> link = new LinkedHashMap<>(filters);
        link.put("sort", column.wireValue());
        link.put("direction", nextDirection.wireValue());
        return new SortLink(Paging.firstHref(path, link, limit),
                sorted ? currentDirection.ariaSort() : null,
                sorted ? currentDirection.arrow() : "↕");
    }

    private static void requireWithin(String parameter, @Nullable LocalDate date, LocalDate first) {
        if (date != null && (date.isBefore(first) || date.isAfter(LAST_DAY))) {
            throw ValidationException.invalid(parameter, ValidationReason.OUT_OF_RANGE, first.toString(), LAST_DAY.toString());
        }
    }

    private ZoneId zone() {
        try {
            return dateZone == null ? ZoneOffset.UTC : ZoneId.of(dateZone);
        } catch (DateTimeException invalid) {
            throw ValidationException.invalid("dateZone", ValidationReason.MUST_MATCH, ErrorPhrase.IANA_TIME_ZONE.text());
        }
    }

    private static Column dateColumn(String field, boolean history, String parameter) {
        return ListDateColumn.fromWireValue(field)
                .flatMap(column -> column.toDateRangeColumn(history))
                .orElseThrow(() -> ValidationException.invalid(parameter, ValidationReason.UNKNOWN_VALUE,
                        ListDateColumn.allowedWireValues(history), field));
    }
}
