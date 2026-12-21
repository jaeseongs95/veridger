// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Closed set of lifetime units accepted by the admin session policy screen and service. */
public enum AdminSessionTtlUnit {
    MINUTES("minutes", 1),
    HOURS("hours", 60),
    DAYS("days", 1440);

    private static final List<String> WIRE_VALUES = Arrays.stream(values()).map(AdminSessionTtlUnit::wireValue).toList();

    private final String wireValue;
    private final int minutes;

    AdminSessionTtlUnit(String wireValue, int minutes) {
        this.wireValue = wireValue;
        this.minutes = minutes;
    }

    /** Form and API wire token. */
    public String wireValue() {
        return wireValue;
    }

    /** Number of minutes per one unit. */
    public int minutes() {
        return minutes;
    }

    /** Immutable wire values of all supported units in declaration order. */
    public static List<String> wireValues() {
        return WIRE_VALUES;
    }

    /** Resolves a trimmed, case-insensitive unit token without string switch bytecode. */
    public static Optional<AdminSessionTtlUnit> fromWireValue(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        String normalized = value.strip().toLowerCase(Locale.ROOT);
        for (AdminSessionTtlUnit unit : values()) {
            if (Objects.equals(unit.wireValue, normalized)) {
                return Optional.of(unit);
            }
        }
        return Optional.empty();
    }

    /** Largest unit that evenly divides {@code ttlMinutes}. */
    public static AdminSessionTtlUnit displayUnitFor(int ttlMinutes) {
        if (ttlMinutes % DAYS.minutes == 0) {
            return DAYS;
        }
        if (ttlMinutes % HOURS.minutes == 0) {
            return HOURS;
        }
        return MINUTES;
    }
}
