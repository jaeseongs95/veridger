// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Closed set of sort directions accepted on admin console list screens. */
public enum SortDirection {
    ASC("asc", "ascending", "↑"),
    DESC("desc", "descending", "↓");

    private static final List<String> WIRE_VALUES = Arrays.stream(values()).map(SortDirection::wireValue).toList();

    private final String wireValue;
    private final String ariaSort;
    private final String arrow;

    SortDirection(String wireValue, String ariaSort, String arrow) {
        this.wireValue = wireValue;
        this.ariaSort = ariaSort;
        this.arrow = arrow;
    }

    /** Query parameter token. */
    public String wireValue() {
        return wireValue;
    }

    /** ARIA {@code aria-sort} attribute value. */
    public String ariaSort() {
        return ariaSort;
    }

    /** Visual direction arrow rendered in table headers. */
    public String arrow() {
        return arrow;
    }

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
