// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.math.BigDecimal;
import java.math.BigInteger;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/** Row limit of a list tool: 1..1000, default 50. */
public record MaxRows(int value) {

    public static final MaxRows DEFAULT = new MaxRows(50);
    public static final int MIN = 1;
    public static final int MAX = 1000;
    private static final BigInteger BIG_MIN = BigInteger.valueOf(MIN);
    private static final BigInteger BIG_MAX = BigInteger.valueOf(MAX);
    private static final BigDecimal DECIMAL_MIN = BigDecimal.valueOf(MIN);
    private static final BigDecimal DECIMAL_MAX = BigDecimal.valueOf(MAX);

    public MaxRows {
        if (value < MIN || value > MAX) {
            throw ValidationException.invalid("max_rows", ValidationReason.OUT_OF_RANGE, String.valueOf(MIN), String.valueOf(MAX));
        }
    }

    /** {@code null} gives the default; non-integral, non-finite, or out-of-range numbers are rejected without truncation. */
    public static MaxRows of(@Nullable Number raw) {
        if (raw == null) {
            return DEFAULT;
        }
        return switch (raw) {
            case Byte _, Short _, Integer _, Long _ -> fromWhole(raw.longValue());
            case BigInteger bi -> fromBigInteger(bi);
            case BigDecimal bd -> fromBigDecimal(bd);
            case Double _, Float _ -> fromFloating(raw.doubleValue());
            default -> throw notAnInteger();
        };
    }

    private static MaxRows fromWhole(long whole) {
        if (whole < MIN || whole > MAX) {
            throw outOfRange();
        }
        return new MaxRows((int) whole);
    }

    private static MaxRows fromBigInteger(BigInteger value) {
        if (value.compareTo(BIG_MIN) < 0 || value.compareTo(BIG_MAX) > 0) {
            throw outOfRange();
        }
        return new MaxRows(value.intValueExact());
    }

    private static MaxRows fromBigDecimal(BigDecimal value) {
        if (value.stripTrailingZeros().scale() > 0) {
            throw notAnInteger();
        }
        if (value.compareTo(DECIMAL_MIN) < 0 || value.compareTo(DECIMAL_MAX) > 0) {
            throw outOfRange();
        }
        return new MaxRows(value.intValueExact());
    }

    private static MaxRows fromFloating(double value) {
        if (!Double.isFinite(value) || value != Math.rint(value)) {
            throw notAnInteger();
        }
        if (value < MIN || value > MAX) {
            throw outOfRange();
        }
        return new MaxRows((int) value);
    }

    private static ValidationException notAnInteger() {
        return ValidationException.invalid("max_rows", ValidationReason.NOT_AN_INTEGER);
    }

    private static ValidationException outOfRange() {
        return ValidationException.invalid("max_rows", ValidationReason.OUT_OF_RANGE, String.valueOf(MIN), String.valueOf(MAX));
    }
}
