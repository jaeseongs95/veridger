// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.attestation.AttestationFixtures.EMPTY_ARGUMENTS;
import static org.veridger.attestation.JsonCanonicalizerTest.object;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** ATT-033, ATT-034, ATT-037, OPK-021: the digest of the arguments of a call, over their canonical form. */
@VeridgerKind("UNIT")
class ArgumentsDigestTest {

    /** {@code levels} objects, each the only member "a" of the next one, around an empty object. */
    static Map<String, @Nullable Object> nested(int levels) {
        Map<String, @Nullable Object> value = object();
        for (int i = 0; i < levels; i++) {
            value = object("a", value);
        }
        return value;
    }

    private static Map<String, @Nullable Object> call() {
        return object("operationKey", "r1", "entity", "defect", "fields", object("title", "t", "project_id", "p"),
                "ops", List.of(object("op", "save"), object("op", "link")));
    }

    private static Map<String, @Nullable Object> callWith(Consumer<Map<String, @Nullable Object>> change) {
        Map<String, @Nullable Object> changed = call();
        change.accept(changed);
        return changed;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1800")
    @Test
    @DisplayName("ATT-033 the digest is 64 lower-case hex, ignores key order and the spelling of numbers and the top-level "
            + "_hostAttestation, and differs for any other change")
    void digestProperties() {
        String digest = ArgumentsDigest.of(call());

        assertThat(digest).matches("[0-9a-f]{64}");
        assertThat(ArgumentsDigest.of(Map.of())).isEqualTo(EMPTY_ARGUMENTS);
        assertThat(ArgumentsDigest.of(object("ops", List.of(object("op", "save"), object("op", "link")),
                "fields", object("project_id", "p", "title", "t"), "entity", "defect", "operationKey", "r1"))).isEqualTo(digest);
        assertThat(ArgumentsDigest.of(object("n", 1))).isEqualTo(ArgumentsDigest.of(object("n", 1.0)))
                .isEqualTo(ArgumentsDigest.of(object("n", new BigDecimal("1.00"))));
        assertThat(ArgumentsDigest.of(callWith(c -> c.put("_hostAttestation", "ala3.whatever")))).isEqualTo(digest);
        assertThat(ArgumentsDigest.of(callWith(c -> c.put("_hostAttestation", null)))).isEqualTo(digest);
        Stream.of(
                callWith(c -> c.put("entity", "task")),
                callWith(c -> c.put("fields", object("title", "T", "project_id", "p"))),
                callWith(c -> c.put("ops", List.of(object("op", "link"), object("op", "save")))),
                callWith(c -> c.put("ops", List.of(object("op", "save"), object("op", "link"), object("op", "save")))),
                callWith(c -> c.put("ops", List.of(object("op", "save")))),
                callWith(c -> c.put("note", "x")),
                callWith(c -> c.remove("operationKey")),
                callWith(c -> c.put("fields", "{\"title\":\"t\",\"project_id\":\"p\"}")))
                .forEach(other -> assertThat(ArgumentsDigest.of(other)).as("%s", other).isNotEqualTo(digest));
        assertThat(ArgumentsDigest.of(object("a", ""))).isNotEqualTo(ArgumentsDigest.of(object()));
        assertThat(ArgumentsDigest.of(object("a", "1"))).isNotEqualTo(ArgumentsDigest.of(object("a", 1)));
        assertThat(ArgumentsDigest.isWellFormed(digest)).isTrue();
        assertThat(ArgumentsDigest.isWellFormed(digest.toUpperCase(java.util.Locale.ROOT))).isFalse();
        assertThat(ArgumentsDigest.isWellFormed(digest.substring(1))).isFalse();
        assertThat(ArgumentsDigest.isWellFormed(null)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1795")
    @Test
    @DisplayName("ATT-037 the two integers that the double cannot tell apart no longer get one digest: both are refused; the largest "
            + "exact integers keep their own text")
    void neighboursOfTheLimit() {
        assertThatThrownBy(() -> ArgumentsDigest.of(object("n", 9007199254740992L))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ArgumentsDigest.of(object("n", 9007199254740993L))).isInstanceOf(IllegalArgumentException.class);
        assertThat(ArgumentsDigest.of(object("n", 9007199254740990L))).isNotEqualTo(ArgumentsDigest.of(object("n", 9007199254740991L)));
        assertThat(ArgumentsDigest.of(object("n", new BigInteger("-9007199254740991"))))
                .isEqualTo(ArgumentsDigest.of(object("n", -9007199254740991L)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1796")
    @Test
    @DisplayName("OPK-021 an object member with the value null is left out at every depth: the digest equals the digest of the "
            + "arguments without it")
    void nullMembersAreLeftOut() {
        String without = ArgumentsDigest.of(object("operationKey", "k", "entity", "defect", "fields", object("title", "t"),
                "ops", List.of(object("op", "save", "fields", object("title", "t")))));
        Map<String, @Nullable Object> with = object("operationKey", "k", "entity", "defect", "note", null,
                "fields", object("title", "t", "owner_actor_id", null, "deeper", object("x", null)),
                "ops", List.of(object("op", "save", "reason", null, "fields", object("title", "t", "a", null))));

        // "deeper" holds only a null member, so it stays as an empty object
        assertThat(ArgumentsDigest.of(with)).isNotEqualTo(without);
        Objects.requireNonNull((Map<?, ?>) with.get("fields")).remove("deeper");
        assertThat(ArgumentsDigest.of(with)).isEqualTo(without);
        assertThat(ArgumentsDigest.of(object("a", null))).isEqualTo(EMPTY_ARGUMENTS);
        assertThat(ArgumentsDigest.of(object("fields", object("owner_actor_id", null)))).isEqualTo(ArgumentsDigest.of(object("fields", object())))
                .isNotEqualTo(EMPTY_ARGUMENTS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1799")
    @Test
    @DisplayName("OPK-021 an element of an array stays, null or not: the list [null] differs from [], and null elements keep their place")
    void nullArrayElementsAreKept() {
        assertThat(ArgumentsDigest.of(object("a", Collections.singletonList(null)))).isNotEqualTo(ArgumentsDigest.of(object("a", List.of())));
        assertThat(ArgumentsDigest.of(object("a", Arrays.asList(null, 1)))).isNotEqualTo(ArgumentsDigest.of(object("a", List.of(1))))
                .isNotEqualTo(ArgumentsDigest.of(object("a", Arrays.asList(1, null))));
        assertThat(ArgumentsDigest.of(object("a", List.of(object("x", 1, "y", null)))))
                .isEqualTo(ArgumentsDigest.of(object("a", List.of(object("x", 1)))));
        assertThat(ArgumentsDigest.of(object("a", List.of(object("y", null))))).isEqualTo(ArgumentsDigest.of(object("a", List.of(object()))))
                .isNotEqualTo(ArgumentsDigest.of(object("a", List.of())));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1802")
    @Test
    @DisplayName("OPK-021 the depth limit holds with null members left out, in objects and in arrays (256 levels, not 257); only the "
            + "top-level _hostAttestation is ignored, null or not; below the top level the name is content")
    void depthLimitAndAttestationMemberStay() {
        Map<String, @Nullable Object> deepWithNull = nested(300);
        deepWithNull.put("n", null);
        List<Object> deepList = new ArrayList<>();
        List<Object> inner = deepList;
        for (int i = 0; i < 300; i++) {
            List<Object> next = new ArrayList<>();
            inner.add(next);
            inner = next;
        }
        String digest = ArgumentsDigest.of(object("a", 1));

        assertThat(ArgumentsDigest.of(nested(256))).matches("[0-9a-f]{64}");
        assertThatThrownBy(() -> ArgumentsDigest.of(nested(257))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ArgumentsDigest.of(deepWithNull)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ArgumentsDigest.of(object("a", deepList))).isInstanceOf(IllegalArgumentException.class);
        assertThat(ArgumentsDigest.of(object("a", 1, "_hostAttestation", "ala3.x"))).isEqualTo(digest);
        assertThat(ArgumentsDigest.of(object("a", 1, "_hostAttestation", null))).isEqualTo(digest);
        assertThat(ArgumentsDigest.of(object("a", 1, "b", null, "_hostAttestation", "ala3.x"))).isEqualTo(digest);
        assertThat(ArgumentsDigest.of(object("a", object("_hostAttestation", "x")))).isNotEqualTo(ArgumentsDigest.of(object("a", object())));
    }

    static Stream<Arguments> notJson() {
        return Stream.of(
                Arguments.argumentSet("NaN", object("a", Double.NaN)),
                Arguments.argumentSet("infinity", object("a", Double.POSITIVE_INFINITY)),
                Arguments.argumentSet("overflow", object("a", new BigDecimal("1e999"))),
                Arguments.argumentSet("lone high surrogate", object("a", "x\ud83d")),
                Arguments.argumentSet("high surrogate before another character", object("a", "\ud83dx")),
                Arguments.argumentSet("lone low surrogate", object("a", "\ude00x")),
                Arguments.argumentSet("lone surrogate in a name", object("\ud83d", 1)),
                Arguments.argumentSet("non-String key", new LinkedHashMap<Object, Object>(Map.of(1, "x"))),
                Arguments.argumentSet("Object", object("a", new Object())),
                Arguments.argumentSet("Date", object("a", new Date(0))),
                Arguments.argumentSet("deep", nested(300)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1794")
    @ParameterizedTest
    @MethodSource("notJson")
    @DisplayName("ATT-034 something that is not JSON is an IllegalArgumentException, never the digest of something else")
    void notJsonIsRefused(Map<?, ?> arguments) {
        assertThatThrownBy(() -> ArgumentsDigest.of(arguments)).isInstanceOf(IllegalArgumentException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6786")
    @ParameterizedTest
    @NullSource
    @DisplayName("ATT-034 no arguments object (null) is an IllegalArgumentException")
    void nullIsRefused(Map<String, Object> none) {
        assertThatThrownBy(() -> ArgumentsDigest.of(none)).isInstanceOf(IllegalArgumentException.class);
    }
}
