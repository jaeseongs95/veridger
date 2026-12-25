// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The canonical JSON text of RFC 8785 (JCS) that the arguments digest is taken over: ATT-030 to ATT-032, ATT-054. */
@VeridgerKind("UNIT")
class JsonCanonicalizerTest {

    static Map<String, @Nullable Object> object(@Nullable Object... pairs) {
        Map<String, @Nullable Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            result.put(Objects.requireNonNull((String) pairs[i], "key"), pairs[i + 1]);
        }
        return result;
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1803")
    @DisplayName("ATT-030 the sample of RFC 8785 section 3.2.2 gives exactly the output of the RFC")
    void theSampleOfTheRfc() {
        Map<String, @Nullable Object> input = object(
                "numbers", List.of(333333333.33333329, 1E30, 4.50, 2e-3, 0.000000000000000000000000001),
                "string", "€$\u000f\nA'B\"\\\\\"/",
                "literals", Arrays.asList(null, true, false));

        assertThat(JsonCanonicalizer.canonicalize(input)).isEqualTo("{\"literals\":[null,true,false],"
                + "\"numbers\":[333333333.3333333,1e+30,4.5,0.002,1e-27],\"string\":\"€$\\u000f\\nA'B\\\"\\\\\\\\\\\"/\"}");
    }

    static Stream<Arguments> numbers() {
        return Stream.of(
                Arguments.of(0, "0"), Arguments.of(-0.0, "0"), Arguments.of(1, "1"), Arguments.of(1.0, "1"), Arguments.of(-1, "-1"),
                Arguments.of(4.50, "4.5"), Arguments.of(0.5, "0.5"), Arguments.of(2e-3, "0.002"), Arguments.of(0.1, "0.1"),
                Arguments.of(100, "100"), Arguments.of(12345.678, "12345.678"),
                Arguments.of(123456789012345680000d, "123456789012345680000"), Arguments.of(1e20, "100000000000000000000"),
                Arguments.of(1e21, "1e+21"), Arguments.of(1e23, "1e+23"), Arguments.of(1.5e300, "1.5e+300"),
                Arguments.of(1.7976931348623157e308, "1.7976931348623157e+308"),
                Arguments.of(1e-6, "0.000001"), Arguments.of(1.5e-6, "0.0000015"), Arguments.of(1e-7, "1e-7"),
                Arguments.of(-1.25e-10, "-1.25e-10"), Arguments.of(5e-324, "5e-324"),
                // the double 9007199254740992 is a decimal and keeps its text; the integers beyond 2**53 - 1 are refused below
                Arguments.of(9007199254740992d, "9007199254740992"), Arguments.of(9007199254740991L, "9007199254740991"),
                Arguments.of(-9007199254740991L, "-9007199254740991"));
    }

    @ParameterizedTest
    @MethodSource("numbers")
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1798")
    @DisplayName("ATT-031 a number is the ECMAScript text of its double (five layouts: integer, fraction, leading zeros, exponent), the "
            + "same for Integer, Long, Double, BigInteger and BigDecimal")
    void aNumberIsTheTextOfItsDouble(Number value, String expected) {
        assertThat(JsonCanonicalizer.canonicalize(value)).isEqualTo(expected);
        assertThat(JsonCanonicalizer.canonicalize(new BigDecimal(value.toString()))).isEqualTo(expected);
        assertThat(JsonCanonicalizer.canonicalize(value.doubleValue())).isEqualTo(expected);
        if (value.doubleValue() == Math.rint(value.doubleValue()) && Math.abs(value.doubleValue()) < 9e15) {
            assertThat(JsonCanonicalizer.canonicalize(BigInteger.valueOf(value.longValue()))).isEqualTo(expected);
            assertThat(JsonCanonicalizer.canonicalize(value.longValue())).isEqualTo(expected);
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1774")
    @DisplayName("ATT-054 the integer types (byte, short, int, long, BigInteger) and float keep their exact text; the smallest subnormal "
            + "and normal doubles have the shortest decimal")
    void eachNumberTypeKeepsItsText() {
        assertThat(JsonCanonicalizer.canonicalize((byte) 7)).isEqualTo("7");
        assertThat(JsonCanonicalizer.canonicalize((short) -12)).isEqualTo("-12");
        assertThat(JsonCanonicalizer.canonicalize(Integer.MIN_VALUE)).isEqualTo("-2147483648");
        assertThat(JsonCanonicalizer.canonicalize(1.5f)).isEqualTo("1.5");
        assertThat(JsonCanonicalizer.canonicalize(BigInteger.valueOf(-9007199254740991L))).isEqualTo("-9007199254740991");
        assertThat(JsonCanonicalizer.canonicalize(Double.MIN_VALUE)).isEqualTo("5e-324");
        assertThat(JsonCanonicalizer.canonicalize(Double.MIN_NORMAL)).isEqualTo("2.2250738585072014e-308");
    }

    static Stream<Number> integersOutOfRange() {
        return Stream.of(9007199254740992L, 9007199254740993L, -9007199254740992L, Long.MAX_VALUE, Long.MIN_VALUE,
                new BigInteger("9007199254740992"), new BigInteger("-9007199254740993"), new BigInteger("12345678901234567890"),
                BigInteger.TEN.pow(40));
    }

    @ParameterizedTest
    @MethodSource("integersOutOfRange")
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1792")
    @DisplayName("An integer outside [-(2**53)+1, (2**53)-1] is an IllegalArgumentException, alone, nested and in the digest")
    void anIntegerBeyondTheExactRangeIsRefused(Number integer) {
        assertThatThrownBy(() -> JsonCanonicalizer.canonicalize(integer)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JsonCanonicalizer.canonicalize(List.of(object("a", integer)))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ArgumentsDigest.of(object("n", integer))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1793")
    @DisplayName("A decimal number is the text of its double as RFC 8785 says: 0.10 is 0.1, 1e300 and a BigDecimal beyond 2**53 are "
            + "accepted; a Number type that is no JSON number is refused")
    void aDecimalIsTheTextOfItsDouble() {
        assertThat(JsonCanonicalizer.canonicalize(new BigDecimal("0.10"))).isEqualTo("0.1");
        assertThat(JsonCanonicalizer.canonicalize(new BigDecimal("1e300"))).isEqualTo("1e+300");
        assertThat(JsonCanonicalizer.canonicalize(new BigDecimal("9007199254740993"))).isEqualTo("9007199254740992");
        assertThatThrownBy(() -> JsonCanonicalizer.canonicalize(new java.util.concurrent.atomic.AtomicLong(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1797")
    @DisplayName("RFC 8785 section 3.2.2.3: asymmetric 2^p boundaries and tiny subnormals match the shortest decimal of ECMA-262, and "
            + "all 2,098 powers of two round trip with the fewest digits")
    void powersOfTwoAndSubnormalsHaveTheShortestDecimal() {
        assertThat(JsonCanonicalizer.canonicalize(Math.scalb(1.0, -24))).isEqualTo("5.960464477539063e-8");
        assertThat(JsonCanonicalizer.canonicalize(Math.scalb(1.0, -44))).isEqualTo("5.684341886080802e-14");
        assertThat(JsonCanonicalizer.canonicalize(Math.scalb(1.0, 89))).isEqualTo("6.189700196426902e+26");
        assertThat(JsonCanonicalizer.canonicalize(Math.scalb(1.0, -1017))).isEqualTo("7.120236347223045e-307");
        // subnormals that Double.toString prints with two digits where ECMA-262 asks for one
        long[] bits = {1, 2, 3, 10, 12, 14, 16, 18, 20};
        String[] texts = {"5e-324", "1e-323", "1.5e-323", "5e-323", "6e-323", "7e-323", "8e-323", "9e-323", "1e-322"};
        for (int i = 0; i < bits.length; i++) {
            assertThat(JsonCanonicalizer.canonicalize(Double.longBitsToDouble(bits[i]))).isEqualTo(texts[i]);
        }
        for (int p = -1074; p <= 1023; p++) {
            double power = Math.scalb(1.0, p);
            String canonical = JsonCanonicalizer.canonicalize(power);
            assertThat(Double.parseDouble(canonical)).as("round trip of 2^%d (%s)", p, canonical).isEqualTo(power);
            BigDecimal shown = new BigDecimal(canonical).stripTrailingZeros();
            assertThat(shown).as("fewest digits of 2^%d (%s)", p, canonical)
                    .isEqualByComparingTo(shortestDecimal(power, Math.max(1, shown.precision() - 1)));
        }
    }

    /**
     * The decimal with the fewest digits, {@code from} or more, that converts back to {@code value}, ties to the even last digit:
     * the reference. When no decimal of {@code from} digits converts back, none of fewer digits does either (it is one of
     * {@code from} digits with zeros at its end), so the search may begin one digit below the answer it checks.
     */
    private static BigDecimal shortestDecimal(double value, int from) {
        BigDecimal exact = new BigDecimal(value);
        for (int precision = from; precision < 17; precision++) {
            BigDecimal down = exact.round(new MathContext(precision, RoundingMode.FLOOR));
            BigDecimal up = exact.round(new MathContext(precision, RoundingMode.CEILING));
            boolean downConverts = down.doubleValue() == value;
            boolean upConverts = up.doubleValue() == value;
            if (downConverts && upConverts && down.compareTo(up) != 0) {
                int closer = exact.subtract(down).compareTo(up.subtract(exact));
                return (closer < 0 || closer == 0 && !down.unscaledValue().testBit(0) ? down : up).stripTrailingZeros();
            }
            if (downConverts) {
                return down.stripTrailingZeros();
            }
            if (upConverts) {
                return up.stripTrailingZeros();
            }
        }
        return exact.round(new MathContext(17, RoundingMode.HALF_EVEN)).stripTrailingZeros();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1801")
    @DisplayName("ATT-032 strings have the minimal escapes of RFC 8785 (control characters only, a space and DEL as they are); member "
            + "names are sorted by UTF-16 code units")
    void stringsHaveTheMinimalEscapesAndMembersTheirOrder() {
        StringBuilder controls = new StringBuilder();
        for (char c = 0; c < 0x20; c++) {
            controls.append(c);
        }

        assertThat(JsonCanonicalizer.canonicalize(controls.toString())).isEqualTo("\"\\u0000\\u0001\\u0002\\u0003\\u0004\\u0005\\u0006"
                + "\\u0007\\b\\t\\n\\u000b\\f\\r\\u000e\\u000f\\u0010\\u0011\\u0012\\u0013\\u0014\\u0015\\u0016\\u0017\\u0018\\u0019"
                + "\\u001a\\u001b\\u001c\\u001d\\u001e\\u001f\"");
        assertThat(JsonCanonicalizer.canonicalize(" a/b\u007f😀한글\"\\")).isEqualTo("\" a/b\u007f😀한글\\\"\\\\\"");
        // UTF-16 order: "" < "B" < "a" < U+1F600 (code units D83D DE00) < U+FB33, unlike the order of the code points or of UTF-8
        String fb33 = Character.toString(0xFB33);
        assertThat(JsonCanonicalizer.canonicalize(object(fb33, 1, "\uD83D\uDE00", 2, "B", 3, "a", 4, "", 5)))
                .isEqualTo("{\"\":5,\"B\":3,\"a\":4,\"\uD83D\uDE00\":2,\"" + fb33 + "\":1}");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5863")
    @Test
    @DisplayName("ATT-034 a value nested 256 deep is canonical; one level more is an IllegalArgumentException")
    void nestingStopsAfter256Levels() {
        assertThat(JsonCanonicalizer.canonicalize(ArgumentsDigestTest.nested(256))).startsWith("{\"a\":{\"a\":");
        assertThatThrownBy(() -> JsonCanonicalizer.canonicalize(ArgumentsDigestTest.nested(257))).isInstanceOf(IllegalArgumentException.class);
    }
}
