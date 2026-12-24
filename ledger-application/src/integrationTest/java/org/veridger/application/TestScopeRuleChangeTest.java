// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WriteResult.TestScopeResult;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;

/**
 * A change of one rule of a test scope looks only at the cases that the rule matches. After every change the stored scope is the
 * one that all its rules give over all the cases of the milestone.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class TestScopeRuleChangeTest {

    private static final String MILESTONE = "15.1.0";
    private static final int STEPS = 40;

    private record Kase(String id, String kind, Set<String> tags, boolean linked) {
    }

    private record Rule(int no, TestSelectorMode mode, TestPatternKind kind, String pattern) {

        private boolean matches(Kase c) {
            return switch (kind) {
                case CASE -> Objects.equals(c.id(), pattern);
                case TAG -> c.tags().contains(pattern);
                case KIND -> Objects.equals(c.kind(), pattern);
            };
        }
    }

    private static Kase newCase(Scenario s, String kind, List<String> tags, boolean linked) {
        String id = s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(),
                s.projectId(), null, null, kind, "case", "purpose", null, null, null, null, null, null, null, tags, null, null,
                linked ? List.of(MILESTONE) : List.of(), null, Scenario.REASON)).id();
        return new Kase(id, kind, Set.copyOf(tags), linked);
    }

    /** Cases of two kinds with no, one or both of two tags, all of them met, and one that is not in the milestone. */
    private static List<Kase> metCases(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        List.of("a", "b", "none").forEach(name -> TestRuns.tag(s, name));
        List<Kase> cases = List.of(newCase(s, "UNIT", List.of("A"), true), newCase(s, "UNIT", List.of("A", "B"), true),
                newCase(s, "UNIT", List.of(), true), newCase(s, "INT", List.of("B"), true),
                newCase(s, "INT", List.of("A", "B"), true), newCase(s, "UNIT", List.of("A"), false));
        List<ResultInput> passes = cases.stream().filter(Kase::linked)
                .map(c -> new ResultInput(c.id(), "PASS", null, null, 1L, null, null)).toList();
        s.bean(TestSyncService.class).results(Scenario.AUTHOR, new TestResultsCommand(Scenario.uuid(), s.projectId(), null,
                MILESTONE, null, "linux", passes, Scenario.REASON));
        return cases;
    }

    private static String task(Scenario s) {
        return s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("scoped work")), Scenario.REASON, MILESTONE)).id();
    }

    private static TestScopeResult change(Scenario s, BatchOpInput.TestScope op) {
        return (TestScopeResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(op))
                .results().getFirst();
    }

    private static BatchOpInput.TestScope removal(Scenario s, String task, int selectorNo) {
        return new BatchOpInput.TestScope(s.projectId(), "task", task, "remove", null, null, null, null, null, selectorNo,
                Scenario.REASON);
    }

    private static Set<String> stored(Scenario s, String task) {
        return s.bean(TestScopeRepository.class).members(new TestScopeRepository.Owner("TASK", task));
    }

    /** The scope of the rules, computed over all the cases. */
    private static Set<String> wholeScope(List<Rule> rules, List<Kase> cases) {
        return cases.stream().filter(Kase::linked)
                .filter(c -> rules.stream().anyMatch(r -> r.mode() == TestSelectorMode.INCLUDE && r.matches(c)))
                .filter(c -> rules.stream().noneMatch(r -> r.mode() == TestSelectorMode.EXCLUDE && r.matches(c)))
                .map(Kase::id).collect(Collectors.toSet());
    }

    /** A rule of any mode and kind; the patterns overlap, so most cases are matched by several rules. */
    private static Rule anyRule(Random random, int no, List<Kase> cases) {
        TestSelectorMode mode = random.nextInt(3) == 0 ? TestSelectorMode.EXCLUDE : TestSelectorMode.INCLUDE;
        return switch (random.nextInt(3)) {
            case 0 -> new Rule(no, mode, TestPatternKind.CASE, cases.get(random.nextInt(cases.size())).id());
            case 1 -> new Rule(no, mode, TestPatternKind.TAG, List.of("A", "B", "NONE").get(random.nextInt(3)));
            default -> new Rule(no, mode, TestPatternKind.KIND, List.of("UNIT", "INT").get(random.nextInt(2)));
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10016")
    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3, 4})
    @DisplayName("rules of every mode and kind added and removed in any order leave the scope that all the rules give over all the cases")
    void anyOrderOfChanges(long seed, Scenario s) {
        List<Kase> cases = metCases(s);
        String task = task(s);
        Random random = new Random(seed);
        List<Rule> rules = new ArrayList<>();
        for (int step = 0; step < STEPS; step++) {
            Set<String> before = wholeScope(rules, cases);
            List<Rule> after = new ArrayList<>(rules);
            boolean removes = !rules.isEmpty() && random.nextInt(5) < 2;
            Rule rule = removes ? rules.get(random.nextInt(rules.size()))
                    : anyRule(random, rules.stream().mapToInt(Rule::no).max().orElse(0) + 1, cases);
            BatchOpInput.TestScope op = removes ? removal(s, task, rule.no())
                    : TestRuns.rule(s, "task", task, rule.mode().name(), rule.kind().name(), rule.pattern());
            if (removes) {
                after.remove(rule);
            } else {
                after.add(rule);
            }
            Set<String> wanted = wholeScope(after, cases);
            String at = "seed %d, step %d, %s %s of %s".formatted(seed, step, removes ? "without" : "with", rule, rules);
            if (!before.isEmpty() && wanted.isEmpty()) {
                ValidationIssue refused = Expect.firstIssue(Expect.failure(() -> change(s, op),
                        ValidationCode.VALIDATION_FAILED));
                assertThat(refused.reason()).as(at).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);
                assertThat(refused.reasonArgs()).as(at).containsExactly("0", Integer.toString(before.size()), "0");
            } else {
                TestScopeResult result = change(s, op);
                Set<String> gone = new HashSet<>(before);
                gone.removeAll(wanted);
                assertThat(result.selectorNo()).as(at).isEqualTo(rule.no());
                assertThat(result.members()).as(at).isEqualTo(wanted.size());
                assertThat(result.left()).as(at).isEqualTo(gone.size());
                rules = after;
            }
            assertThat(stored(s, task)).as(at).isEqualTo(wholeScope(rules, cases));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10017")
    @Test
    @DisplayName("a case that two rules include stays until both are gone, and one that two rules exclude stays out until both are gone")
    void aCaseOfSeveralRules(Scenario s) {
        List<Kase> cases = metCases(s);
        String task = task(s);
        String both = cases.get(1).id();
        String keeps = cases.get(3).id();
        change(s, TestRuns.rule(s, "task", task, null, "CASE", keeps));
        change(s, TestRuns.rule(s, "task", task, null, "CASE", both));
        change(s, TestRuns.rule(s, "task", task, null, "CASE", both));

        assertThat(change(s, removal(s, task, 2)).left()).isZero();
        assertThat(stored(s, task)).containsExactlyInAnyOrder(keeps, both);

        change(s, TestRuns.rule(s, "task", task, "EXCLUDE", "TAG", "A"));
        change(s, TestRuns.rule(s, "task", task, "EXCLUDE", "KIND", "UNIT"));
        assertThat(stored(s, task)).containsExactly(keeps);
        change(s, removal(s, task, 4));
        assertThat(stored(s, task)).containsExactly(keeps);
        change(s, removal(s, task, 5));
        assertThat(stored(s, task)).containsExactlyInAnyOrder(keeps, both);

        assertThat(change(s, removal(s, task, 3)).left()).isEqualTo(1);
        assertThat(stored(s, task)).containsExactly(keeps);
    }
}
