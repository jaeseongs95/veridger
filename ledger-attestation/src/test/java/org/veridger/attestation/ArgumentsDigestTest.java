// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** ATT-030 .. ATT-034: the canonical form (RFC 8785) and the digest of the arguments of a call. */
class ArgumentsDigestTest {

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            result.put((String) pairs[i], pairs[i + 1]);
        }
        return result;
    }

    @Test
    @DisplayName("ATT-030 the sample of RFC 8785 section 3.2.2 gives exactly the output of the RFC")
    void rfcSample() {
        Map<String, Object> input = map(
                "numbers", List.of(333333333.33333329, 1E30, 4.50, 2e-3, 0.000000000000000000000000001),
                "string", "€$\u000f\nA'B\"\\\\\"/",
                "literals", Arrays.asList(null, true, false));
        assertThat(JsonCanonicalizer.canonicalize(input)).isEqualTo(
                "{\"literals\":[null,true,false],\"numbers\":[333333333.3333333,1e+30,4.5,0.002,1e-27],"
                        + "\"string\":\"€$\\u000f\\nA'B\\\"\\\\\\\\\\\"/\"}");
    }

    static Stream<Arguments> numbers() {
        return Stream.of(
                Arguments.of(0, "0"), Arguments.of(-0.0, "0"), Arguments.of(1, "1"), Arguments.of(1.0, "1"),
                Arguments.of(4.50, "4.5"), Arguments.of(2e-3, "0.002"), Arguments.of(-1, "-1"),
                Arguments.of(123456789012345680000d, "123456789012345680000"), Arguments.of(1e21, "1e+21"),
                Arguments.of(1e-6, "0.000001"), Arguments.of(1e-7, "1e-7"), Arguments.of(5e-324, "5e-324"),
                Arguments.of(1.7976931348623157e308, "1.7976931348623157e+308"),
                // changed by audit2 (N2): the integers 9007199254740992L and 9007199254740993L are refused (ATT-037); the
                // double 9007199254740992 is a decimal and keeps its text
                Arguments.of(9007199254740992d, "9007199254740992"), Arguments.of(9007199254740991L, "9007199254740991"),
                Arguments.of(-9007199254740991L, "-9007199254740991"),
                Arguments.of(0.1, "0.1"), Arguments.of(100, "100"), Arguments.of(1.5e300, "1.5e+300"),
                Arguments.of(-1.25e-10, "-1.25e-10"), Arguments.of(12345.678, "12345.678"));
    }

    @ParameterizedTest
    @MethodSource("numbers")
    @DisplayName("ATT-031 a number is the ECMAScript text of its double, the same for Integer, Long, Double, BigInteger and BigDecimal")
    void numberText(Number value, String expected) {
        assertThat(JsonCanonicalizer.canonicalize(value)).isEqualTo(expected);
        assertThat(JsonCanonicalizer.canonicalize(new BigDecimal(value.toString()))).isEqualTo(expected);
        assertThat(JsonCanonicalizer.canonicalize(Double.valueOf(value.doubleValue()))).isEqualTo(expected);
        if (value.doubleValue() == Math.rint(value.doubleValue()) && Math.abs(value.doubleValue()) < 9e15) {
            assertThat(JsonCanonicalizer.canonicalize(BigInteger.valueOf(value.longValue()))).isEqualTo(expected);
            assertThat(JsonCanonicalizer.canonicalize(Long.valueOf(value.longValue()))).isEqualTo(expected);
        }
    }

    static Stream<Number> integersOutOfRange() {
        return Stream.of(9007199254740992L, 9007199254740993L, -9007199254740992L, Long.MAX_VALUE, Long.MIN_VALUE,
                new BigInteger("9007199254740992"), new BigInteger("-9007199254740993"),
                new BigInteger("12345678901234567890"), BigInteger.TEN.pow(40));
    }

    @ParameterizedTest
    @MethodSource("integersOutOfRange")
    @DisplayName("ATT-037 (audit2 N2) an integer outside [-(2**53)+1, (2**53)-1] is an IllegalArgumentException, alone, nested and in the digest")
    void integersBeyondTheExactRangeAreRefused(Number integer) {
        assertThatThrownBy(() -> JsonCanonicalizer.canonicalize(integer)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JsonCanonicalizer.canonicalize(List.of(map("a", integer))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ArgumentsDigest.of(map("n", integer))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("ATT-037 the two integers that the double cannot tell apart no longer get one digest: both are refused; the largest exact integers keep their own text")
    void neighboursOfTheLimit() {
        assertThatThrownBy(() -> ArgumentsDigest.of(map("n", 9007199254740992L))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ArgumentsDigest.of(map("n", 9007199254740993L))).isInstanceOf(IllegalArgumentException.class);
        assertThat(JsonCanonicalizer.canonicalize(9007199254740991L)).isEqualTo("9007199254740991");
        assertThat(JsonCanonicalizer.canonicalize(new BigInteger("-9007199254740991"))).isEqualTo("-9007199254740991");
        assertThat(ArgumentsDigest.of(map("n", 9007199254740990L))).isNotEqualTo(ArgumentsDigest.of(map("n", 9007199254740991L)));
    }

    @Test
    @DisplayName("ATT-038 (audit2 N2) a decimal number stays the text of its double as RFC 8785 says: 0.10 is 0.1, 1e300 and a BigDecimal beyond 2**53 are accepted; a Number type that is no JSON number is refused")
    void decimalsKeepTheTextOfTheirDouble() {
        assertThat(ArgumentsDigest.of(map("n", new BigDecimal("0.10")))).isEqualTo(ArgumentsDigest.of(map("n", 0.1)));
        assertThat(JsonCanonicalizer.canonicalize(new BigDecimal("0.10"))).isEqualTo("0.1");
        assertThat(JsonCanonicalizer.canonicalize(new BigDecimal("1e300"))).isEqualTo("1e+300");
        assertThat(JsonCanonicalizer.canonicalize(new BigDecimal("9007199254740993"))).isEqualTo("9007199254740992");
        assertThat(JsonCanonicalizer.canonicalize(1.5f)).isEqualTo("1.5");
        assertThatThrownBy(() -> JsonCanonicalizer.canonicalize(new java.util.concurrent.atomic.AtomicLong(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("RFC 8785 section 3.2.2.3: asymmetric 2^p boundaries and tiny subnormals match ECMA-262 shortest decimal")
    void powersOfTwoAndSubnormalsMatchRfc8785ShortestDecimal() {
        assertThat(JsonCanonicalizer.canonicalize(Math.scalb(1.0, -24))).isEqualTo("5.960464477539063e-8");
        assertThat(JsonCanonicalizer.canonicalize(Math.scalb(1.0, -44))).isEqualTo("5.684341886080802e-14");
        assertThat(JsonCanonicalizer.canonicalize(Math.scalb(1.0, 89))).isEqualTo("6.189700196426902e+26");
        assertThat(JsonCanonicalizer.canonicalize(Math.scalb(1.0, -1017))).isEqualTo("7.120236347223045e-307");

        // Subnormals where Double.toString prints two digits in scientific notation while ECMA-262 requires one digit
        assertThat(JsonCanonicalizer.canonicalize(Double.longBitsToDouble(1L))).isEqualTo("5e-324");
        assertThat(JsonCanonicalizer.canonicalize(Double.longBitsToDouble(2L))).isEqualTo("1e-323");
        assertThat(JsonCanonicalizer.canonicalize(Double.longBitsToDouble(3L))).isEqualTo("1.5e-323");
        assertThat(JsonCanonicalizer.canonicalize(Double.longBitsToDouble(10L))).isEqualTo("5e-323");
        assertThat(JsonCanonicalizer.canonicalize(Double.longBitsToDouble(12L))).isEqualTo("6e-323");
        assertThat(JsonCanonicalizer.canonicalize(Double.longBitsToDouble(14L))).isEqualTo("7e-323");
        assertThat(JsonCanonicalizer.canonicalize(Double.longBitsToDouble(16L))).isEqualTo("8e-323");
        assertThat(JsonCanonicalizer.canonicalize(Double.longBitsToDouble(18L))).isEqualTo("9e-323");
        assertThat(JsonCanonicalizer.canonicalize(Double.longBitsToDouble(20L))).isEqualTo("1e-322");

        // Verify all 2,098 powers of two (p = -1074..1023) satisfy shortest round-trip and closest-even tie breaking
        for (int p = -1074; p <= 1023; p++) {
            double d = Math.scalb(1.0, p);
            String canonical = JsonCanonicalizer.canonicalize(d);
            assertThat(Double.parseDouble(canonical)).as("round-trip 2^%d (%s)", p, canonical).isEqualTo(d);
            BigDecimal actual = new BigDecimal(canonical).stripTrailingZeros();
            BigDecimal expected = referenceShortest(d);
            assertThat(actual).as("shortest digits for 2^%d (%s)", p, canonical).isEqualByComparingTo(expected);
        }
    }

    private static BigDecimal referenceShortest(double magnitude) {
        BigDecimal exact = new BigDecimal(magnitude);
        for (int precision = 1; precision < 17; precision++) {
            BigDecimal down = exact.round(new MathContext(precision, RoundingMode.FLOOR));
            BigDecimal up = exact.round(new MathContext(precision, RoundingMode.CEILING));
            boolean downOk = down.doubleValue() == magnitude;
            boolean upOk = up.doubleValue() == magnitude;
            if (downOk && upOk) {
                if (down.compareTo(up) == 0) {
                    return down.stripTrailingZeros();
                }
                int cmp = exact.subtract(down).compareTo(up.subtract(exact));
                if (cmp < 0) {
                    return down.stripTrailingZeros();
                }
                if (cmp > 0) {
                    return up.stripTrailingZeros();
                }
                return down.unscaledValue().testBit(0) ? up.stripTrailingZeros() : down.stripTrailingZeros();
            }
            if (downOk) {
                return down.stripTrailingZeros();
            }
            if (upOk) {
                return up.stripTrailingZeros();
            }
        }
        return exact.round(new MathContext(17, RoundingMode.HALF_EVEN)).stripTrailingZeros();
    }

    @Test
    @DisplayName("ATT-032 strings have the minimal escapes of RFC 8785; member names are sorted by UTF-16 code units")
    void stringsAndMemberOrder() {
        StringBuilder controls = new StringBuilder();
        for (char c = 0; c < 0x20; c++) {
            controls.append(c);
        }
        String canonical = JsonCanonicalizer.canonicalize(controls.toString());
        assertThat(canonical).isEqualTo("\"\\u0000\\u0001\\u0002\\u0003\\u0004\\u0005\\u0006\\u0007\\b\\t\\n\\u000b\\f\\r"
                + "\\u000e\\u000f\\u0010\\u0011\\u0012\\u0013\\u0014\\u0015\\u0016\\u0017\\u0018\\u0019\\u001a\\u001b"
                + "\\u001c\\u001d\\u001e\\u001f\"");
        assertThat(JsonCanonicalizer.canonicalize("a/b\u007f😀한글\"\\"))
                .isEqualTo("\"a/b\u007f😀한글\\\"\\\\\"");

        Map<String, Object> members = map("דּ", 1, "😀", 2, "B", 3, "a", 4, "", 5);
        // UTF-16 order: "" < "B" < "a" < U+D83D U+DE00 < U+FB33 (the emoji's first code unit is D83D), unlike UTF-8 order
        assertThat(JsonCanonicalizer.canonicalize(members))
                .isEqualTo("{\"\":5,\"B\":3,\"a\":4,\"😀\":2,\"דּ\":1}");
    }

    private static Map<String, Object> call() {
        return map("operationKey", "r1", "entity", "defect", "fields", map("title", "t", "project_id", "p"),
                "ops", List.of(map("op", "save"), map("op", "link")));
    }

    @Test
    @DisplayName("ATT-033 the digest is 64 lower-case hex, ignores key order and the spelling of numbers and the top-level _hostAttestation, and differs for any other change")
    void digestProperties() {
        String digest = ArgumentsDigest.of(call());
        assertThat(digest).matches("[0-9a-f]{64}");
        assertThat(ArgumentsDigest.of(Map.of())).isEqualTo("44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a");

        Map<String, Object> reordered = map("ops", List.of(map("op", "save"), map("op", "link")),
                "fields", map("project_id", "p", "title", "t"), "entity", "defect", "operationKey", "r1");
        assertThat(ArgumentsDigest.of(reordered)).isEqualTo(digest);
        assertThat(ArgumentsDigest.of(map("n", 1))).isEqualTo(ArgumentsDigest.of(map("n", 1.0)))
                .isEqualTo(ArgumentsDigest.of(map("n", new BigDecimal("1.00"))));

        Map<String, Object> withAttestation = call();
        withAttestation.put("_hostAttestation", "ala3.whatever");
        assertThat(ArgumentsDigest.of(withAttestation)).isEqualTo(digest);
        withAttestation.put("_hostAttestation", null);
        assertThat(ArgumentsDigest.of(withAttestation)).isEqualTo(digest);
        // the same name below the top level is content
        assertThat(ArgumentsDigest.of(map("a", map("_hostAttestation", "x")))).isNotEqualTo(ArgumentsDigest.of(map("a", map())));

        List<Map<String, Object>> others = new ArrayList<>();
        Map<String, Object> changedValue = call();
        changedValue.put("entity", "task");
        others.add(changedValue);
        Map<String, Object> changedNested = call();
        changedNested.put("fields", map("title", "T", "project_id", "p"));
        others.add(changedNested);
        Map<String, Object> swapped = call();
        swapped.put("ops", List.of(map("op", "link"), map("op", "save")));
        others.add(swapped);
        Map<String, Object> extra = call();
        extra.put("ops", List.of(map("op", "save"), map("op", "link"), map("op", "save")));
        others.add(extra);
        Map<String, Object> shorter = call();
        shorter.put("ops", List.of(map("op", "save")));
        others.add(shorter);
        Map<String, Object> added = call();
        added.put("note", "x");
        others.add(added);
        Map<String, Object> removed = call();
        removed.remove("operationKey");
        others.add(removed);
        Map<String, Object> asText = call();
        asText.put("fields", "{\"title\":\"t\",\"project_id\":\"p\"}");
        others.add(asText);
        for (Map<String, Object> other : others) {
            assertThat(ArgumentsDigest.of(other)).as("%s", other).isNotEqualTo(digest);
        }
        // changed by OPK-021: a JSON null member counts as not given, so only empty text and absent (= null) differ;
        // before, null was a third, different call
        assertThat(ArgumentsDigest.of(map("a", ""))).isNotEqualTo(ArgumentsDigest.of(map()));
        assertThat(ArgumentsDigest.of(map("a", null))).isEqualTo(ArgumentsDigest.of(map()));
        assertThat(ArgumentsDigest.of(map("a", "1"))).isNotEqualTo(ArgumentsDigest.of(map("a", 1)));
    }

    @Test
    @DisplayName("OPK-021 an object member with the value null is left out at every depth: the digest equals the digest of the arguments without it")
    void nullMembersAreLeftOut() {
        String without = ArgumentsDigest.of(map("operationKey", "k", "entity", "defect",
                "fields", map("title", "t"), "ops", List.of(map("op", "save", "fields", map("title", "t")))));
        Map<String, Object> with = map("operationKey", "k", "entity", "defect", "note", null,
                "fields", map("title", "t", "owner_actor_id", null, "deeper", map("x", null)),
                "ops", List.of(map("op", "save", "reason", null, "fields", map("title", "t", "a", null))));
        // "deeper" holds only a null member, so it stays as an empty object: not equal to the digest without "deeper"
        assertThat(ArgumentsDigest.of(with)).isNotEqualTo(without);
        ((Map<?, ?>) with.get("fields")).remove("deeper");
        assertThat(ArgumentsDigest.of(with)).isEqualTo(without);
        assertThat(ArgumentsDigest.of(map("a", null))).isEqualTo(ArgumentsDigest.of(Map.of()))
                .isEqualTo("44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a");
        assertThat(ArgumentsDigest.of(map("fields", map("owner_actor_id", null))))
                .isEqualTo(ArgumentsDigest.of(map("fields", map())));
        assertThat(ArgumentsDigest.of(map("fields", map("owner_actor_id", null))))
                .isNotEqualTo(ArgumentsDigest.of(map()));
    }

    @Test
    @DisplayName("OPK-021 an element of an array stays, null or not: the list [null] differs from [], and null elements keep their place")
    void nullArrayElementsAreKept() {
        assertThat(ArgumentsDigest.of(map("a", Arrays.asList((Object) null))))
                .isNotEqualTo(ArgumentsDigest.of(map("a", List.of())));
        assertThat(ArgumentsDigest.of(map("a", Arrays.asList(null, 1)))).isNotEqualTo(ArgumentsDigest.of(map("a", List.of(1))))
                .isNotEqualTo(ArgumentsDigest.of(map("a", Arrays.asList(1, null))));
        // a null member inside an object that is an array element is left out, the element stays
        assertThat(ArgumentsDigest.of(map("a", List.of(map("x", 1, "y", null)))))
                .isEqualTo(ArgumentsDigest.of(map("a", List.of(map("x", 1)))));
        assertThat(ArgumentsDigest.of(map("a", List.of(map("y", null)))))
                .isEqualTo(ArgumentsDigest.of(map("a", List.of(map()))))
                .isNotEqualTo(ArgumentsDigest.of(map("a", List.of())));
    }

    @Test
    @DisplayName("OPK-021 a value nested deeper than 256 is still an IllegalArgumentException (null members left out or not); a null member of the top-level _hostAttestation stays ignored")
    void depthLimitAndAttestationMemberStay() {
        assertThatThrownBy(() -> ArgumentsDigest.of(deep(300))).isInstanceOf(IllegalArgumentException.class);
        Map<String, Object> deepWithNull = deep(300);
        deepWithNull.put("n", null);
        assertThatThrownBy(() -> ArgumentsDigest.of(deepWithNull)).isInstanceOf(IllegalArgumentException.class);
        List<Object> deepList = new ArrayList<>();
        List<Object> inner = deepList;
        for (int i = 0; i < 300; i++) {
            List<Object> next = new ArrayList<>();
            inner.add(next);
            inner = next;
        }
        assertThatThrownBy(() -> ArgumentsDigest.of(map("a", deepList))).isInstanceOf(IllegalArgumentException.class);
        assertThat(ArgumentsDigest.of(deep(100))).matches("[0-9a-f]{64}");

        String digest = ArgumentsDigest.of(map("a", 1));
        assertThat(ArgumentsDigest.of(map("a", 1, "_hostAttestation", "ala3.x"))).isEqualTo(digest);
        assertThat(ArgumentsDigest.of(map("a", 1, "_hostAttestation", null))).isEqualTo(digest);
        assertThat(ArgumentsDigest.of(map("a", 1, "b", null, "_hostAttestation", "ala3.x"))).isEqualTo(digest);
        // below the top level the name is content
        assertThat(ArgumentsDigest.of(map("a", map("_hostAttestation", "x")))).isNotEqualTo(ArgumentsDigest.of(map("a", map())));
    }

    static Stream<Arguments> notJson() {
        return Stream.of(
                Arguments.argumentSet("NaN", map("a", Double.NaN)),
                Arguments.argumentSet("infinity", map("a", Double.POSITIVE_INFINITY)),
                Arguments.argumentSet("overflow", map("a", new BigDecimal("1e999"))),
                Arguments.argumentSet("lone high surrogate", map("a", "x\ud83d")),
                Arguments.argumentSet("lone low surrogate", map("a", "\ude00x")),
                Arguments.argumentSet("lone surrogate in a name", map("\ud83d", 1)),
                Arguments.argumentSet("non-String key", new LinkedHashMap<Object, Object>(Map.of(1, "x"))),
                Arguments.argumentSet("Object", map("a", new Object())),
                Arguments.argumentSet("Date", map("a", new Date(0))),
                Arguments.argumentSet("deep", deep(300)));
    }

    private static Map<String, Object> deep(int levels) {
        Map<String, Object> value = map();
        for (int i = 0; i < levels; i++) {
            value = map("a", value);
        }
        return value;
    }

    @ParameterizedTest
    @MethodSource("notJson")
    @DisplayName("ATT-034 something that is not JSON is an IllegalArgumentException, never the digest of something else")
    void notJsonIsRefused(Map<?, ?> arguments) {
        assertThatThrownBy(() -> ArgumentsDigest.of(arguments)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("ATT-034 no arguments object (null) is an IllegalArgumentException")
    void nullIsRefused() {
        assertThatThrownBy(() -> ArgumentsDigest.of(null)).isInstanceOf(IllegalArgumentException.class);
    }
}
