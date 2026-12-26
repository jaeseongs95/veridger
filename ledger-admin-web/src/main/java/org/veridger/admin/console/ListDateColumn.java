// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.read.DateRange.Column;

/** Closed set of date filter and sort columns accepted on admin console list screens. */
@RequiredArgsConstructor
public enum ListDateColumn {
    CREATED("created"),
    UPDATED("updated");

    private static final List<String> HISTORY_ALLOWED = List.of(CREATED.wireValue);
    private static final List<String> STANDARD_ALLOWED = List.of(CREATED.wireValue, UPDATED.wireValue);

    /** Query parameter token. */
    @Getter
    private final String wireValue;

    /** Allowed wire values for either the history screen or a standard list screen. */
    public static List<String> allowedWireValues(boolean history) {
        return history ? HISTORY_ALLOWED : STANDARD_ALLOWED;
    }

    /** Resolves a query token without string switch bytecode. */
    public static Optional<ListDateColumn> fromWireValue(@Nullable String value) {
        if (value == null) {
            return Optional.empty();
        }
        for (ListDateColumn column : values()) {
            if (Objects.equals(column.wireValue, value)) {
                return Optional.of(column);
            }
        }
        return Optional.empty();
    }

    /** Maps this UI column token to the application {@link Column} for history or standard lists. */
    public Optional<Column> toDateRangeColumn(boolean history) {
        return switch (this) {
            case CREATED -> Optional.of(history ? Column.OCCURRED : Column.CREATED);
            case UPDATED -> history ? Optional.empty() : Optional.of(Column.UPDATED);
        };
    }
}
