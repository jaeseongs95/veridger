// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.math.BigDecimal;
import java.math.BigInteger;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/** How many rows a page of a list tool holds at most: 1 or more, default 50. A number above {@link #MAX} asks for every row. */
public record MaxRows(int value) {

    public static final MaxRows DEFAULT = new MaxRows(50);
    /** The largest number that leaves room for the one row more that tells whether others follow. */
    public static final int MAX = Integer.MAX_VALUE - 1;
    private static final BigInteger BIG_MAX = BigInteger.valueOf(MAX);

    public MaxRows {
        if (value < 1) {
            throw ValidationException.invalid("max_rows", ValidationReason.MUST_BE_POSITIVE);
        }
        value = Math.min(value, MAX);
    }

    /** {@code null} gives the default; numbers that are not whole or not positive are refused. */
    public static MaxRows of(@Nullable Number raw) {
        if (raw == null) {
            return DEFAULT;
        }
        return switch (raw) {
            case Byte _, Short _, Integer _, Long _ -> new MaxRows(Math.clamp(raw.longValue(), 0, MAX));
            case BigInteger bi -> fromBigInteger(bi);
            case BigDecimal bd -> fromBigDecimal(bd);
            case Double _, Float _ -> fromFloating(raw.doubleValue());
            default -> throw notAnInteger();
        };
    }

    private static MaxRows fromBigInteger(BigInteger value) {
        return new MaxRows(value.max(BigInteger.ZERO).min(BIG_MAX).intValueExact());
    }

    private static MaxRows fromBigDecimal(BigDecimal value) {
        if (value.stripTrailingZeros().scale() > 0) {
            throw notAnInteger();
        }
        // a number with a large exponent is not written out: only its size against the bounds counts
        if (value.signum() <= 0) {
            return new MaxRows(0);
        }
        return new MaxRows(value.min(BigDecimal.valueOf(MAX)).intValueExact());
    }

    private static MaxRows fromFloating(double value) {
        if (!Double.isFinite(value) || value != Math.rint(value)) {
            throw notAnInteger();
        }
        return new MaxRows((int) Math.clamp(value, 0, MAX));
    }

    private static ValidationException notAnInteger() {
        return ValidationException.invalid("max_rows", ValidationReason.NOT_AN_INTEGER);
    }
}
