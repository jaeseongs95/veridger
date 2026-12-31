// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The index picks for every scope what {@link TestSelector#select} picks, which defines what a scope holds. */
@VeridgerKind("UNIT")
class TestSelectorIndexTest {

    // few values, so that selectors hit, miss and overlap; two differ only in case
    private static final List<String> TAGS = List.of("API", "api", "UI", "DB");
    private static final List<String> KINDS = List.of("UNIT", "INT", "E2E");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWA301")
    @Test
    @DisplayName("the index picks the cases that the selectors pick one by one, for random cases and selectors of every mode and kind")
    void theIndexPicksWhatTheSelectorsPick() {
        Random random = new Random(1);
        for (int round = 0; round < 2000; round++) {
            List<TestSelector.Candidate> cases = new ArrayList<>();
            for (int n = random.nextInt(12); n > 0; n--) {
                cases.add(new TestSelector.Candidate("C" + cases.size(),
                        TAGS.stream().filter(_ -> random.nextInt(3) == 0).collect(Collectors.toSet()), pick(random, KINDS)));
            }
            List<TestSelector> selectors = new ArrayList<>();
            for (int n = random.nextInt(8); n > 0; n--) {
                TestPatternKind kind = pick(random, List.of(TestPatternKind.values()));
                String pattern = switch (kind) {
                    case CASE -> "C" + random.nextInt(14);
                    case TAG -> pick(random, TAGS);
                    case KIND -> pick(random, KINDS);
                };
                selectors.add(new TestSelector(pick(random, List.of(TestSelectorMode.values())), kind, pattern));
            }
            Set<String> expected = TestSelector.select(selectors, cases, c -> c).stream()
                    .map(TestSelector.Candidate::caseId).collect(Collectors.toSet());

            assertThat(new TestSelectorIndex(cases).select(selectors)).as("selectors %s of %s", selectors, cases)
                    .isEqualTo(expected);
        }
    }

    private static <T> T pick(Random random, List<T> from) {
        return from.get(random.nextInt(from.size()));
    }
}
