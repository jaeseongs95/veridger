// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Objects;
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
import org.veridger.application.write.BatchResult;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WriteResult.LinkResult;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.testing.TestOwners;

/** The links between test cases and the specifications they check: who writes them, what ends them, and what a reader sees. */
@VeridgerKind("INT")
@LedgerServiceTest
class TestCaseSpecLinkTest {

    private static final String MILESTONE = "15.1.0";

    private static LinkResult link(Scenario s, String actor, String caseId, String specId, boolean remove) {
        return s.bean(LinkService.class).link(actor, new LinkCommand(Scenario.uuid(), "test_case_spec", caseId, specId,
                Scenario.REASON, remove));
    }

    private static List<String> specsOf(Scenario s, String caseId) {
        return Objects.requireNonNull(s.bean(TestReadService.class).read(new TestReadService.Query(s.projectId(), null, null,
                "case", caseId, null, null, null, null)).testCase()).specIds();
    }

    private static List<SpecCase> casesOf(Scenario s, String specId) {
        return s.bean(DetailService.class).spec(specId).testCases();
    }

    private static HistoryEntry lastChange(Scenario s, String caseId) {
        return s.bean(HistoryRepository.class).findByEntityAndEntityIdOrderById(HistoryEntity.TEST_CASE, caseId).getLast();
    }

    private static TestCaseSaveCommand newCaseOf(Scenario s, String... specIds) {
        return new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), null, null, "UNIT", "Of a specification", null, "Check it",
                null, null, null, null, null, null, null, null, null, null, null, List.of(specIds), Scenario.REASON);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9911")
    @Test
    @DisplayName("a case and a specification of one project are linked and taken apart with both scopes, each as one history row of the case; a repeated link changes nothing")
    void linkAndUnlink(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String caseId = TestRuns.newCase(s, "a::one").id();
        String specId = s.newSpec("the cart adds").id();

        for (Map.Entry<String, String> granted : Map.of("test_sync", "spec_update", "spec_update", "test_sync").entrySet()) {
            var denied = Expect.failure(() -> link(s, s.actorWith(granted.getKey()), caseId, specId, false),
                    TrustCode.SESSION_NOT_GRANTED);
            assertThat(denied.details()).containsEntry("scope", List.of(granted.getValue()));
        }
        assertThat(specsOf(s, caseId)).isEmpty();

        String actor = s.actorWith("test_sync", "spec_update");
        LinkResult linked = link(s, actor, caseId, specId, false);
        assertThat(linked.removed()).isFalse();
        assertThat(specsOf(s, caseId)).containsExactly(specId);
        assertThat(lastChange(s, caseId).op()).isEqualTo(HistoryOp.LINK);
        Expect.fails(() -> link(s, actor, caseId, specId, false), TransitionCode.NOTHING_CHANGES);

        assertThat(link(s, actor, caseId, specId, true).removed()).isTrue();
        assertThat(specsOf(s, caseId)).isEmpty();
        assertThat(lastChange(s, caseId).op()).isEqualTo(HistoryOp.UNLINK);
        Expect.fails(() -> link(s, actor, caseId, specId, true), TransitionCode.NOTHING_CHANGES);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9912")
    @Test
    @DisplayName("a specification of another project, one that does not exist and one given twice are refused, on a link and on a new case, and no case is written")
    void refusedSpecifications(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String caseId = TestRuns.newCase(s, "a::one").id();
        String specId = s.newSpec("the cart adds").id();
        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "spec");
        Map<String, String> fields = s.specFields("of another project");
        fields.put("project_id", other);
        String foreign = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("spec", null, fields)).id();

        var linked = Expect.failure(() -> link(s, Scenario.AUTHOR, caseId, foreign, false),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(linked).reason()).isEqualTo(ValidationReason.TARGET_IN_OTHER_PROJECT);
        TestSyncService cases = s.bean(TestSyncService.class);
        var created = Expect.failure(() -> cases.saveCase(Scenario.AUTHOR, newCaseOf(s, specId, foreign)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(created).path()).isEqualTo("spec_ids");
        assertThat(Expect.firstIssue(created).reason()).isEqualTo(ValidationReason.TARGET_IN_OTHER_PROJECT);
        var twice = Expect.failure(() -> cases.saveCase(Scenario.AUTHOR, newCaseOf(s, specId, specId)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(twice).reason()).isEqualTo(ValidationReason.LISTED_TWICE);
        Expect.fails(() -> cases.saveCase(Scenario.AUTHOR, newCaseOf(s, s.specId(99))), LookupCode.NOT_FOUND);
        assertThat(s.testCaseCountInProject()).isEqualTo(1);
        assertThat(casesOf(s, specId)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9913")
    @Test
    @DisplayName("a new case takes its specifications, also in one batch with a link of another case")
    void newCaseWithSpecifications(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String first = s.newSpec("the cart adds").id();
        String second = s.newSpec("the cart removes").id();
        TestCaseSaveResult saved = s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, newCaseOf(s, second, first));
        assertThat(specsOf(s, saved.id())).containsExactlyInAnyOrder(first, second);

        BatchResult batch = s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.TestCaseSave(s.projectId(), null, null, "INT", "Batched", null, "Check in a batch", null, null,
                        null, null, null, null, null, null, null, null, null, List.of(first), Scenario.REASON),
                new BatchOpInput.Link("test_case_spec", saved.id(), first, Scenario.REASON, true)));
        String batched = ((TestCaseSaveResult) batch.results().getFirst()).id();
        assertThat(specsOf(s, batched)).containsExactly(first);
        assertThat(specsOf(s, saved.id())).containsExactly(second);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9914")
    @Test
    @DisplayName("a specification that moves to another project loses its cases, with a history row on each of them")
    void aMovedSpecificationLosesItsCases(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String specId = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.create("spec", s.code() + ":MOVES", s.specFields("it moves"))).id();
        String kept = s.newSpec("it stays").id();
        String one = s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, newCaseOf(s, specId, kept)).id();
        String two = s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, newCaseOf(s, specId)).id();
        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "spec");

        s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "spec", specId, 1L,
                Fields.of("project_id", other), Scenario.REASON));

        assertThat(specsOf(s, one)).containsExactly(kept);
        assertThat(specsOf(s, two)).isEmpty();
        assertThat(casesOf(s, specId)).isEmpty();
        assertThat(List.of(one, two)).allSatisfy(caseId -> {
            HistoryEntry unlinked = lastChange(s, caseId);
            assertThat(unlinked.op()).isEqualTo(HistoryOp.UNLINK);
            assertThat(s.changes(Objects.requireNonNull(unlinked.id())).entries().get("spec"))
                    .extracting(Change::before).isEqualTo(specId);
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
            console.changeCaseSpec(TestOwners.OWNER, caseId, specId, false, Scenario.uuid());
        }
        s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(),
                retired, 0L, null, null, null, null, null, null, null, null, null, null, null, null, "RETIRED", null, null,
                null, Scenario.REASON));
        TestRuns.publish(s, MILESTONE, "PASS", "a::met");
        TestRuns.publish(s, MILESTONE, "FAIL", "a::failed");

        String milestoneId = Objects.requireNonNull(s.bean(TestReadService.class).read(new TestReadService.Query(
                s.projectId(), null, MILESTONE, "catalog", null, null, null, null, null)).milestoneId());
        assertThat(casesOf(s, specId)).containsExactly(
                new SpecCase(met, "UNIT", "a::met", "ACTIVE", false,
                        List.of(new CaseStanding(milestoneId, MILESTONE, "MET"))),
                new SpecCase(failed, "UNIT", "a::failed", "ACTIVE", false,
                        List.of(new CaseStanding(milestoneId, MILESTONE, "FAIL"))),
                new SpecCase(planned, "UNIT", "a::planned", "ACTIVE", true, List.of()),
                new SpecCase(retired, "UNIT", "a::retired", "RETIRED", true, List.of()));

        console.changeCaseSpec(TestOwners.OWNER, planned, specId, true, Scenario.uuid());
        assertThat(casesOf(s, specId)).extracting(SpecCase::caseId).containsExactly(met, failed, retired);
    }
}
