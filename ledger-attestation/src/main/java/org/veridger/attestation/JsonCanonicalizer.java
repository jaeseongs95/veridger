// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The canonical text of a JSON value, the JSON Canonicalization Scheme (JCS) of RFC 8785
 * (<a href="https://www.rfc-editor.org/rfc/rfc8785">RFC 8785</a>): no insignificant white space, the members of an object sorted by the
 * UTF-16 code units of their names (section 3.2.3), strings with the minimal escapes of section 3.2.2.2, and numbers
 * as the text of the IEEE 754 double that ECMAScript's {@code Number.prototype.toString} gives (section 3.2.2.3, the
 * algorithm of ECMA-262 "Number::toString"). The text is UTF-8 when it is written out, as the RFC asks.
 *
 * <p><b>Why this is self-built</b> (principle 2.1): the JDK has no JSON canonicaliser, and Jackson (which has none
 * either) is not a dependency of this module, which is JDK only so that the client hook and the server share the very
 * same class. The ECMAScript number text is derived from the shortest decimal digits that read back as the same double
 * via {@link Double#toString(double)} (JDK Schubfach) and formatted with the five ECMA-262 layouts required by RFC 8785
 * section 3.2.2.3.
 *
 * <p>What the RFC makes an error is an error here, and, for integers, what the digest could not tell apart:
 * <ul>
 * <li>A decimal number ({@link Double}, {@link Float}, {@link java.math.BigDecimal}, the form a JSON number with a
 *     fraction or an exponent has) is canonicalized by its IEEE 754 double. The RFC says so (section 3.1 "JSON number
 *     data MUST be expressible as IEEE 754 double-precision values", section 3.2.2.3). So {@code 0.10} (whose decimal
 *     value is not exactly the double {@code 0.1}) and {@code 0.1} are one value. That is not ambiguous for the server,
 *     because a JSON number with a fraction or exponent reaches it as a double as well. The sender passes the original
 *     text on unchanged.</li>
 * <li>An integer ({@link Byte}, {@link Short}, {@link Integer}, {@link Long}, {@link java.math.BigInteger}, the form a
 *     JSON number without fraction and exponent has) must lie in [-(2**53)+1, (2**53)-1], the range in which every
 *     integer is exactly a double. Outside it the double of {@code 9007199254740993} is {@code 9007199254740992}, so two
 *     different integers would have one canonical form and one digest, while the server binds each of them as its own
 *     exact {@code long}: a signature for one would then be valid for the other. RFC 7493 (I-JSON) section 2.2 says "An
 *     I-JSON sender cannot expect a receiver to treat an integer whose absolute value is greater than 9007199254740991
 *     (i.e., that is outside the range [-(2**53)+1, (2**53)-1]) as an exact value" and recommends strings for such
 *     numbers (<a href="https://www.rfc-editor.org/rfc/rfc7493#section-2.2">RFC 7493 section 2.2</a>); RFC 8785 section 3.1 asks the same of its input
 *     (<a href="https://www.rfc-editor.org/rfc/rfc8785#section-3.1">RFC 8785 section 3.1</a>). Such an integer is an {@link IllegalArgumentException}
 *     here: the hook does not sign it and the server does not verify it.</li>
 * <li>NaN and Infinity (a value that overflows a double, such as {@code 1e999}) "MUST cause a compliant JCS
 *     implementation to terminate with an appropriate error" (section 3.2.2.3).</li>
 * </ul>
 * A string with an unpaired surrogate is invalid Unicode and likewise "MUST cause a compliant JCS implementation to
 * terminate with an appropriate error" (the note of section 3.2.2.2).
 *
 * <p>The value is a Java model of JSON: {@code null}, {@link Boolean}, {@link String}, a {@link Number} of the types
 * above (read as a double once it is in range, so {@code 1}, {@code 1.0} and {@code 1e0} are the same value, as in JSON
 * of the RFC), {@link List} and {@link Map} with {@link String} keys. Anything else (also any other {@link Number}
 * type), a non-finite number, an integer outside the range above and a string that holds an unpaired surrogate (it has
 * no UTF-8 form) is an {@link IllegalArgumentException}: the caller built something that is not canonical JSON.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class JsonCanonicalizer {

    private static final int ES_MAX_INTEGER_DIGITS = 21;
    private static final int ES_MIN_FRACTION_EXPONENT = -6;
    private static final MathContext ONE_DIGIT = new MathContext(1, RoundingMode.HALF_EVEN);
    /** The largest integer below which every integer is exactly a double: 2**53 - 1 (ECMAScript Number.MAX_SAFE_INTEGER). */
    private static final long MAX_SAFE_INTEGER = (1L << 53) - 1;
    /** Deeper values are refused: the canonical form is built recursively, and real tool arguments are shallow. */
    private static final int MAX_DEPTH = 256;

    /**
     * The canonical text of the value.
     *
     * @throws IllegalArgumentException if the value is not JSON as described in the class comment
     */
    public static String canonicalize(@Nullable Object value) {
        StringBuilder out = new StringBuilder();
        write(out, value, 0, false);
        return out.toString();
    }

    /**
     * Single-pass canonicalization for {@link ArgumentsDigest}: omits its attestation member at depth 0 and skips
     * any object member whose value is {@code null} at every depth, avoiding intermediate Map/List tree clones.
     */
    static String canonicalizeArguments(Map<?, ?> arguments) {
        StringBuilder out = new StringBuilder(128);
        object(out, arguments, 0, true, ArgumentsDigest.ATTESTATION_MEMBER);
        return out.toString();
    }

    private static void write(StringBuilder out, @Nullable Object value, int depth, boolean omitNullMembers) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("JSON value nested deeper than " + MAX_DEPTH);
        }
        switch (value) {
            case null -> out.append("null");
            case Boolean bool -> out.append(bool.booleanValue());
            case String text -> string(out, text);
            case Number number -> out.append(number(number));
            case Map<?, ?> map -> object(out, map, depth, omitNullMembers, null);
            case List<?> list -> array(out, list, depth, omitNullMembers);
            default -> throw new IllegalArgumentException("not a JSON value: " + value.getClass().getName());
        }
    }

    private static void object(StringBuilder out, Map<?, ?> map, int depth, boolean omitNullMembers,
            @Nullable String excludedTopLevelKey) {
        List<String> names = new ArrayList<>(map.size());
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            Object key = entry.getKey();
            if (depth == 0 && excludedTopLevelKey != null && Objects.equals(excludedTopLevelKey, key)) {
                continue;
            }
            if (omitNullMembers && entry.getValue() == null) {
                continue;
            }
            if (!(key instanceof String name)) {
                throw new IllegalArgumentException("a JSON object member name must be a String");
            }
            names.add(name);
        }
        // String.compareTo orders by UTF-16 code units, which is exactly the order RFC 8785 section 3.2.3 asks for
        names.sort(null);
        out.append('{');
        boolean first = true;
        for (String name : names) {
            if (!first) {
                out.append(',');
            }
            first = false;
            string(out, name);
            out.append(':');
            write(out, map.get(name), depth + 1, omitNullMembers);
        }
        out.append('}');
    }

    private static void array(StringBuilder out, List<?> list, int depth, boolean omitNullMembers) {
        out.append('[');
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            write(out, list.get(i), depth + 1, omitNullMembers);
        }
        out.append(']');
    }

    /** RFC 8785 section 3.2.2.2: only {@code "} {@code \} and the control characters are escaped. */
    private static void string(StringBuilder out, String text) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\t' -> out.append("\\t");
                case '\n' -> out.append("\\n");
                case '\f' -> out.append("\\f");
                case '\r' -> out.append("\\r");
                default -> {
                    if (c < 0x20) {
                        out.append("\\u00").append(Character.forDigit(c >> 4, 16)).append(Character.forDigit(c & 0xf, 16));
                    } else if (Character.isHighSurrogate(c)) {
                        if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1))) {
                            throw new IllegalArgumentException("a string with an unpaired surrogate has no UTF-8 form");
                        }
                        out.append(c).append(text.charAt(++i));
                    } else if (Character.isLowSurrogate(c)) {
                        throw new IllegalArgumentException("a string with an unpaired surrogate has no UTF-8 form");
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    /** RFC 8785 section 3.2.2.3 and ECMA-262 Number::toString: k digits, the decimal exponent n, five layouts. */
    static String number(Number number) {
        // Fast path for exact safe integers (all values in [-(2^53)+1, (2^53)-1] have <= 16 decimal digits, well below
        // ES_MAX_INTEGER_DIGITS = 21, so ECMA-262 Number::toString is identical to base-10 integer formatting).
        if (number instanceof Byte || number instanceof Short || number instanceof Integer) {
            return Integer.toString(number.intValue());
        }
        if (number instanceof Long l) {
            long v = l;
            if (v < -MAX_SAFE_INTEGER || v > MAX_SAFE_INTEGER) {
                throw outOfRange();
            }
            return Long.toString(v);
        }
        if (number instanceof BigInteger bi) {
            if (bi.abs().compareTo(BigInteger.valueOf(MAX_SAFE_INTEGER)) > 0) {
                throw outOfRange();
            }
            return Long.toString(bi.longValueExact());
        }
        double value = doubleOf(number);
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            throw new IllegalArgumentException("a JSON number must be finite");
        }
        if (value == 0) {
            return "0";
        }
        boolean negative = value < 0;
        double magnitude = Math.abs(value);
        BigDecimal shortest = shortestDigits(magnitude);
        String digits = shortest.unscaledValue().toString();
        int k = digits.length();
        int n = k - shortest.scale();
        StringBuilder out = new StringBuilder();
        if (negative) {
            out.append('-');
        }
        if (k <= n && n <= ES_MAX_INTEGER_DIGITS) {
            out.append(digits).repeat("0", n - k);
        } else if (0 < n && n <= ES_MAX_INTEGER_DIGITS) {
            out.append(digits, 0, n).append('.').append(digits, n, k);
        } else if (ES_MIN_FRACTION_EXPONENT < n && n <= 0) {
            out.append("0.").repeat("0", -n).append(digits);
        } else {
            int exponent = n - 1;
            out.append(digits.charAt(0));
            if (k > 1) {
                out.append('.').append(digits, 1, k);
            }
            out.append('e').append(exponent < 0 ? '-' : '+').append(Math.abs(exponent));
        }
        return out.toString();
    }

    /** The double that stands for a decimal JSON number ({@link Double}, {@link Float}, or {@link BigDecimal}). */
    private static double doubleOf(Number number) {
        return switch (number) {
            case Double decimal -> decimal;
            case Float decimal -> decimal.doubleValue();
            case BigDecimal decimal -> decimal.doubleValue();
            default -> throw new IllegalArgumentException("not a JSON number type: " + number.getClass().getName());
        };
    }

    private static IllegalArgumentException outOfRange() {
        return new IllegalArgumentException("an integer outside [-(2**53)+1, (2**53)-1] has no exact canonical form "
                + "(RFC 7493 section 2.2); send it as a string");
    }

    /**
     * The decimal with the fewest significant digits (trailing zeros stripped) that converts back to the double.
     * Uses JDK {@link Double#toString(double)} (shortest round-trip Schubfach) and collapses the few tiny subnormals
     * where {@code Double.toString} prints two digits in scientific notation even though a one-digit decimal converts
     * back to the same double as required by ECMA-262 / RFC 8785.
     */
    private static BigDecimal shortestDigits(double magnitude) {
        BigDecimal decimal = new BigDecimal(Double.toString(magnitude)).stripTrailingZeros();
        if (decimal.precision() == 2) {
            BigDecimal oneDigit = decimal.round(ONE_DIGIT);
            if (oneDigit.doubleValue() == magnitude) {
                return oneDigit.stripTrailingZeros();
            }
        }
        return decimal;
    }
}
