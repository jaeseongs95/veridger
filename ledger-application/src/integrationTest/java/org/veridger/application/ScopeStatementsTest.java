// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.TestReadService;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestSyncCommand.TestInput;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.IdOrder;

/** The scopes of a milestone and its unmet cases are read and written by a number of statements that does not grow with them. */
@VeridgerKind("INT")
@LedgerServiceTest
class ScopeStatementsTest {

    private static final String MILESTONE = "18.4.0";

    private static String firstCase(TestInput test) {
        return Objects.requireNonNull(Objects.requireNonNull(test.caseIds()).getFirst());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10768")
    @Test
    @DisplayName("a sync that links a case computes every scope of the milestone again with as many statements for eight tasks as "
            + "for two, and each scope takes the case")
    void aRefreshDoesNotReadOneScopeAtATime(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        List<TestInput> suite = new ArrayList<>(TestRuns.tests(s, "a::1", "a::2"));
        TestRuns.sync(s, MILESTONE, suite);
        List<String> tasks = new ArrayList<>(tasks(s, 2));
        int few = linkOneMore(s, suite, "b::1");

        tasks.addAll(tasks(s, 6));
        int many = linkOneMore(s, suite, "b::2");

        assertThat(many).isEqualTo(few);
        List<String> cases = suite.stream().map(ScopeStatementsTest::firstCase).toList();
        assertThat(tasks).allSatisfy(task -> assertThat(members(s, task)).containsExactlyInAnyOrderElementsOf(cases));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10769")
    @Test
    @DisplayName("a sync that disables a case records who lost it with as many statements for sixteen tasks as for eight, and every "
            + "task that held it shows it as dropped")
    void aLostCaseIsNotReadOneOwnerAtATime(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        List<TestInput> suite = new ArrayList<>(TestRuns.tests(s, "a::1", "a::2", "a::3", "a::4"));
        TestRuns.sync(s, MILESTONE, suite);
        List<String> tasks = new ArrayList<>(tasks(s, 8));
        // a milestone with a case that was lost before costs the reads of those records: both measured syncs start with one
        disable(s, suite, 0);
        int few = disable(s, suite, 1);

        tasks.addAll(tasks(s, 8));
        int many = disable(s, suite, 2);

        assertThat(many).isEqualTo(few);
        String last = firstCase(suite.get(2));
        assertThat(tasks).allSatisfy(task -> assertThat(TestRuns.dropped(s, "TASK", task)).contains(last));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10770")
    @Test
    @DisplayName("the gaps of a milestone come page by page in the order of the numbers, kind by kind and past 9999, with the tally of "
            + "all its cases, and a page takes as many statements for many cases as for few")
    void gapsAreReadPageByPage(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        List<String> unmet = new ArrayList<>(link(s, "UNIT", "u1"));
        s.ctx().jdbc().sql("UPDATE test_case_seq SET next_no = 9998 WHERE project_id = ? AND kind_code = 'UNIT'")
                .param(s.projectId()).update();
        unmet.addAll(link(s, "UNIT", "u2", "u3", "u4"));
        // a first page of the gaps is cases of this kind alone, before and after more cases are linked
        unmet.addAll(link(s, "INT", "i1", "i2", "i3"));
        List<String> met = link(s, "UNIT", "passing");
        TestRuns.publish(s, MILESTONE, "PASS", "passing");
        int few = statementsOfFirstPage(s);

        assertThat(gaps(s)).containsExactlyElementsOf(unmet.stream().sorted(IdOrder.BY_NUMBER).toList())
                .doesNotContainAnyElementsOf(met);
        TestTally tally = page(s, null).tally();
        assertThat(tally).isNotNull();
        assertThat(tally.met()).isEqualTo(met.size());

        link(s, "UNIT", "u5", "u6", "u7", "u8", "u9", "u10");
        link(s, "INT", "i4", "i5", "i6", "i7");
        assertThat(statementsOfFirstPage(s)).isEqualTo(few);
    }

    private static List<String> link(Scenario s, String kind, String... titles) {
        List<BatchOpInput> cases = new ArrayList<>();
        for (String title : titles) {
            cases.add(new BatchOpInput.TestCaseSave(s.projectId(), null, null, kind, title, null, "Verify " + title, null, null,
                    null, null, null, null, null, List.of(), null, null, List.of(MILESTONE), Scenario.REASON));
        }
        return s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), cases).results().stream()
                .map(result -> ((TestCaseSaveResult) result).id()).toList();
    }

    private static TestReadService.View page(Scenario s, @Nullable String cursor) {
        return s.bean(TestReadService.class).read(new TestReadService.Query(s.projectId(), null, MILESTONE, "gaps", null, null,
                null, null, null, null, null, null, null, 2, cursor, null), Set.of(s.projectId()));
    }

    private static List<String> gaps(Scenario s) {
        List<String> out = new ArrayList<>();
        String cursor = null;
        do {
            TestReadService.View page = page(s, cursor);
            assertThat(page.gaps()).isNotNull().hasSizeLessThanOrEqualTo(2);
            page.gaps().forEach(gap -> out.add(gap.caseId()));
            cursor = page.nextCursor();
        } while (cursor != null);
        return out;
    }

    private static int statementsOfFirstPage(Scenario s) {
        s.ctx().spy().clear();
        page(s, null);
        return s.ctx().spy().statements().size();
    }

    /** New tasks of the milestone, each with a rule that takes every unit test of it. */
    private static List<String> tasks(Scenario s, int count) {
        List<String> tasks = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String task = s.bean(SaveService.class).save(Scenario.AUTHOR, SaveCommand.of(Scenario.uuid(), "task", null, 0L,
                    Fields.of(s.taskFields("task " + i)), Scenario.REASON, MILESTONE)).id();
            s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                    List.of(TestRuns.rule(s, "task", task, null, "KIND", "UNIT")));
            tasks.add(task);
        }
        return tasks;
    }

    /** Syncs the suite with one test more, whose case is new, and answers the statements that the sync took. */
    private static int linkOneMore(Scenario s, List<TestInput> suite, String title) {
        suite.addAll(TestRuns.tests(s, title));
        s.ctx().spy().clear();
        TestRuns.sync(s, MILESTONE, suite);
        return s.ctx().spy().statements().size();
    }

    /** Syncs the suite with the test at {@code index} turned off, and answers the statements that the sync took. */
    private static int disable(Scenario s, List<TestInput> suite, int index) {
        TestInput test = suite.get(index);
        suite.set(index, new TestInput(test.name(), test.caseKind(), test.caseIds(), test.framework(), test.path(), true));
        s.ctx().spy().clear();
        TestRuns.sync(s, MILESTONE, suite);
        return s.ctx().spy().statements().size();
    }

    private static Set<String> members(Scenario s, String task) {
        return s.bean(TestScopeRepository.class).members(new TestScopeRepository.Owner("TASK", task));
    }
}
