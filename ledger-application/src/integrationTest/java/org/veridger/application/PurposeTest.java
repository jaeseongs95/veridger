// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.veridger.testing.Refusals.refusal;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.tests.PurposeChecks;
import org.veridger.application.tests.PurposeChecks.Check;
import org.veridger.application.tests.PurposeChecks.PurposeCheck;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WriteResult.PurposeResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.PurposeRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.PurposeState;
import org.veridger.domain.rule.TestStanding;

/**
 * The purposes of a project: what the product must let its users do. An agent proposes one, the owner confirms it, and only then
 * is it a standard; where it stands in a milestone only its end-to-end test cases tell.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class PurposeTest {

    private static final String MILESTONE = "18.7.0";

    private static PurposeResult propose(Scenario s, String actor, @Nullable String id, String action, @Nullable String text) {
        Long version = id == null ? null : purposeOf(s, id).version();
        return (PurposeResult) s.bean(BatchService.class).batch(actor, Scenario.uuid(), List.of(new BatchOpInput.Purpose(
                s.projectId(), action, id, text, version, Scenario.REASON))).results().getFirst();
    }

    private static PurposeRepository.Purpose purposeOf(Scenario s, String id) {
        return s.bean(PurposeRepository.class).find(id).orElseThrow();
    }

    private static String milestoneId(Scenario s) {
        return s.bean(MilestoneRepository.class).find(s.projectId(), MILESTONE).orElseThrow().id();
    }

    private static List<PurposeCheck> checks(Scenario s) {
        return s.bean(PurposeChecks.class).ofMilestone(s.projectId(), milestoneId(s));
    }

    /** A case of this kind, with these tags, in the milestone or in none. */
    private static String testCase(Scenario s, String kind, String title, List<String> tags, boolean inMilestone) {
        return s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(),
                null, null, kind, title, null, "Verify " + title, null, null, null, null, null, null, null, tags, null, null,
                inMilestone ? List.of(MILESTONE) : List.of(), Scenario.REASON)).id();
    }

    private static void linkTo(Scenario s, String purpose, String caseId) {
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestLink(s.projectId(), "purpose",
                purpose, "add", null, null, null, "CASE", caseId, null, null, Scenario.REASON)));
    }

    /** Uploads one run of the CI made on {@code commit} with these results. */
    private static void ranOn(Scenario s, String commit, List<String> caseIds) {
        CiCaller ci = TestRuns.ci(s, commit);
        s.bean(TestSyncService.class).resultsAsCi(ci, new TestResultsCommand(UUID.randomUUID().toString(), s.projectId(),
                milestoneId(s), null, "ci-" + UUID.randomUUID(), "ci", caseIds.stream().map(id -> TestRuns.result(id, "PASS"))
                        .toList(), Scenario.REASON));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10391")
    @Test
    @DisplayName("a purpose that an agent proposes is no standard until the owner confirms it; a new text or the retirement of a "
            + "confirmed one waits for the owner as well, only the owner decides, a retired purpose takes nothing, and each change "
            + "is one history row")
    void aPurposeIsAStandardOnceTheOwnerConfirmsIt(Scenario s) {
        s.ensureMilestone(MILESTONE);
        PurposeResult proposed = propose(s, Scenario.AUTHOR, null, "propose", "Buyers pay");
        String id = proposed.id();
        assertThat(id).isEqualTo(s.code() + "-P-0001");
        assertThat(proposed.state()).isEqualTo("PROPOSED");
        assertThat(checks(s)).as("a proposal is no standard").isEmpty();
        Expect.fails(() -> propose(s, s.actorWith("test_scope"), null, "propose", "Buyers haggle"), TrustCode.SESSION_NOT_GRANTED);
        assertThatThrownBy(() -> propose(s, Scenario.AUTHOR, id, "confirm", null))
                .satisfies(refusal("ops[0].action", ValidationReason.OWNER_ONLY, "confirm"));

        RecordLinksTest.ownerDecides(s, id, "confirm");
        assertThat(purposeOf(s, id).state()).isEqualTo(PurposeState.CONFIRMED);
        assertThat(s.ownerAuditCountForSubject(id)).isEqualTo(1);
        assertThat(checks(s)).extracting(c -> c.purpose().id()).containsExactly(id);

        propose(s, Scenario.AUTHOR, id, "propose", "Buyers pay by card");
        assertThat(purposeOf(s, id)).extracting(PurposeRepository.Purpose::text, PurposeRepository.Purpose::proposedText)
                .containsExactly("Buyers pay", "Buyers pay by card");
        RecordLinksTest.ownerDecides(s, id, "confirm");
        assertThat(purposeOf(s, id)).extracting(PurposeRepository.Purpose::text, PurposeRepository.Purpose::proposedText)
                .containsExactly("Buyers pay by card", null);

        propose(s, Scenario.AUTHOR, id, "propose_retire", null);
        RecordLinksTest.ownerDecides(s, id, "refuse");
        assertThat(purposeOf(s, id)).extracting(PurposeRepository.Purpose::state, PurposeRepository.Purpose::proposedText)
                .containsExactly(PurposeState.CONFIRMED, null);
        propose(s, Scenario.AUTHOR, id, "propose_retire", null);
        RecordLinksTest.ownerDecides(s, id, "confirm");
        assertThat(purposeOf(s, id).state()).isEqualTo(PurposeState.RETIRED);
        assertThat(checks(s)).isEmpty();
        Expect.fails(() -> propose(s, Scenario.AUTHOR, id, "propose", "Buyers pay again"), TransitionCode.TRANSITION_INVALID);

        assertThat(s.history(HistoryEntity.PURPOSE, id)).extracting(HistoryEntry::op).containsExactly(HistoryOp.CREATE,
                HistoryOp.EDIT, HistoryOp.EDIT, HistoryOp.EDIT, HistoryOp.EDIT, HistoryOp.EDIT, HistoryOp.EDIT, HistoryOp.EDIT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10392")
    @Test
    @DisplayName("only the end-to-end cases of the milestone tell where a purpose stands; other cases that pass are listed for "
            + "reference, and the purposes that are not checked come first")
    void onlyEndToEndCasesCheckAPurpose(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String unitOnly = RecordLinksTest.purpose(s, "Unit tests only");
        String failing = RecordLinksTest.purpose(s, "A failing flow");
        String idle = RecordLinksTest.purpose(s, "A flow not run");
        String checked = RecordLinksTest.purpose(s, "A passing flow");
        String elsewhere = RecordLinksTest.purpose(s, "A flow of another milestone");
        linkTo(s, unitOnly, testCase(s, "UNIT", "pu::unit", List.of(), true));
        linkTo(s, failing, testCase(s, "E2E", "pu::failing", List.of(), true));
        linkTo(s, idle, testCase(s, "E2E", "pu::idle", List.of(), true));
        linkTo(s, checked, testCase(s, "E2E", "pu::passing", List.of(), true));
        linkTo(s, checked, testCase(s, "UNIT", "pu::unit-failing", List.of(), true));
        linkTo(s, elsewhere, testCase(s, "E2E", "pu::elsewhere", List.of(), false));
        TestRuns.publish(s, MILESTONE, "PASS", "pu::unit", "pu::passing");
        TestRuns.publish(s, MILESTONE, "FAIL", "pu::failing", "pu::unit-failing");

        List<PurposeCheck> shown = checks(s);
        assertThat(shown).extracting(c -> c.purpose().id(), PurposeCheck::standing).containsExactly(
                tuple(unitOnly, PurposeChecks.Standing.NO_TEST),
                tuple(elsewhere, PurposeChecks.Standing.NO_TEST),
                tuple(failing, PurposeChecks.Standing.FAILED),
                tuple(idle, PurposeChecks.Standing.NOT_RUN),
                tuple(checked, PurposeChecks.Standing.CHECKED));
        PurposeCheck ofChecked = shown.getLast();
        assertThat(ofChecked.endToEnd()).extracting(Check::title).containsExactly("pu::passing");
        assertThat(ofChecked.reference()).extracting(Check::title, Check::standing)
                .containsExactly(tuple("pu::unit-failing", TestStanding.FAIL));
        assertThat(shown.getFirst().reference()).extracting(Check::standing).containsExactly(TestStanding.MET);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10393")
    @Test
    @DisplayName("each end-to-end case of a purpose shows whether it tries a way around it, and the commit and time of its latest "
            + "result, marked when that commit is not the one of the latest run of the milestone")
    void aPurposeShowsHowItsCasesRan(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String purpose = RecordLinksTest.purpose(s, "Only buyers who paid get the goods");
        String flow = testCase(s, "E2E", "pb::flow", List.of(), true);
        String bypass = testCase(s, "E2E", "pb::bypass", List.of(TestRuns.tag(s, PurposeChecks.BYPASS)), true);
        linkTo(s, purpose, flow);
        linkTo(s, purpose, bypass);
        String first = "1111111111111111111111111111111111111111";
        String second = "2222222222222222222222222222222222222222";
        ranOn(s, first, List.of(flow, bypass));
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        ranOn(s, second, List.of(flow));

        PurposeCheck shown = checks(s).getFirst();
        assertThat(shown.standing()).isEqualTo(PurposeChecks.Standing.CHECKED);
        assertThat(shown.endToEnd()).extracting(Check::caseId, Check::bypass, Check::commit, Check::otherCommit).containsExactly(
                tuple(flow, false, second, false),
                tuple(bypass, true, first, true));
        assertThat(shown.endToEnd()).allSatisfy(check -> assertThat(check.at()).isNotNull());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10480")
    @Test
    @DisplayName("a case is marked as of another commit only when the latest run of the milestone has a commit to compare with: after a run without one, nothing is marked")
    void aRunWithoutACommitMarksNothing(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String purpose = RecordLinksTest.purpose(s, "Only buyers who paid get the goods");
        String flow = testCase(s, "E2E", "pn::flow", List.of(), true);
        testCase(s, "E2E", "pn::other", List.of(), true);
        linkTo(s, purpose, flow);
        String first = "3333333333333333333333333333333333333333";
        ranOn(s, first, List.of(flow));
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        TestRuns.publish(s, MILESTONE, "PASS", "pn::other");

        assertThat(checks(s).getFirst().endToEnd()).extracting(Check::caseId, Check::commit, Check::otherCommit)
                .containsExactly(tuple(flow, first, false));
    }
}
