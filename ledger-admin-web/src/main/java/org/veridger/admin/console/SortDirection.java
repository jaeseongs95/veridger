// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/** Closed set of sort directions accepted on admin console list screens. */
@RequiredArgsConstructor
@Getter
public enum SortDirection {
    ASC("asc", "ascending", "↑"),
    DESC("desc", "descending", "↓");

    private static final List<String> WIRE_VALUES = Arrays.stream(values()).map(SortDirection::wireValue).toList();

    /** Query parameter token. */
    private final String wireValue;
    /** ARIA {@code aria-sort} attribute value. */
    private final String ariaSort;
    /** Visual direction arrow rendered in table headers. */
    private final String arrow;

    /** Immutable list of accepted query parameter values. */
    public static List<String> wireValues() {
        return WIRE_VALUES;
    }

    /** Resolves a query token without string switch bytecode. */
    public static Optional<SortDirection> fromWireValue(@Nullable String value) {
        if (value == null) {
            return Optional.empty();
        }
        for (SortDirection direction : values()) {
            if (Objects.equals(direction.wireValue, value)) {
                return Optional.of(direction);
            }
        }
        return Optional.empty();
    }
}
