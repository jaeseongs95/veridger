// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.history.Change;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.TestReadService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.tests.SpecCases.CaseStanding;
import org.veridger.application.tests.SpecCases.SpecCase;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WriteResult.TestLinkResult;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.testing.TestOwners;

/** The links of test cases to the specifications they check: who writes them, what ends them, and what a reader sees. */
@VeridgerKind("INT")
@LedgerServiceTest
class TestCaseSpecLinkTest {

    private static final String MILESTONE = "15.1.0";

    private static TestLinkResult link(Scenario s, String actor, String specId, String caseId, @Nullable Integer item) {
        return (TestLinkResult) s.bean(BatchService.class).batch(actor, Scenario.uuid(), List.of(new BatchOpInput.TestLink(
                s.projectId(), "spec", specId, "add", null, null, null, "CASE", caseId, item, null, Scenario.REASON)))
                .results().getFirst();
    }

    private static void unlinkFirst(Scenario s, String actor, String specId) {
        s.bean(BatchService.class).batch(actor, Scenario.uuid(), List.of(new BatchOpInput.TestLink(
                s.projectId(), "spec", specId, "remove", null, null, null, null, null, null, 1, Scenario.REASON)));
    }

    /** The specifications that a case checks, as the case reads. */
    private static List<String> specsOf(Scenario s, String caseId) {
        return Objects.requireNonNull(s.bean(TestReadService.class).read(TestRuns.query(s.projectId(), null, null, "case", caseId), Set.of()).testCase()).checks().stream()
                .filter(c -> "spec".equals(c.entity())).map(TestReadService.CheckRef::id).toList();
    }

    private static List<SpecCase> casesOf(Scenario s, String specId) {
        return s.bean(DetailService.class).spec(specId).testCases();
    }

    private static HistoryEntry lastChange(Scenario s, String specId) {
        return s.bean(HistoryRepository.class).findByEntityAndEntityIdOrderById(HistoryEntity.TEST_SCOPE, specId).getLast();
    }

    /** A new specification whose acceptance criteria have two items. */
    private String cartSpecWithTwoItems(Scenario s) {
        Map<String, String> fields = s.specFields("the cart");
        fields.put("acceptance_criteria", "- adds an article\n- removes an article\n");
        return s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("spec", null, fields)).id();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9911")
    @Test
    @DisplayName("a case and a specification of one project are linked and taken apart with the grant test_scope, each as one history row of the specification; a repeated link changes nothing")
    void linkAndUnlink(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String caseId = TestRuns.newCase(s, "a::one").id();
        String specId = s.newSpec("the cart adds").id();

        var denied = Expect.failure(() -> link(s, s.actorWith("test_sync", "spec_update"), specId, caseId, null),
                TrustCode.SESSION_NOT_GRANTED);
        assertThat(denied.details()).containsEntry("scope", List.of("test_scope"));
        assertThat(specsOf(s, caseId)).isEmpty();

        String actor = s.actorWith("test_scope");
        TestLinkResult linked = link(s, actor, specId, caseId, null);
        assertThat(linked.linkNo()).isEqualTo(1);
        assertThat(linked.milestoneId()).as("a specification has no test scope").isNull();
        assertThat(specsOf(s, caseId)).containsExactly(specId);
        assertThat(s.changes(Objects.requireNonNull(lastChange(s, specId).id())).entries().get("link")).extracting(Change::after)
                .isEqualTo("#1 INCLUDE CASE " + caseId);
        Expect.fails(() -> link(s, actor, specId, caseId, null), TransitionCode.NOTHING_CHANGES);

        unlinkFirst(s, actor, specId);
        assertThat(specsOf(s, caseId)).isEmpty();
        assertThat(s.changes(Objects.requireNonNull(lastChange(s, specId).id())).entries().get("link")).extracting(Change::before)
                .isEqualTo("#1 INCLUDE CASE " + caseId);
        Expect.fails(() -> unlinkFirst(s, actor, specId), LookupCode.NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9912")
    @Test
    @DisplayName("a specification of another project, one that does not exist, a case that does not exist, a rule or a milestone on a specification and the old link kind are refused, and no link is written")
    void refusedLinks(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String caseId = TestRuns.newCase(s, "a::one").id();
        String specId = s.newSpec("the cart adds").id();
        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "spec");
        Map<String, String> fields = s.specFields("of another project");
        fields.put("project_id", other);
        String foreign = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("spec", null, fields)).id();

        var elsewhere = Expect.failure(() -> link(s, Scenario.AUTHOR, foreign, caseId, null), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(elsewhere).reason()).isEqualTo(ValidationReason.TARGET_IN_OTHER_PROJECT);
        Expect.fails(() -> link(s, Scenario.AUTHOR, s.specId(99), caseId, null), LookupCode.NOT_FOUND);
        Expect.fails(() -> link(s, Scenario.AUTHOR, specId, s.code() + "-TC-UNIT-9999", null), LookupCode.NOT_FOUND);
        BatchService batch = s.bean(BatchService.class);
        var rule = Expect.failure(() -> batch.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(TestRuns.rule(s, "spec", specId,
                null, "TAG", "a"))), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(rule).path()).endsWith("kind");
        assertThat(Expect.firstIssue(rule).reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);
        var milestone = Expect.failure(() -> batch.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestLink(
                s.projectId(), "spec", specId, "add", null, MILESTONE, null, "CASE", caseId, null, null, Scenario.REASON))),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(milestone).reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);
        var oldKind = Expect.failure(() -> s.bean(LinkService.class).link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(),
                "test_case_spec", caseId, specId, Scenario.REASON, false)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(oldKind).path()).isEqualTo("kind");
        assertThat(Expect.firstIssue(oldKind).reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE);
        assertThat(casesOf(s, specId)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9913")
    @Test
    @DisplayName("a link names the item of the acceptance criteria that its case checks, by its number; an item that is not there is not found")
    void aLinkNamesAnItem(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String specId = cartSpecWithTwoItems(s);
        String adds = TestRuns.newCase(s, "a::adds").id();
        String removes = TestRuns.newCase(s, "a::removes").id();

        link(s, Scenario.AUTHOR, specId, adds, 1);
        link(s, Scenario.AUTHOR, specId, removes, 2);
        Expect.fails(() -> link(s, Scenario.AUTHOR, specId, removes, 3), LookupCode.NOT_FOUND);

        assertThat(casesOf(s, specId)).extracting(SpecCase::caseId, SpecCase::itemNo, SpecCase::itemText, SpecCase::recheck)
                .containsExactly(tuple(adds, 1, "adds an article", false), tuple(removes, 2, "removes an article", false));
        // the same case may check a second item: it is another link
        link(s, Scenario.AUTHOR, specId, adds, 2);
        assertThat(casesOf(s, specId)).hasSize(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9914")
    @Test
    @DisplayName("a specification that moves to another project loses its links, with a history row of each in the project it leaves")
    void aMovedSpecificationLosesItsLinks(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String specId = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.create("spec", s.code() + ":MOVES", s.specFields("it moves"))).id();
        String kept = s.newSpec("it stays").id();
        String one = TestRuns.newCase(s, "a::one").id();
        String two = TestRuns.newCase(s, "a::two").id();
        link(s, Scenario.AUTHOR, specId, one, null);
        link(s, Scenario.AUTHOR, specId, two, null);
        link(s, Scenario.AUTHOR, kept, one, null);
        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "spec");

        s.bean(SaveService.class).save(Scenario.AUTHOR, SaveCommand.of(Scenario.uuid(), "spec", specId, 1L,
                Fields.of("project_id", other), Scenario.REASON));

        assertThat(specsOf(s, one)).containsExactly(kept);
        assertThat(specsOf(s, two)).isEmpty();
        assertThat(casesOf(s, specId)).isEmpty();
        List<HistoryEntry> ended = s.bean(HistoryRepository.class).findByEntityAndEntityIdOrderById(HistoryEntity.TEST_SCOPE,
                specId);
        assertThat(ended.subList(ended.size() - 2, ended.size())).allSatisfy(row -> {
            assertThat(row.projectId()).isEqualTo(s.projectId());
            assertThat(s.changes(Objects.requireNonNull(row.id())).entries().get("link").after()).isNull();
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9915")
    @Test
    @DisplayName("a specification shows its cases with where they stand in each milestone and whether a test is linked; a retired case counts in none; the owner links and unlinks in the console")
    void aSpecificationShowsItsCases(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String specId = s.newSpec("the cart adds").id();
        TestRuns.sync(s, MILESTONE, "a::met", "a::failed");
        String met = TestRuns.caseId(s, "a::met");
        String failed = TestRuns.caseId(s, "a::failed");
        String planned = TestRuns.newCase(s, "a::planned").id();
        String retired = TestRuns.newCase(s, "a::retired").id();
        ConsoleTestService console = s.bean(ConsoleTestService.class);
        for (String caseId : List.of(met, failed, planned, retired)) {
            console.changeCaseSpec(TestOwners.OWNER, caseId, specId, null, false, Scenario.uuid());
        }
        s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(),
                retired, 0L, null, null, null, null, null, null, null, null, null, null, null, null, "RETIRED", null, null, Scenario.REASON));
        TestRuns.publish(s, MILESTONE, "PASS", "a::met");
        TestRuns.publish(s, MILESTONE, "FAIL", "a::failed");

        String milestoneId = Objects.requireNonNull(s.bean(TestReadService.class).read(TestRuns.query(s.projectId(), null, MILESTONE, "catalog", null), Set.of()).milestoneId());
        assertThat(casesOf(s, specId)).containsExactly(
                new SpecCase(1, met, "UNIT", "a::met", "ACTIVE", false, null, null, false,
                        List.of(new CaseStanding(milestoneId, MILESTONE, "MET"))),
                new SpecCase(2, failed, "UNIT", "a::failed", "ACTIVE", false, null, null, false,
                        List.of(new CaseStanding(milestoneId, MILESTONE, "FAIL"))),
                new SpecCase(3, planned, "UNIT", "a::planned", "ACTIVE", true, null, null, false, List.of()),
                new SpecCase(4, retired, "UNIT", "a::retired", "RETIRED", true, null, null, false, List.of()));

        console.changeCaseSpec(TestOwners.OWNER, planned, specId, 3, true, Scenario.uuid());
        assertThat(casesOf(s, specId)).extracting(SpecCase::caseId).containsExactly(met, failed, retired);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10810")
    @Test
    @DisplayName("a case of two milestones stands in each by the results of that milestone, and a case of one of them only in that one")
    void aSpecificationShowsEachMilestoneByItsOwnResults(Scenario s) {
        String next = "99.0.0";
        TestRuns.enable(s, MILESTONE);
        s.ensureMilestone(next);
        String specId = s.newSpec("the cart adds").id();
        TestRuns.sync(s, MILESTONE, "a::both", "a::first");
        TestRuns.sync(s, next, "a::both");
        ConsoleTestService console = s.bean(ConsoleTestService.class);
        for (String title : List.of("a::both", "a::first")) {
            console.changeCaseSpec(TestOwners.OWNER, TestRuns.caseId(s, title), specId, null, false, Scenario.uuid());
        }
        TestRuns.publish(s, MILESTONE, "PASS", "a::both", "a::first");
        TestRuns.publish(s, next, "FAIL", "a::both");

        List<SpecCase> cases = casesOf(s, specId);

        assertThat(cases.get(0).standings()).extracting(CaseStanding::milestone, CaseStanding::standing)
                .containsExactlyInAnyOrder(tuple(MILESTONE, "MET"), tuple(next, "FAIL"));
        assertThat(cases.get(1).standings()).extracting(CaseStanding::milestone, CaseStanding::standing)
                .containsExactly(tuple(MILESTONE, "MET"));
    }
}
