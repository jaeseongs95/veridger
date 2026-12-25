// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The rules that give the path of a source file a kind, as the producers of the time read them. */
@VeridgerKind("UNIT")
class TestKindRulesTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7684")
    @ParameterizedTest(name = "{0} on {1}: {2}")
    @CsvSource({
            "**/src/test/**, src/test/java/ATest.java, true",
            "**/src/test/**, app/core/src/test/java/ATest.java, true",
            "**/src/test/**, app/src/testing/ATest.java, false",
            "**, a.test.js, true",
            "front/*.test.js, front/cart.test.js, true",
            "front/*.test.js, front/shop/cart.test.js, false",
            "front/**/cart.?s, front/a/b/cart.ts, true",
            "front/**/cart.?s, front/a/b/cart.mts, false",
            "FRONT/**, front/cart.test.js, false",
            "*a*a*b, aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaac, false"})
    @DisplayName("a glob matches whole folders with **, inside a folder with * and ?, and tells the case of letters apart")
    void globs(String glob, String path, boolean matches) {
        TestKindRules rules = new TestKindRules();
        rules.add(glob + "=UNIT");

        assertThat(rules.kindOf(path)).isEqualTo(matches ? "UNIT" : null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7685")
    @ParameterizedTest
    @ValueSource(ints = {40, 2000})
    @DisplayName("many whole-folder wildcards in a row on a long path that does not match are answered at once")
    void manyFolderWildcards(int times) {
        TestKindRules rules = new TestKindRules();
        rules.add("**/".repeat(times) + "b=UNIT");

        assertThat(rules.kindOf("a/".repeat(times) + "c")).isNull();
        assertThat(rules.kindOf("a/".repeat(times) + "b")).isEqualTo("UNIT");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7686")
    @Test
    @DisplayName("the first rule that matches counts, comments and empty lines say nothing, and a path without a rule has no kind")
    void firstRuleCounts() {
        TestKindRules rules = new TestKindRules();
        rules.addLines("# by folder\n\n  front/ui/** = UI \r\nfront/** = INT\n");
        rules.add("front/ui/**=E2E");

        assertThat(rules.kindOf("front/ui/cart.test.js")).isEqualTo("UI");
        assertThat(rules.kindOf("front/cart.test.js")).isEqualTo("INT");
        assertThat(rules.kindOf("cart.test.js")).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7687")
    @ParameterizedTest
    @ValueSource(strings = {"src/**", "=UNIT", "src/**=", "src/**=unit"})
    @DisplayName("a rule without a glob or without the code of a kind is refused")
    void refused(String rule) {
        TestKindRules rules = new TestKindRules();

        assertThatThrownBy(() -> rules.add(rule)).isInstanceOf(IllegalArgumentException.class);
    }
}
