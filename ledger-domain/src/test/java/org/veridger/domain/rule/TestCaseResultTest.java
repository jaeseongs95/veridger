// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The result of a test case in one run, and how the files of the run that hold the same case are merged. */
@VeridgerKind("UNIT")
class TestCaseResultTest {

    private static TestResultPart part(@Nullable String variant, @Nullable String name, TestOutcome outcome) {
        return new TestResultPart(variant, name, outcome, false, 10L, outcome == TestOutcome.PASS ? null : name + " " + outcome);
    }

    /** A result of {@code count} parts named {@code prefix0}, {@code prefix1} and so on, all of one outcome. */
    private static TestCaseResult many(@Nullable String variant, String prefix, int count, TestOutcome outcome) {
        List<TestResultPart> parts = IntStream.range(0, count).mapToObj(n -> part(variant, prefix + n, outcome)).toList();
        return new TestCaseResult(outcome, false, 1, 10L, null, count, parts);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7776")
    @ParameterizedTest(name = "{0}/{1} and {2}/{3} give {4}/{5}")
    @CsvSource({
            "ERROR,false, FAIL,false,  ERROR,false",
            "ERROR,false, PASS,true,   ERROR,false",
            "ERROR,false, SKIP,false,  ERROR,false",
            "FAIL,false,  PASS,false,  FAIL,false",
            "FAIL,false,  PASS,true,   FAIL,false",
            "FAIL,false,  SKIP,false,  FAIL,false",
            "PASS,true,   PASS,false,  PASS,true",
            "PASS,true,   SKIP,false,  PASS,true",
            "PASS,false,  SKIP,false,  PASS,false",
            "SKIP,false,  SKIP,false,  SKIP,false",
            "PASS,false,  PASS,false,  PASS,false"})
    @DisplayName("the graver result decides, in either order, for the case and for a part that both files name")
    void theGraverResultDecides(TestOutcome first, boolean firstFlaky, TestOutcome second, boolean secondFlaky,
            TestOutcome merged, boolean mergedFlaky) {
        TestCaseResult a = TestCaseResult.single(null, first, firstFlaky, 1, 30L, "a");
        TestCaseResult b = TestCaseResult.single(null, second, secondFlaky, 2, 12L, "b");

        TestCaseResult result = a.mergedWith(b);

        assertThat(result).isEqualTo(b.mergedWith(a));
        assertThat(result.outcome()).isEqualTo(merged);
        assertThat(result.flaky()).isEqualTo(mergedFlaky);
        assertThat(result.attempts()).isEqualTo(3);
        assertThat(result.durationMs()).isEqualTo(42L);
        assertThat(result.message()).as("the message of the graver result, or the one that sorts first").isEqualTo("a");
        assertThat(result.partCount()).as("the same part counts once").isEqualTo(1);
        assertThat(result.parts()).containsExactly(new TestResultPart(null, null, merged, mergedFlaky, 30L, "a"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWA702")
    @Test
    @DisplayName("many results merged at once keep what each part and the case are by their definition")
    void manyResultsAreMergedAsTheirDefinitionSays() {
        Random random = new Random(184);
        for (int round = 0; round < 500; round++) {
            List<TestCaseResult> results = IntStream.range(0, 1 + random.nextInt(8)).mapToObj(_ -> any(random)).toList();

            TestCaseResult merged = TestCaseResult.merged(results);

            Map<String, List<TestResultPart>> named = results.stream().flatMap(result -> result.parts().stream())
                    .collect(Collectors.groupingBy(part -> part.variant() + "/" + part.name()));
            ResultGrade grade = results.stream().map(result -> ResultGrade.of(result.outcome(), result.flaky()))
                    .max(Comparator.naturalOrder()).orElseThrow();
            assertThat(ResultGrade.of(merged.outcome(), merged.flaky())).isEqualTo(grade);
            assertThat(merged.attempts()).isEqualTo(results.stream().mapToInt(TestCaseResult::attempts).sum());
            assertThat(merged.durationMs()).isEqualTo(results.stream().map(TestCaseResult::durationMs).filter(Objects::nonNull)
                    .reduce(Long::sum).orElse(null));
            assertThat(merged.message()).isEqualTo(results.stream()
                    .filter(result -> ResultGrade.of(result.outcome(), result.flaky()) == grade).map(TestCaseResult::message)
                    .filter(Objects::nonNull).min(Comparator.naturalOrder()).orElse(null));
            assertThat(merged.partCount()).isEqualTo(results.stream().mapToInt(TestCaseResult::partCount).sum()
                    - results.stream().mapToInt(result -> result.parts().size()).sum() + named.size());
            assertThat(merged.parts()).containsExactlyElementsOf(named.values().stream()
                    .map(same -> same.stream().reduce(TestResultPart::mergedWith).orElseThrow())
                    .sorted(TestResultPart.GRAVEST_FIRST).toList());
        }
    }

    /** A result of up to four of a few parts, so that several results name the same ones, with more parts than it lists. */
    private static TestCaseResult any(Random random) {
        List<TestResultPart> parts = new ArrayList<>();
        for (int n = random.nextInt(4); n >= 0; n--) {
            TestOutcome outcome = TestOutcome.values()[random.nextInt(TestOutcome.values().length)];
            TestResultPart part = new TestResultPart(random.nextBoolean() ? null : "linux", "[" + random.nextInt(6) + "]",
                    outcome, outcome == TestOutcome.PASS && random.nextBoolean(),
                    random.nextBoolean() ? null : (long) random.nextInt(100), random.nextBoolean() ? null : "m" + random.nextInt(9));
            if (parts.stream().noneMatch(other -> other.key().equals(part.key()))) {
                parts.add(part);
            }
        }
        TestResultPart gravest = parts.stream().max(Comparator.comparing(TestResultPart::grade)).orElseThrow();
        return new TestCaseResult(gravest.outcome(), gravest.flaky(), 1 + random.nextInt(3),
                random.nextBoolean() ? null : (long) random.nextInt(1000), random.nextBoolean() ? null : "c" + random.nextInt(9),
                parts.size() + random.nextInt(2), parts);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7777")
    @Test
    @DisplayName("the pass of one part does not hide the failure of another, and the failure does not become flaky")
    void aPassHidesNoFailure() {
        TestCaseResult linux = new TestCaseResult(TestOutcome.PASS, false, 1, 10L, null, 2,
                List.of(part("linux", "[1]", TestOutcome.PASS), part("linux", "[2]", TestOutcome.PASS)));
        TestCaseResult windows = new TestCaseResult(TestOutcome.FAIL, false, 1, null, "[2] FAIL", 2,
                List.of(part("windows", "[1]", TestOutcome.PASS), part("windows", "[2]", TestOutcome.FAIL)));

        TestCaseResult merged = linux.mergedWith(windows);

        assertThat(merged.outcome()).isEqualTo(TestOutcome.FAIL);
        assertThat(merged.flaky()).isFalse();
        assertThat(merged.message()).isEqualTo("[2] FAIL");
        assertThat(merged.durationMs()).as("the time that is told").isEqualTo(10L);
        assertThat(merged.partCount()).isEqualTo(4);
        assertThat(merged.parts()).extracting(TestResultPart::variant).as("the gravest first, then by variant and name")
                .containsExactly("windows", "linux", "linux", "windows");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7778")
    @Test
    @DisplayName("three files give the same result in every order, parts that several of them name included")
    void theOrderOfTheFilesDoesNotMatter() {
        TestCaseResult a = new TestCaseResult(TestOutcome.FAIL, false, 60, 5L, "x", 2,
                List.of(part(null, "[1]", TestOutcome.FAIL), part(null, "[2]", TestOutcome.PASS)));
        TestCaseResult b = new TestCaseResult(TestOutcome.ERROR, false, 60, Long.MAX_VALUE, null, 2,
                List.of(part(null, "[1]", TestOutcome.ERROR), part("linux", "[2]", TestOutcome.SKIP)));
        TestCaseResult c = new TestCaseResult(TestOutcome.ERROR, false, 1, 7L, "y", 1,
                List.of(part(null, "[2]", TestOutcome.ERROR)));

        TestCaseResult expected = a.mergedWith(b).mergedWith(c);

        assertThat(expected.partCount()).isEqualTo(3);
        assertThat(expected.attempts()).isEqualTo(121);
        assertThat(expected.durationMs()).as("summed to the limit").isEqualTo(Long.MAX_VALUE);
        assertThat(expected.message()).isEqualTo("y");
        assertThat(List.of(a.mergedWith(c).mergedWith(b), b.mergedWith(a).mergedWith(c), b.mergedWith(c).mergedWith(a),
                c.mergedWith(a).mergedWith(b), c.mergedWith(b).mergedWith(a), a.mergedWith(b.mergedWith(c))))
                .containsOnly(expected);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7779")
    @Test
    @DisplayName("every part is kept, the failures before the passes, and the attempts are counted to the largest number")
    void theGravestPartsAreKept() {
        TestCaseResult passes = many("linux", "[a", 250, TestOutcome.PASS);
        TestCaseResult failures = many("windows", "[b", 150, TestOutcome.FAIL);

        TestCaseResult merged = passes.mergedWith(failures);

        assertThat(passes.parts()).hasSize(250);
        assertThat(passes.partCount()).isEqualTo(250);
        assertThat(merged).isEqualTo(failures.mergedWith(passes));
        assertThat(merged.partCount()).isEqualTo(400);
        assertThat(merged.parts()).hasSize(400);
        assertThat(merged.parts().subList(0, 150)).allMatch(part -> part.outcome() == TestOutcome.FAIL);
        assertThat(merged.parts().subList(150, 400)).allMatch(part -> part.outcome() == TestOutcome.PASS);
        TestCaseResult often = new TestCaseResult(TestOutcome.PASS, false, Integer.MAX_VALUE, null, null, 1,
                List.of(part(null, "[1]", TestOutcome.PASS)));
        assertThat(often.mergedWith(passes).attempts()).isEqualTo(Integer.MAX_VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7780")
    @Test
    @DisplayName("a part in both files that is not listed counts twice, so the count of a cut result is the most there can be")
    void aPartThatIsNotKeptCountsTwice() {
        TestCaseResult cut = new TestCaseResult(TestOutcome.PASS, false, 1, null, null, 250,
                many(null, "[a", 200, TestOutcome.PASS).parts());

        assertThat(cut.mergedWith(cut).partCount()).as("200 are known to be the same, 50 are not").isEqualTo(300);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7781")
    @Test
    @DisplayName("the key of a part tells its variant from its name, a missing one from an empty one, and halves of surrogate pairs apart")
    void theKeyOfAPart() {
        List<TestResultPart> parts = new ArrayList<>();
        parts.add(part(null, null, TestOutcome.PASS));
        parts.add(part("", null, TestOutcome.PASS));
        parts.add(part(null, "", TestOutcome.PASS));
        parts.add(part("ab", "c", TestOutcome.PASS));
        parts.add(part("a", "bc", TestOutcome.PASS));
        parts.add(part("a;1:b", "c", TestOutcome.PASS));
        parts.add(part("a", "1:b;c", TestOutcome.PASS));
        // halves of surrogate pairs that stand alone, the pair they make, and what a lossy encoding would put in their place
        for (String odd : List.of("\uD800", "\uD801", "\uDC00", "\uD800\uDC00", "?", "\uFFFD")) {
            parts.add(part(odd, null, TestOutcome.PASS));
            parts.add(part(null, odd, TestOutcome.PASS));
        }
        parts.add(part("\uD800", "\uDC00", TestOutcome.PASS));
        parts.add(part("\uDC00", "\uD800", TestOutcome.PASS));

        assertThat(parts).extracting(TestResultPart::key).doesNotHaveDuplicates().allMatch(key -> key.matches("[0-9a-f]{64}"));
        assertThat(part("a", "b", TestOutcome.PASS).key()).as("the outcome is no part of the key")
                .isEqualTo(part("a", "b", TestOutcome.FAIL).key());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7782")
    @Test
    @DisplayName("a result that contradicts itself is refused")
    void aContradictionIsRefused() {
        List<TestResultPart> failed = List.of(part(null, "[1]", TestOutcome.FAIL));
        List<TestResultPart> passed = List.of(part(null, "[1]", TestOutcome.PASS));

        assertThatIllegalArgumentException().as("a flaky failure of a case")
                .isThrownBy(() -> new TestCaseResult(TestOutcome.FAIL, true, 2, null, null, 1, failed));
        assertThatIllegalArgumentException().as("a flaky failure of a part")
                .isThrownBy(() -> new TestResultPart(null, "[1]", TestOutcome.FAIL, true, null, null));
        assertThatIllegalArgumentException().as("no attempt")
                .isThrownBy(() -> new TestCaseResult(TestOutcome.PASS, false, 0, null, null, 1, passed));
        assertThatIllegalArgumentException().as("no part")
                .isThrownBy(() -> new TestCaseResult(TestOutcome.PASS, false, 1, null, null, 1, List.of()));
        assertThatIllegalArgumentException().as("fewer parts counted than given")
                .isThrownBy(() -> new TestCaseResult(TestOutcome.PASS, false, 1, null, null, 0, passed));
        assertThatIllegalArgumentException().as("one part twice").isThrownBy(() -> new TestCaseResult(TestOutcome.FAIL, false, 1,
                null, null, 2, List.of(passed.getFirst(), failed.getFirst())));
        assertThatIllegalArgumentException().as("a failed part of a passed case")
                .isThrownBy(() -> new TestCaseResult(TestOutcome.PASS, false, 1, null, null, 1, failed));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7783")
    @Test
    @DisplayName("parts whose names differ only in a lone half of a surrogate pair have different keys")
    void theKeysOfPartsTellLoneSurrogatesApart() {
        List<String> names = List.of("\uD800", "\uD801", "\uDC00", "?", "\uFFFD");
        assertThat(names.stream().map(name -> part(null, name, TestOutcome.PASS).key()).distinct()).hasSameSizeAs(names);
    }
}
