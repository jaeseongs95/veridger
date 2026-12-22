// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.TestCaseV17Backfill;
import org.veridger.application.read.TestReadService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchResult;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ConsoleTestCaseOperation.EditCaseCommand;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestMilestones;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.CaseInput;
import org.veridger.application.write.TestSyncCommand.RenameInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WriteResult.LinkResult;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.TestCaseKey;
import org.veridger.domain.value.TestCaseText;
import org.veridger.testing.TestOwners;

/**
 * End-to-end PG18 tests for v17.0.0 project-owned test case catalog features: {@code TestCaseSaveOperation},
 * multi-milestone {@code test_case_milestone} linkage and {@code linked_seq} stale-result guards, Anti-Gaming hard
 * refusals with admin console overrides, {@code CommonCodeService} {@code TEST_CASE_KIND} and reserved link token
 * validation, and {@code TestCaseV17Backfill} classification and idempotency.
 */
@LedgerServiceTest
class TestCaseV17Test {

    private static final String MS1 = "17.0.0";
    private static final String MS2 = "17.1.0";

    private static void enable(Scenario s) {
        s.bean(ProjectAttributeService.class).set(s.projectId(),
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        s.grant(Scenario.AUTHOR, s.projectId(), "test_sync", "test_upload", "test_scope");
        s.grant(Scenario.REVIEWER, s.projectId(), "test_review");
        s.ensureMilestone(MS1);
        s.ensureMilestone(MS2);
    }

    private static String milestoneId(Scenario s, String name) {
        return s.bean(MilestoneService.class).list(s.projectId(), true).stream()
                .filter(m -> name.equals(m.name())).findFirst().orElseThrow().id();
    }

    private static String taskIn(Scenario s, String milestone) {
        return s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("v17 scoped task")), Scenario.REASON, milestone)).id();
    }

    private static void pass(Scenario s, String testRef) {
        s.bean(TestSyncService.class).results(Scenario.AUTHOR, new TestResultsCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MS1, null, "linux",
                List.of(new ResultInput(null, testRef, "PASS", false, 1, 10L, null)), Scenario.REASON));
    }

    private static TestCaseRepository.Case retainedCase(Scenario s) {
        return s.bean(TestCaseRepository.class)
                .findByRefHash(s.projectId(), TestCaseKey.of("cap::retain", "test_ref").hash()).orElseThrow();
    }

    /** The stored tags of the case after a sync that gives these tags. */
    private static @Nullable String syncedTags(Scenario s, @Nullable List<String> tags) {
        s.bean(TestSyncService.class).sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(), s.projectId(), null, MS1,
                null, null, false,
                List.of(new CaseInput("UNIT", "cap::retain", "Retain title 2", "Retain purpose 2",
                        null, null, null, null, null, null, tags, false)),
                List.of(), null, Scenario.REASON));
        return retainedCase(s).tags();
    }

    /** The stored tags of the case after a save that gives these tags and another title. */
    private static @Nullable String savedTags(Scenario s, @Nullable List<@Nullable String> tags) {
        TestCaseRepository.Case before = retainedCase(s);
        s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(),
                before.id(), before.version(), null, before.title() + "+", null, null, null, null, null, null,
                null, null, tags, null, null, null, Scenario.REASON));
        return retainedCase(s).tags();
    }

    @Test
    @DisplayName("V17-01: TestCaseSaveOperation creates manual and automated cases, enforces optimistic lock and immutable kind, clears optional fields, and preserves ledger IDs in QA prose")
    void testCaseSaveCreateEditAndProsePreservation(Scenario s) {
        enable(s);
        TestSyncService sync = s.bean(TestSyncService.class);
        TestCaseRepository caseRepo = s.bean(TestCaseRepository.class);
        TestReadService reads = s.bean(TestReadService.class);

        String issueRef = s.issueId(1);
        String specRef = s.specId(2);

        // 1. Create manual case (test_ref=null) with ledger IDs preserved in QA prose
        TestCaseSaveResult manual = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "MANUAL",
                "Verify fix for " + issueRef,
                "Validates requirement from " + specRef + " against " + issueRef,
                "User signed in per " + specRef,
                "1. Open detail for " + issueRef + "\n2. Verify state",
                "Banner references " + specRef + " cleanly",
                "P1", null, null, null, List.of("qa", "manual"), null,
                null, List.of(MS1), Scenario.REASON));
        assertThat(manual.id()).isEqualTo(s.code() + "-TC-MANUAL-0001");
        assertThat(manual.kind()).isEqualTo("MANUAL");
        assertThat(manual.state()).isEqualTo("ACTIVE");
        assertThat(manual.version()).isZero();
        assertThat(manual.milestoneIds()).containsExactly(milestoneId(s, MS1));

        TestCaseRepository.Case manualRow = caseRepo.findCase(s.projectId(), manual.id()).orElseThrow();
        assertThat(manualRow.testRef()).isNull();
        assertThat(manualRow.testRefHash()).isNull();
        assertThat(manualRow.testRefKey()).isEqualTo(TestCaseText.manualRefKey(manual.id()));
        assertThat(manualRow.title()).contains(issueRef);
        assertThat(manualRow.purpose()).contains(specRef).contains(issueRef);
        assertThat(manualRow.preconditions()).contains(specRef);
        assertThat(manualRow.steps()).contains(issueRef);
        assertThat(manualRow.expectedResult()).contains(specRef);
        assertThat(manualRow.tags()).isEqualTo("manual,qa");

        // 2. An automated case (with test_ref) is stored; a duplicate test_ref and one that is a ledger id are refused
        TestCaseSaveResult auto = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT",
                "Auth token refresh unit test",
                "Ensures token refresh rejects revoked sessions",
                null, null, null, "P2", "auth::tokenRefresh", "junit",
                "src/test/AuthTokenTest.java", List.of("auth", "smoke"), null,
                null, null, Scenario.REASON));
        assertThat(auto.id()).isEqualTo(s.code() + "-TC-UNIT-0001");
        assertThat(auto.milestoneIds()).isEmpty();

        Expect.fails(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT",
                "Duplicate ref", "Should fail", null, null, null, null, "auth::tokenRefresh", "junit",
                null, null, null, null, null, Scenario.REASON)), ConflictCode.DUPLICATE_KEY);

        var badRef = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT",
                "Ledger id ref", "Should fail", null, null, null, null, "auth::" + issueRef, "junit",
                null, null, null, null, null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(badRef).reason()).isEqualTo(ValidationReason.TEST_KEY_LEDGER_ID);

        // 3. Edit guards: missing expected_version, wrong expected_version, immutable kind, blank title/purpose
        var missingVer = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), manual.id(), null, null, "New title", null, null, null, null,
                null, null, null, null, null, null, null, null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(missingVer).reason()).isEqualTo(ValidationReason.REQUIRED);

        Expect.fails(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), manual.id(), 99L, null, "New title", null, null, null, null,
                null, null, null, null, null, null, null, null, Scenario.REASON)), ConflictCode.VERSION_CONFLICT);

        var immutableKind = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), manual.id(), 0L, "UNIT", null, null, null, null, null,
                null, null, null, null, null, null, null, null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(immutableKind).reason()).isEqualTo(ValidationReason.NOT_AN_EDITABLE_FIELD_OF);

        // An edit checks the form of a given kind before it compares it, as a create and a sync do
        var lowerKind = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), manual.id(), 0L, "manual", null, null, null, null, null,
                null, null, null, null, null, null, null, null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(lowerKind).reason()).isEqualTo(ValidationReason.TEST_CASE_KIND_FORMAT);

        Expect.fails(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), manual.id(), 0L, null, "   ", null, null, null, null,
                null, null, null, null, null, null, null, null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);

        // 4. Edit preserving null fields, clearing optional fields with "", and keeping ledger IDs in edited prose
        TestCaseSaveResult editedManual = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), manual.id(), 0L, null,
                null, "Updated purpose tracking " + issueRef + " and " + specRef,
                "", "", "", "", null, null, null, List.of(), null,
                null, null, Scenario.REASON));
        assertThat(editedManual.version()).isEqualTo(1L);
        TestCaseRepository.Case afterManual = caseRepo.findCase(s.projectId(), manual.id()).orElseThrow();
        assertThat(afterManual.title()).isEqualTo("Verify fix for " + issueRef);
        assertThat(afterManual.purpose()).isEqualTo("Updated purpose tracking " + issueRef + " and " + specRef);
        assertThat(afterManual.preconditions()).isNull();
        assertThat(afterManual.steps()).isNull();
        assertThat(afterManual.expectedResult()).isNull();
        assertThat(afterManual.priority()).isNull();
        assertThat(afterManual.tags()).isNull();

        // Clearing test_ref on an unlinked automated case switches test_ref_key back to manual:<id>
        TestCaseSaveResult clearedAuto = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), auto.id(), 0L, null, null, null, null, null, null,
                null, "", "", "", List.of(), null, null, null, Scenario.REASON));
        assertThat(clearedAuto.version()).isEqualTo(1L);
        TestCaseRepository.Case afterAuto = caseRepo.findCase(s.projectId(), auto.id()).orElseThrow();
        assertThat(afterAuto.testRef()).isNull();
        assertThat(afterAuto.testRefKey()).isEqualTo(TestCaseText.manualRefKey(auto.id()));
        assertThat(afterAuto.framework()).isNull();
        assertThat(afterAuto.sourcePath()).isNull();

        // 5. Read via TestReadService (case and filtered catalog views)
        TestReadService.View single = reads.read(new TestReadService.Query(s.projectId(), null, null, "case",
                manual.id(), null, null, null, null));
        var singleCase = Objects.requireNonNull(single.testCase());
        assertThat(singleCase.id()).isEqualTo(manual.id());
        assertThat(singleCase.milestoneIds()).containsExactly(milestoneId(s, MS1));

        TestReadService.View byKind = reads.read(new TestReadService.Query(s.projectId(), null, null, "catalog",
                null, "UNIT", "ACTIVE", null, null, null, 20, null));
        assertThat(byKind.cases()).extracting(TestReadService.CaseRow::id).containsExactly(auto.id());
    }

    @Test
    @DisplayName("V17-02: multi-milestone lifecycle via ledger_link(test_case_milestone), ledger_batch(test_case_save + link), independent standings, and unlink/relink linked_seq stale-result guard")
    void multiMilestoneLinkBatchAndStaleResultGuard(Scenario s) {
        enable(s);
        String ms1Id = milestoneId(s, MS1);
        String ms2Id = milestoneId(s, MS2);
        TestSyncService sync = s.bean(TestSyncService.class);
        LinkService links = s.bean(LinkService.class);
        BatchService batch = s.bean(BatchService.class);
        TestStandings standings = s.bean(TestStandings.class);
        TestReadService reads = s.bean(TestReadService.class);

        TestCaseSaveResult existing = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "INT",
                "Multi-milestone integration case", "Runs across two releases",
                null, null, null, "P1", "multi::case1", "junit", null, null, null,
                List.of(ms1Id), null, Scenario.REASON));

        // Atomic batch: create a second case on ms1 AND link the first case onto ms2 via test_case_milestone
        BatchResult batchRes = batch.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.TestCaseSave(s.projectId(), null, null, "E2E",
                        "Batched E2E case", "Created inside batch", null, null, null, "P2",
                        "multi::case2", "playwright", null, List.of("e2e"), null,
                        List.of(ms1Id), null, Scenario.REASON),
                new BatchOpInput.Link("test_case_milestone", existing.id(), ms2Id, Scenario.REASON, false)));
        assertThat(batchRes.count()).isEqualTo(2);
        TestCaseSaveResult batchedCase = (TestCaseSaveResult) batchRes.results().get(0);
        LinkResult linkedInBatch = (LinkResult) batchRes.results().get(1);
        assertThat(batchedCase.id()).isEqualTo(s.code() + "-TC-E2E-0001");
        assertThat(batchedCase.historyId()).isPositive();
        assertThat(linkedInBatch.historyId()).isGreaterThan(batchedCase.historyId());
        assertThat(s.ctx().jdbc().sql("SELECT entity_id FROM history WHERE id = ?")
                .param(batchedCase.historyId()).query(String.class).single()).isEqualTo(batchedCase.id());
        assertThat(linkedInBatch.removed()).isFalse();

        // Duplicate link is refused with NOTHING_CHANGES
        Expect.fails(() -> links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "test_case_milestone",
                existing.id(), ms2Id, Scenario.REASON, false)), TransitionCode.NOTHING_CHANGES);

        // Verify case detail lists both milestones
        TestReadService.CaseRow row = Objects.requireNonNull(reads.read(new TestReadService.Query(s.projectId(), null,
                null, "case", existing.id(), null, null, null, null)).testCase());
        assertThat(row.milestoneIds()).containsExactlyInAnyOrder(ms1Id, ms2Id);

        // Pass multi::case1 on MS1 only -> MS1 standing is MET while MS2 standing stays NOT_RUN
        pass(s, "multi::case1");
        assertThat(standings.of(s.projectId(), ms1Id).get(existing.id())).isEqualTo(TestStanding.MET);
        assertThat(standings.of(s.projectId(), ms2Id).get(existing.id())).isEqualTo(TestStanding.NOT_RUN);

        // Unlink met case from MS1 via ledger_link(remove=true) succeeds
        LinkResult unlinked = links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "test_case_milestone",
                existing.id(), ms1Id, Scenario.REASON, true));
        assertThat(unlinked.removed()).isTrue();
        assertThat(standings.of(s.projectId(), ms1Id)).doesNotContainKey(existing.id());

        // Re-link case back to MS1 -> linked_seq advances to summary.publishSeq(), so prior PASS no longer counts!
        LinkResult relinked = links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "test_case_milestone",
                existing.id(), ms1Id, Scenario.REASON, false));
        assertThat(relinked.removed()).isFalse();
        assertThat(standings.of(s.projectId(), ms1Id).get(existing.id())).isEqualTo(TestStanding.NOT_RUN);

        // A fresh PASS run published after relink satisfies the case again
        pass(s, "multi::case1");
        assertThat(standings.of(s.projectId(), ms1Id).get(existing.id())).isEqualTo(TestStanding.MET);
    }

    @Test
    @DisplayName("V17-03: Anti-Gaming hard refuses Channel.AUTHOR on unlink, disable, retire, and test_ref mutation (TEST_CASE_UNMET_PROTECTED and TEST_SCOPE_REDUCED) while Channel.ADMIN console overrides succeed")
    void antiGamingAuthorHardRefusalsAndAdminOverrides(Scenario s) {
        enable(s);
        String ms1Id = milestoneId(s, MS1);
        TestSyncService sync = s.bean(TestSyncService.class);
        LinkService links = s.bean(LinkService.class);
        ConsoleTestService console = s.bean(ConsoleTestService.class);
        TestCaseRepository caseRepo = s.bean(TestCaseRepository.class);

        TestCaseSaveResult c1 = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT",
                "Anti-gaming case 1", "Verify unmet protection", null, null, null, "P1",
                "ag::c1", "junit", "src/test/AgTest.java", List.of("ag"), null,
                List.of(ms1Id), null, Scenario.REASON));
        TestCaseSaveResult c2 = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT",
                "Anti-gaming case 2", "Verify scope reduction", null, null, null, "P1",
                "ag::c2", "junit", "src/test/AgTest.java", List.of("ag"), null,
                List.of(ms1Id), null, Scenario.REASON));

        String task1 = taskIn(s, MS1);
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.TestScope(s.projectId(), "task", task1, "add", ms1Id, null, "INCLUDE", "KEY",
                        "ag::c1", null, Scenario.REASON)));

        // 1. Unmet c1 on gated active milestone: unlink, disable, unlinkMissing, retire, test_ref change/clear -> TEST_CASE_UNMET_PROTECTED
        var unlinkUnmet = Expect.failure(() -> links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(),
                "test_case_milestone", c1.id(), ms1Id, Scenario.REASON, true)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(unlinkUnmet).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);

        var disableUnmet = Expect.failure(() -> sync.sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(),
                s.projectId(), ms1Id, null, null, null, false,
                List.of(new CaseInput("UNIT", "ag::c1", "Anti-gaming case 1", "Verify unmet protection",
                        null, null, null, "P1", "junit", "src/test/AgTest.java", List.of("ag"), true)),
                List.of(), null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(disableUnmet).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);

        var dropUnmet = Expect.failure(() -> sync.sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(),
                s.projectId(), ms1Id, null, null, null, true,
                List.of(new CaseInput("UNIT", "ag::c2", "Anti-gaming case 2", "Verify scope reduction",
                        null, null, null, "P1", "junit", "src/test/AgTest.java", List.of("ag"), false)),
                List.of(), null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(dropUnmet).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);

        var retireUnmet = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), c1.id(), c1.version(), null, null, null, null, null, null,
                null, null, null, null, null, "RETIRED", null, null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(retireUnmet).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);

        var mutateRefUnmet = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), c1.id(), c1.version(), null, null, null, null, null, null,
                null, "ag::evaded", null, null, null, null, null, null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(mutateRefUnmet).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);

        var clearRefUnmet = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), c1.id(), c1.version(), null, null, null, null, null, null,
                null, "", null, null, null, null, null, null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(clearRefUnmet).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);

        // 2. Pass c1 (now MET), but c1 is the SOLE case in open task1's scope -> unlink, disable, retire, test_ref mutation -> TEST_SCOPE_REDUCED
        pass(s, "ag::c1");

        var unlinkEmpty = Expect.failure(() -> links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(),
                "test_case_milestone", c1.id(), ms1Id, Scenario.REASON, true)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(unlinkEmpty).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);

        var disableEmpty = Expect.failure(() -> sync.sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(),
                s.projectId(), ms1Id, null, null, null, false,
                List.of(new CaseInput("UNIT", "ag::c1", "Anti-gaming case 1", "Verify unmet protection",
                        null, null, null, "P1", "junit", "src/test/AgTest.java", List.of("ag"), true)),
                List.of(), null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(disableEmpty).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);

        var retireEmpty = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), c1.id(), c1.version(), null, null, null, null, null, null,
                null, null, null, null, null, "RETIRED", null, null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(retireEmpty).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);

        var mutateRefEmpty = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), c1.id(), c1.version(), null, null, null, null, null, null,
                null, "ag::movedOutOfScope", null, null, null, null, null, null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(mutateRefEmpty).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);

        // 3. Channel.ADMIN (owner console) overrides succeed cleanly on unmet cases and open scopes
        TestCaseRepository.Case c2Stored = caseRepo.findCase(s.projectId(), c2.id()).orElseThrow();
        TestCaseSaveResult adminEdited = console.editCase(TestOwners.OWNER, new EditCaseCommand(
                s.projectId(), c2Stored.id(), c2Stored.version(), c2Stored.title(), c2Stored.purpose(),
                null, null, null, "P2", "ag::c2_renamed_by_owner", c2Stored.framework(),
                c2Stored.sourcePath(), c2Stored.tags(), "RETIRED", "Owner retirement override", Scenario.uuid()));
        assertThat(adminEdited.state()).isEqualTo("RETIRED");
        assertThat(caseRepo.findCase(s.projectId(), c2.id()).orElseThrow().testRef())
                .isEqualTo("ag::c2_renamed_by_owner");

        console.changeCaseMilestone(TestOwners.OWNER, c1.id(), ms1Id, true, Scenario.uuid());
        assertThat(caseRepo.findMilestoneLink(s.projectId(), c1.id(), ms1Id)).isEmpty();
    }

    @Test
    @DisplayName("V17-04: CommonCodeService rejects lowercase TEST_CASE_KIND and reserved test_case_milestone in RELATION_KIND, while accepting custom uppercase TEST_CASE_KIND")
    void commonCodeValidationForTestCaseKindAndRelationKind(Scenario s) {
        enable(s);
        CommonCodeService codes = s.bean(CommonCodeService.class);

        // Lowercase and non-matching TEST_CASE_KIND codes are refused with the unified TEST_CASE_KIND_FORMAT reason
        var lower = Expect.failure(() -> codes.set(new CodeCommand("TEST_CASE_KIND", "perf", "성능", "Performance",
                null, null, 90, null), TestOwners.OWNER), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(lower).reason()).isEqualTo(ValidationReason.TEST_CASE_KIND_FORMAT);

        var hyphen = Expect.failure(() -> codes.set(new CodeCommand("TEST_CASE_KIND", "PERF-TEST", "성능",
                "Performance", null, null, 90, null), TestOwners.OWNER), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(hyphen).reason()).isEqualTo(ValidationReason.TEST_CASE_KIND_FORMAT);

        var saveLower = Expect.failure(() -> s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR,
                new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), null, null, "perf", "Lowercase kind",
                        "Verify unified format error", null, null, null, null, null, null, null, null, null, null, null,
                        Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(saveLower).reason()).isEqualTo(ValidationReason.TEST_CASE_KIND_FORMAT);

        // Reserved structural link token test_case_milestone is refused in RELATION_KIND
        var reserved = Expect.failure(() -> codes.set(new CodeCommand("RELATION_KIND", "test_case_milestone",
                "예약 토큰", "Reserved", null, null, 90, null), TestOwners.OWNER), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(reserved).reason()).isEqualTo(ValidationReason.RESERVED_LINK_TOKEN);

        // Valid uppercase TEST_CASE_KIND code is accepted and usable for new test case creation
        String customKind = "PERF_" + s.code();
        codes.set(new CodeCommand("TEST_CASE_KIND", customKind, "성능 테스트", "Performance", null, null, 90, null),
                TestOwners.OWNER);
        TestCaseSaveResult created = s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, customKind, "Latency budget check",
                "Verify p95 latency stays within SLA", null, null, null, "P2", null, null, null, null, null,
                null, null, Scenario.REASON));
        assertThat(created.id()).isEqualTo(s.code() + "-TC-" + customKind + "-0001");
    }

    @Test
    @DisplayName("V17-05: TestCaseV17Backfill classifies all 8 kinds, clips >300-char titles, repoints all 6 child tables, syncs test_case_seq, and is idempotent")
    void backfillClassificationChildRepointAndIdempotency(Scenario s) {
        enable(s);
        String ms1Id = milestoneId(s, MS1);
        TestCaseV17Backfill backfill = s.bean(TestCaseV17Backfill.class);
        TestCaseRepository caseRepo = s.bean(TestCaseRepository.class);
        TestReadService reads = s.bean(TestReadService.class);

        // Clean v17 database needs zero backfill work
        assertThat(backfill.backfill()).isEmpty();

        // Advance project.next_tc_no by 8 to simulate 8 pre-v17 cases
        long firstNo = s.bean(IdAllocator.class).nextTestCaseNos(ProjectCode.of(s.code()), 8);
        Timestamp ts = Timestamp.from(Instant.parse("2026-11-01T10:00:00Z"));
        String longPurpose = "Verify basic arithmetic sum logic across boundary values ".repeat(8).strip();
        assertThat(longPurpose.length()).isGreaterThan(TestCaseText.MAX_TITLE);

        record SeedCase(String oldId, long caseNo, String stage1Kind, @Nullable String testRef,
                @Nullable String sourcePath, @Nullable String tags, String purpose, String expectedNewKind) {
        }
        List<SeedCase> seeds = List.of(
                new SeedCase(s.code() + "-TC-000001", firstNo, "MANUAL", null, null, null, "Manual QA checklist",
                        "MANUAL"),
                new SeedCase(s.code() + "-TC-000002", firstNo + 1, "UNIT", "auth::csrfGuard", "src/AuthTest.java", null,
                        "CSRF guard check", "SEC"),
                new SeedCase(s.code() + "-TC-000003", firstNo + 2, "UNIT", "web::listRender",
                        "admin-web/TestsScreenTest.java", null, "Admin screen render", "UI"),
                new SeedCase(s.code() + "-TC-000004", firstNo + 3, "UNIT", "tool::hookInstall",
                        "ledger-cli/HookCommandTest.java", null, "CLI hook install", "CLI"),
                new SeedCase(s.code() + "-TC-000005", firstNo + 4, "UNIT", "db::schemaUpgradeV56",
                        "src/DbTest.java", null, "Schema upgrade check", "MIG"),
                new SeedCase(s.code() + "-TC-000006", firstNo + 5, "UNIT", "flow::checkout", "src/FlowTest.java",
                        "e2e,smoke", "End-to-end checkout flow", "E2E"),
                new SeedCase(s.code() + "-TC-000007", firstNo + 6, "UNIT", "repo::insertRow",
                        "repository/PostgresRepoTest.java", null, "Repository integration check", "INT"),
                new SeedCase(s.code() + "-TC-000008", firstNo + 7, "UNIT", "math::sumTest", "src/MathTest.java",
                        "fast", longPurpose, "UNIT"));

        for (SeedCase sc : seeds) {
            String refHash = sc.testRef() == null ? null : Sha256.ofText(sc.testRef()).hex();
            String refKey = refHash != null ? refHash : "manual:" + sc.oldId();
            s.ctx().jdbc().sql("""
                    INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose,
                      test_ref, test_ref_hash, test_ref_key, source_path, case_tags, prior_id, state, version,
                      created_by, created_at, updated_by, updated_at)
                    VALUES (:id, :project, :kind, :kindSeq, :caseNo, :title, :purpose, :testRef, :refHash, :refKey,
                      :sourcePath, :tags, :priorId, 'ACTIVE', 0, :actor, :ts, :actor, :ts)
                    """)
                    .param("id", sc.oldId())
                    .param("project", s.projectId())
                    .param("kind", sc.stage1Kind())
                    .param("kindSeq", sc.caseNo())
                    .param("caseNo", sc.caseNo())
                    .param("title", sc.oldId())
                    .param("purpose", sc.purpose())
                    .param("testRef", sc.testRef(), Types.VARCHAR)
                    .param("refHash", refHash, Types.VARCHAR)
                    .param("refKey", refKey)
                    .param("sourcePath", sc.sourcePath(), Types.VARCHAR)
                    .param("tags", sc.tags(), Types.VARCHAR)
                    .param("priorId", sc.oldId())
                    .param("actor", Scenario.AUTHOR)
                    .param("ts", ts)
                    .update();
        }

        // Seed all 6 child FK tables referencing pre-v17 IDs
        String oldSec = seeds.get(1).oldId();
        String oldUnit = seeds.get(7).oldId();
        s.ctx().jdbc().sql("""
                INSERT INTO test_case_milestone (project_id, case_id, milestone_id, disabled_flag, linked_seq,
                  linked_by, linked_at)
                VALUES (?, ?, ?, 0, 0, ?, ?)
                """).params(s.projectId(), oldSec, ms1Id, Scenario.AUTHOR, ts).update();

        String runId = s.code() + "-TR-0099";
        s.ctx().jdbc().sql("""
                INSERT INTO test_run (id, project_id, milestone_id, run_no, run_key, params_sha256, source,
                  expected_shards, state, publish_seq, pass_count, fail_count, error_count, skip_count, flaky_count,
                  created_by, created_at, published_at, version)
                VALUES (?, ?, ?, 99, 'pre-v17-run', ?, 'LOCAL', 1, 'PUBLISHED', 1, 1, 0, 0, 0, 0, ?, ?, ?, 1)
                """).params(runId, s.projectId(), ms1Id, "a".repeat(64), Scenario.AUTHOR, ts, ts).update();
        s.ctx().jdbc().sql("""
                INSERT INTO test_result (run_id, case_id, shard_no, outcome, flaky_flag, attempts)
                VALUES (?, ?, 1, 'PASS', 0, 1)
                """).params(runId, oldSec).update();
        s.ctx().jdbc().sql("""
                INSERT INTO test_case_state (project_id, milestone_id, case_id, outcome, flaky_flag, last_run_id,
                  publish_seq, result_at)
                VALUES (?, ?, ?, 'PASS', 0, ?, 1, ?)
                """).params(s.projectId(), ms1Id, oldSec, runId, ts).update();
        String waiverId = UUID.randomUUID().toString();
        s.ctx().jdbc().sql("""
                INSERT INTO test_case_waiver (id, project_id, milestone_id, case_id, waiver_kind, reason, state,
                  requested_by, requested_at, version)
                VALUES (?, ?, ?, ?, 'FAIL', 'pre-v17 waiver', 'REQUESTED', ?, ?, 0)
                """).params(waiverId, s.projectId(), ms1Id, oldSec, Scenario.AUTHOR, ts).update();
        String taskId = taskIn(s, MS1);
        s.ctx().jdbc().sql("""
                INSERT INTO test_scope_member (owner_entity, owner_id, case_id, project_id, milestone_id)
                VALUES ('TASK', ?, ?, ?, ?)
                """).params(taskId, oldSec, s.projectId(), ms1Id).update();
        s.ctx().jdbc().sql("""
                INSERT INTO test_case_alias (project_id, old_case_id, new_case_id, recorded_by, recorded_at)
                VALUES (?, ?, ?, ?, ?)
                """).params(s.projectId(), oldSec, oldUnit, Scenario.AUTHOR, ts).update();

        // Run Stage 2 backfill
        List<TestCaseV17Backfill.Renumbered> done = backfill.backfill();
        assertThat(done).containsExactly(new TestCaseV17Backfill.Renumbered(s.projectId(), s.code(), 8));

        // Verify classification, prior_id preservation, and title clipping
        for (SeedCase sc : seeds) {
            String expectedNewId = s.code() + "-TC-" + sc.expectedNewKind() + "-0001";
            TestCaseRepository.Case migrated = caseRepo.findCase(s.projectId(), expectedNewId).orElseThrow();
            assertThat(migrated.kindCode()).isEqualTo(sc.expectedNewKind());
            assertThat(migrated.priorId()).isEqualTo(sc.oldId());
            assertThat(migrated.title().codePointCount(0, migrated.title().length()))
                    .isLessThanOrEqualTo(TestCaseText.MAX_TITLE);
            assertThat(migrated.purpose()).isEqualTo(sc.purpose());
            assertThat(caseRepo.findCase(s.projectId(), sc.oldId())).isEmpty();
        }

        // Verify all 6 child FK tables were repointed cleanly to the new canonical IDs
        String newSec = s.code() + "-TC-SEC-0001";
        String newUnit = s.code() + "-TC-UNIT-0001";
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_case_milestone WHERE project_id = ? AND case_id = ?").param(s.projectId()).param(newSec).query(Long.class).single()).isEqualTo(1);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_result WHERE run_id = ? AND case_id = ?").param(runId).param(newSec).query(Long.class).single())
                .isEqualTo(1);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_case_state WHERE project_id = ? AND case_id = ?").param(s.projectId()).param(newSec).query(Long.class).single()).isEqualTo(1);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_case_waiver WHERE id = ? AND case_id = ?").param(waiverId).param(newSec).query(Long.class).single())
                .isEqualTo(1);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_scope_member WHERE owner_id = ? AND case_id = ?").param(taskId).param(newSec).query(Long.class).single())
                .isEqualTo(1);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_case_alias WHERE project_id = ? AND old_case_id = ? "
                + "AND new_case_id = ?").param(s.projectId()).param(newSec).param(newUnit).query(Long.class).single()).isEqualTo(1);

        // Pre-v17 prior_id lookup resolves to the migrated case via TestReadService
        TestReadService.View byPrior = reads.read(new TestReadService.Query(s.projectId(), null, null, "case",
                oldSec, null, null, null, null));
        var byPriorCase = Objects.requireNonNull(byPrior.testCase());
        assertThat(byPriorCase.id()).isEqualTo(newSec);
        assertThat(byPriorCase.priorId()).isEqualTo(oldSec);

        // Creating a new UNIT case allocates UNIT-0002 (proving test_case_seq was synced)
        TestCaseSaveResult nextUnit = s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT", "Post-backfill unit case",
                "Verifies counter sync after backfill", null, null, null, null, "math::mulTest", "junit",
                null, null, null, null, null, Scenario.REASON));
        assertThat(nextUnit.id()).isEqualTo(s.code() + "-TC-UNIT-0002");

        // Second run of backfill is strictly idempotent (zero work)
        assertThat(backfill.backfill()).isEmpty();

        // Stage-1 kind with 0 final cases after reclassification has its test_case_seq reset to 0 (next UNIT is -0001)
        String proj2 = s.projectId() + "_zero";
        String code2 = s.code() + "Z";
        s.bean(org.veridger.application.admin.ProjectService.class).add(
                new org.veridger.application.admin.ProjectService.ProjectCommand(proj2, code2, "Zero Unit Project"),
                TestOwners.OWNER);
        s.grant(Scenario.AUTHOR, proj2, "test_sync");
        s.bean(ProjectAttributeService.class).set(proj2, List.of(new ProjectAttrInput("test_cases",
                List.of("Y"), null)), null, TestOwners.OWNER);
        long cNo = s.bean(IdAllocator.class).nextTestCaseNos(ProjectCode.of(code2), 1);
        String oldZero = code2 + "-TC-000001";
        String hZero = org.veridger.domain.value.TestCaseKey.of("auth::onlySec", "test_ref").hash();
        s.ctx().jdbc().sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, "
                + "test_ref, test_ref_hash, test_ref_key, prior_id, state, version, created_by, created_at, "
                + "updated_by, updated_at) VALUES (?, ?, 'UNIT', ?, ?, ?, 'CSRF check', 'auth::onlySec', ?, ?, ?, "
                + "'ACTIVE', 0, 'user:owner', ?, 'user:owner', ?)")
                .params(oldZero, proj2, cNo, cNo, oldZero, hZero, hZero, oldZero, ts, ts).update();
        s.ctx().jdbc().sql("INSERT INTO test_case_seq (project_id, kind_code, next_no) VALUES (?, 'UNIT', 9)")
                .params(proj2).update();
        assertThat(backfill.backfill()).containsExactly(new TestCaseV17Backfill.Renumbered(proj2, code2, 1));
        assertThat(s.ctx().jdbc().sql("SELECT next_no FROM test_case_seq WHERE project_id = ? AND kind_code = 'UNIT'")
                .param(proj2).query(Long.class).single()).isZero();
        TestCaseSaveResult firstUnit = s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), proj2, null, null, "UNIT", "First real unit", "Starts at 0001", null, null, null,
                null, null, null, null, null, null, null, null, Scenario.REASON));
        assertThat(firstUnit.id()).isEqualTo(code2 + "-TC-UNIT-0001");

        // Token-boundary inferKind negative cases: embedded substrings must not misclassify pure unit tests
        for (String pureUnitRef : List.of(
                "UuidParserTest#parsesUuid",
                "ValidatorTest#requiredFieldMissing",
                "BuildInfoTest#version",
                "GuidTest#parses",
                "QuotaTest#requiresPositive",
                "QuickSuiteTest#acquires",
                "AttachmentRecordTest#ata012_notAUuid",
                "HttpClientTest#get",
                "ClipHelperTest#includeClip",
                "SpecLifecycleTest#lifecycleGuards",
                "AuditLogTest#appends",
                "OwnerCommandsTest#rowsAreAudited")) {
            assertThat(org.veridger.application.admin.TestCaseV17Renumbering.inferKind(
                    "UNIT", pureUnitRef, "ledger-domain/src/test/java/PureTest.java", null))
                    .as("pure unit test must not be misclassified: %s", pureUnitRef)
                    .isEqualTo("UNIT");
        }
    }

    @Test
    @DisplayName("V17-06: Rename Anti-Gaming, cross-milestone selector mutation protection, retired case edits, control-char guards, and clip fallbacks")
    void renameAndSelectorMutationAntiGamingAndEdgeHardening(Scenario s) {
        enable(s);
        String ms1Id = milestoneId(s, MS1);
        String ms2Id = milestoneId(s, MS2);
        TestSyncService sync = s.bean(TestSyncService.class);
        ConsoleTestService console = s.bean(ConsoleTestService.class);
        TestCaseRepository caseRepo = s.bean(TestCaseRepository.class);

        // Seed 2 cases linked to MS1 and MS2
        TestCaseSaveResult failing = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT",
                "Failing test", "Must stay protected", null, null, null, "P1",
                "rn::fail", "junit", "src/test/CriticalTest.java", List.of("critical"), null,
                List.of(ms1Id, ms2Id), null, Scenario.REASON));
        TestCaseSaveResult passing = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT",
                "Passing test", "Already satisfied", null, null, null, "P1",
                "rn::pass", "junit", "src/test/PassTest.java", List.of("other"), null,
                List.of(ms1Id), null, Scenario.REASON));
        pass(s, "rn::pass");

        // Open task in MS2 scoped to TAG=critical (contains failing, which is NOT_RUN in MS2)
        String task2 = taskIn(s, MS2);
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.TestScope(s.projectId(), "task", task2, "add", ms2Id, null, "INCLUDE", "TAG",
                        "critical", null, Scenario.REASON)));

        // 1. Author renaming unmet case onto already-passing linked case -> REFUSED (TEST_CASE_UNMET_PROTECTED)
        var renameToPassing = Expect.failure(() -> sync.sync(Scenario.AUTHOR, new TestSyncCommand(
                Scenario.uuid(), s.projectId(), ms1Id, null, null, null, false,
                List.of(new CaseInput("UNIT", "rn::pass", "Passing test", "Already satisfied",
                        null, null, null, "P1", "junit", "src/test/PassTest.java", List.of("other"), false)),
                List.of(new RenameInput("rn::fail", "rn::pass")), null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(renameToPassing).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);
        assertThat(caseRepo.findMilestoneLink(s.projectId(), failing.id(), ms1Id)).isPresent();

        // 2. Author renaming unmet case onto a new disabled case -> REFUSED (TEST_CASE_UNMET_PROTECTED)
        var renameToDisabled = Expect.failure(() -> sync.sync(Scenario.AUTHOR, new TestSyncCommand(
                Scenario.uuid(), s.projectId(), ms1Id, null, null, null, false,
                List.of(new CaseInput("UNIT", "rn::disabledNew", "Disabled target", "Attempt disabled rename",
                        null, null, null, "P1", "junit", "src/test/CriticalTest.java", List.of("critical"), true)),
                List.of(new RenameInput("rn::fail", "rn::disabledNew")), null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(renameToDisabled).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);
        assertThat(caseRepo.findMilestoneLink(s.projectId(), failing.id(), ms1Id)).isPresent();

        // 3. Cross-milestone selector mutation via test_sync targeting MS1 (or catalog-only): dropping tag "critical"
        // would evict unmet failing case from task2's scope in MS2 -> REFUSED and DB untouched!
        var crossMsTagDrop = Expect.failure(() -> sync.sync(Scenario.AUTHOR, new TestSyncCommand(
                Scenario.uuid(), s.projectId(), ms1Id, null, null, null, false,
                List.of(new CaseInput("UNIT", "rn::fail", "Failing test", "Must stay protected",
                        null, null, null, "P1", "junit", "src/test/CriticalTest.java", List.of("evaded"), false)),
                List.of(), null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(crossMsTagDrop).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);
        assertThat(caseRepo.findCase(s.projectId(), failing.id()).orElseThrow().tags()).isEqualTo("critical");

        // 5. Legitimate rename of unmet case onto a brand-new enabled case succeeds (new case enters MS1 as NOT_RUN)
        var legitRename = sync.sync(Scenario.AUTHOR, new TestSyncCommand(
                Scenario.uuid(), s.projectId(), ms1Id, null, null, null, false,
                List.of(new CaseInput("UNIT", "rn::freshTarget", "Renamed test", "Replaces old ref cleanly",
                        null, null, null, "P1", "junit", "src/test/CriticalTest.java", List.of("critical"), false)),
                List.of(new RenameInput("rn::fail", "rn::freshTarget")), null, Scenario.REASON));
        assertThat(legitRename.renamed()).isEqualTo(1);
        assertThat(caseRepo.findMilestoneLink(s.projectId(), failing.id(), ms1Id)).isEmpty();
        TestCaseRepository.Case freshCase = caseRepo.findByRefHash(s.projectId(),
                TestCaseKey.of("rn::freshTarget", "test_ref").hash()).orElseThrow();
        assertThat(s.bean(TestStandings.class).of(s.projectId(), ms1Id).get(freshCase.id()))
                .isEqualTo(TestStanding.NOT_RUN);

        // 6. Control/Bidi characters in framework or source_path are refused in both saveCase and test_sync
        var badFramework = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT", "Bad fw", "Purpose", null, null, null, null,
                null, "junit\u202Ebad", null, null, null, null, null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(badFramework).reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);

        var badPath = Expect.failure(() -> sync.sync(Scenario.AUTHOR, new TestSyncCommand(
                Scenario.uuid(), s.projectId(), ms1Id, null, null, null, false,
                List.of(new CaseInput("UNIT", "rn::badPath", "Bad path", "Purpose", null, null, null, null,
                        "junit", "src/test/Bad\u0007Path.java", null, false)),
                List.of(), null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(badPath).reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);

        // 7. Editing test_ref of an already-RETIRED case linked to a gated milestone succeeds cleanly,
        // and syncing that retired test_ref via test_sync reactivates it and updates milestone standing
        TestCaseRepository.Case stored = caseRepo.findCase(s.projectId(), passing.id()).orElseThrow();
        console.editCase(TestOwners.OWNER, new EditCaseCommand(s.projectId(), stored.id(), stored.version(),
                stored.title(), stored.purpose(), null, null, null, "P1", stored.testRef(), stored.framework(),
                stored.sourcePath(), stored.tags(), "RETIRED", "Retire before edit test", Scenario.uuid()));
        TestCaseRepository.Case retired = caseRepo.findCase(s.projectId(), passing.id()).orElseThrow();
        TestCaseSaveResult editedRetired = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), retired.id(), retired.version(), null, null, null, null, null, null,
                null, "rn::retired_updated_ref", null, null, null, null, null, null, Scenario.REASON));
        assertThat(editedRetired.state()).isEqualTo("RETIRED");
        assertThat(caseRepo.findCase(s.projectId(), passing.id()).orElseThrow().testRef())
                .isEqualTo("rn::retired_updated_ref");

        var reactivated = sync.sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(), s.projectId(), null, null,
                null, null, false,
                List.of(new CaseInput("UNIT", "rn::retired_updated_ref", "Passing test", "Reactivated via sync",
                        null, null, null, "P1", "junit", "src/test/PassTest.java", List.of("other"), false)),
                List.of(), null, Scenario.REASON));
        assertThat(reactivated.updatedCases()).isEqualTo(1);
        assertThat(caseRepo.findCase(s.projectId(), passing.id()).orElseThrow().state().name()).isEqualTo("ACTIVE");

        // 8. TestCaseSaveOperation validation boundaries: expected_version/state/milestone_ids/tags
        var versionOnCreate = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, 0L, "UNIT", "T", "P", null, null, null, null, null,
                null, null, null, null, null, null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(versionOnCreate).path()).isEqualTo("expected_version");

        var stateOnCreate = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT", "T", "P", null, null, null, null, null,
                null, null, null, "RETIRED", null, null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(stateOnCreate).path()).isEqualTo("state");

        var missingVersionOnEdit = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), passing.id(), null, null, "T", "P", null, null, null, null, null,
                null, null, null, null, null, null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(missingVersionOnEdit).path()).isEqualTo("expected_version");

        var negVersionOnEdit = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), passing.id(), -1L, null, "T", "P", null, null, null, null, null,
                null, null, null, null, null, null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(negVersionOnEdit).reason()).isEqualTo(ValidationReason.MUST_NOT_BE_NEGATIVE);

        var msOnEdit = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), passing.id(), 0L, null, "T", "P", null, null, null, null, null,
                null, null, null, null, List.of(ms1Id), null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(msOnEdit).path()).isEqualTo("milestone_ids");

        var commaTag = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT", "T", "P", null, null, null, null, null,
                null, null, List.of("bad,tag"), null, null, null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(commaTag).reason()).isEqualTo(ValidationReason.MUST_MATCH);

        var tooManyMs = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT", "T", "P", null, null, null, null, null,
                null, null, null, null, Collections.nCopies(TestCaseSaveCommand.MAX_MILESTONES + 1, ms1Id), null,
                Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(tooManyMs).reason()).isEqualTo(ValidationReason.MUST_HOLD_ITEMS);

        var tooLongTags = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT", "T", "P", null, null, null, null, null,
                null, null, List.of("t1" + "a".repeat(250), "t2" + "b".repeat(250), "t3" + "c".repeat(250),
                        "t4" + "d".repeat(250), "t5" + "e".repeat(250)), null, null, null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(tooLongTags).reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);

        // A blank tag is refused as a sync refuses it, never skipped; duplicate test_ref on edit throws DUPLICATE_KEY
        var blankTag = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT", "Blank tags case", "Purpose", null, null, null,
                null, "rn::blankTags", "junit", "src/BlankTagsTest.java", Arrays.asList(" ", "", null), null,
                null, null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(blankTag).path()).isEqualTo("tags[0]");
        assertThat(Expect.firstIssue(blankTag).reason()).isEqualTo(ValidationReason.MUST_NOT_BE_BLANK);
        TestCaseSaveResult blankTags = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT", "Blank tags case", "Purpose", null, null, null,
                null, "rn::blankTags", "junit", "src/BlankTagsTest.java", List.of(), null,
                null, null, Scenario.REASON));
        assertThat(caseRepo.findCase(s.projectId(), blankTags.id()).orElseThrow().tags()).isNull();
        Expect.fails(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), blankTags.id(), blankTags.version(), null, null, null, null, null,
                null, null, "rn::retired_updated_ref", null, null, null, null, null, null, Scenario.REASON)),
                ConflictCode.DUPLICATE_KEY);

        // 9. ConsoleTestCaseOperation link boundary guards: NOTHING_CHANGES, RETIRED case, and CLOSED milestone
        Expect.fails(() -> console.changeCaseMilestone(TestOwners.OWNER, blankTags.id(), ms1Id, true, Scenario.uuid()),
                TransitionCode.NOTHING_CHANGES);
        console.changeCaseMilestone(TestOwners.OWNER, blankTags.id(), ms1Id, false, Scenario.uuid());
        Expect.fails(() -> console.changeCaseMilestone(TestOwners.OWNER, blankTags.id(), ms1Id, false, Scenario.uuid()),
                TransitionCode.NOTHING_CHANGES);
        TestCaseRepository.Case btStored = caseRepo.findCase(s.projectId(), blankTags.id()).orElseThrow();
        console.editCase(TestOwners.OWNER, new EditCaseCommand(s.projectId(), btStored.id(), btStored.version(),
                btStored.title(), btStored.purpose(), null, null, null, null, btStored.testRef(), btStored.framework(),
                btStored.sourcePath(), btStored.tags(), "RETIRED", "Retire for link check", Scenario.uuid()));
        Expect.fails(() -> console.changeCaseMilestone(TestOwners.OWNER, blankTags.id(), ms2Id, false, Scenario.uuid()),
                ValidationCode.VALIDATION_FAILED);

        s.bean(MilestoneService.class).add(s.projectId(), "16.9.0", null);
        String closedMsId = milestoneId(s, "16.9.0");
        s.bean(MilestoneService.class).changeStatus(s.projectId(), closedMsId,
                org.veridger.domain.rule.MilestoneStatus.CLOSED, true, TestOwners.OWNER);
        Expect.fails(() -> console.changeCaseMilestone(TestOwners.OWNER, failing.id(), closedMsId, false, Scenario.uuid()),
                TransitionCode.MILESTONE_NOT_ACTIVE);

        // 10. TestMilestones activeMilestones / activeMilestonesByIds validation and filtering
        TestMilestones tm = s.bean(TestMilestones.class);
        assertThat(tm.activeMilestonesByIds(s.projectId(), null)).isEmpty();
        assertThat(tm.activeMilestonesByIds(s.projectId(), List.of())).isEmpty();
        assertThat(tm.activeMilestonesByIds(s.projectId(),
                Arrays.asList(null, " ", ms1Id, ms1Id, closedMsId, "missing-id")))
                .extracting(TestMilestones.Milestone::id).containsExactly(ms1Id);
        Expect.fails(() -> tm.activeMilestones(s.projectId(), null, null, List.of(" "), null),
                ValidationCode.VALIDATION_FAILED);
        Expect.fails(() -> tm.activeMilestones(s.projectId(), null, null, null, List.of(" ")),
                ValidationCode.VALIDATION_FAILED);

        // 11. TestSyncOperation: a rename from an unknown ref is a no-op; the full metadata merge updates optional QA fields
        var metaUpdate = sync.sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(), s.projectId(), ms1Id, null,
                null, null, false,
                List.of(new CaseInput("UNIT", "rn::freshTarget", "Renamed test v2", "Updated QA purpose",
                        "Precondition A", "Step 1", "Expected 1", "P2", "junit", "src/test/CriticalTest.java",
                        List.of("critical"), false)),
                List.of(new RenameInput("rn::neverExisted", "rn::freshTarget")), null, Scenario.REASON));
        assertThat(metaUpdate.updatedCases()).isEqualTo(1);
        assertThat(metaUpdate.renamed()).isZero();
        TestCaseRepository.Case mergedCase = caseRepo.findCase(s.projectId(), freshCase.id()).orElseThrow();
        assertThat(mergedCase.preconditions()).isEqualTo("Precondition A");
        assertThat(mergedCase.steps()).isEqualTo("Step 1");
        assertThat(mergedCase.expectedResult()).isEqualTo("Expected 1");

    }

    @Test
    @DisplayName("V17-07: Inactive milestone protection, reactivation/test_ref stale-result reset, save no-op guard, sync kind immutability, and sync idempotency")
    void inactiveMilestoneProtectionResetNoOpAndIdempotentSync(Scenario s) {
        enable(s);
        String ms1Id = milestoneId(s, MS1);
        String ms2Id = milestoneId(s, MS2);
        TestSyncService sync = s.bean(TestSyncService.class);
        TestCaseRepository caseRepo = s.bean(TestCaseRepository.class);
        TestStandings standings = s.bean(TestStandings.class);
        BatchService batch = s.bean(BatchService.class);
        MilestoneService msSvc = s.bean(MilestoneService.class);

        // 1. No-op saveCase edit throws NOTHING_CHANGES without version bump or history row
        TestCaseSaveResult c1 = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT", "Alpha case", "Alpha purpose",
                null, null, null, "P1", "v1707::alpha", "junit", "src/AlphaTest.java", List.of("core"),
                null, List.of(ms1Id), null, Scenario.REASON));
        long histBeforeNoOp = s.historyCount();
        Expect.fails(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), c1.id(), c1.version(), null, "Alpha case", "Alpha purpose",
                null, null, null, "P1", "v1707::alpha", "junit", "src/AlphaTest.java", List.of("core"),
                "ACTIVE", null, null, Scenario.REASON)), TransitionCode.NOTHING_CHANGES);
        assertThat(caseRepo.findCase(s.projectId(), c1.id()).orElseThrow().version()).isEqualTo(c1.version());
        assertThat(s.historyCount()).isEqualTo(histBeforeNoOp);

        // 2. test_sync rejects kind change on existing test_ref
        var kindChange = Expect.failure(() -> sync.sync(Scenario.AUTHOR, new TestSyncCommand(
                Scenario.uuid(), s.projectId(), ms1Id, null, null, null, false,
                List.of(new CaseInput("INT", "v1707::alpha", "Alpha case", "Alpha purpose",
                        null, null, null, "P1", "junit", "src/AlphaTest.java", List.of("core"), false)),
                List.of(), null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(kindChange).path()).isEqualTo("cases[0].kind");
        assertThat(Expect.firstIssue(kindChange).reason()).isEqualTo(ValidationReason.NOT_AN_EDITABLE_FIELD_OF);
        assertThat(caseRepo.findCase(s.projectId(), c1.id()).orElseThrow().kindCode()).isEqualTo("UNIT");

        // 3. Idempotent test_sync re-run (with & without rename) creates no history rows, no version bump, and renamed=0
        TestCaseSaveResult oldRef = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT", "Old ref", "Rename source",
                null, null, null, null, "v1707::oldRef", "junit", null, null, null, List.of(ms1Id), null, Scenario.REASON));
        pass(s, "v1707::oldRef");
        var firstSync = sync.sync(Scenario.AUTHOR, new TestSyncCommand(
                Scenario.uuid(), s.projectId(), ms1Id, null, null, null, false,
                List.of(new CaseInput("UNIT", "v1707::alpha", "Alpha case", "Alpha purpose",
                        null, null, null, "P1", "junit", "src/AlphaTest.java", List.of("core"), false),
                        new CaseInput("UNIT", "v1707::newRef", "New ref", "Rename target",
                                null, null, null, null, "junit", null, null, false)),
                List.of(new RenameInput("v1707::oldRef", "v1707::newRef")), null, Scenario.REASON));
        assertThat(firstSync.renamed()).isEqualTo(1);
        assertThat(firstSync.historyId()).isNotNull();
        long histAfterFirstSync = s.historyCount();
        long summaryVerAfterFirst = s.ctx().jdbc().sql(
                "SELECT version FROM test_ms_summary WHERE project_id = ? AND milestone_id = ?")
                .params(s.projectId(), ms1Id).query(Long.class).single();
        var secondSync = sync.sync(Scenario.AUTHOR, new TestSyncCommand(
                Scenario.uuid(), s.projectId(), ms1Id, null, null, null, false,
                List.of(new CaseInput("UNIT", "v1707::alpha", "Alpha case", "Alpha purpose",
                        null, null, null, "P1", "junit", "src/AlphaTest.java", List.of("core"), false),
                        new CaseInput("UNIT", "v1707::newRef", "New ref", "Rename target",
                                null, null, null, null, "junit", null, null, false)),
                List.of(new RenameInput("v1707::oldRef", "v1707::newRef")), null, Scenario.REASON));
        assertThat(secondSync.newCases()).isZero();
        assertThat(secondSync.updatedCases()).isZero();
        assertThat(secondSync.linked()).isZero();
        assertThat(secondSync.unlinked()).isZero();
        assertThat(secondSync.renamed()).isZero();
        assertThat(secondSync.historyId()).isNull();
        assertThat(s.historyCount())
                .isEqualTo(histAfterFirstSync);
        assertThat(s.ctx().jdbc().sql("SELECT version FROM test_ms_summary WHERE project_id = ? AND milestone_id = ?")
                .params(s.projectId(), ms1Id).query(Long.class).single()).isEqualTo(summaryVerAfterFirst);

        // 4. test_ref change and RETIRED -> ACTIVE reactivation (via saveCase & test_sync) reset linked_seq, state, and waiver
        pass(s, "v1707::alpha");
        assertThat(standings.of(s.projectId(), ms1Id).get(c1.id())).isEqualTo(TestStanding.MET);
        var refEdited = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), c1.id(), c1.version(), null, null, null, null, null, null, null,
                "v1707::alphaRenamed", null, null, null, null, null, null, Scenario.REASON));
        assertThat(standings.of(s.projectId(), ms1Id).get(c1.id())).isEqualTo(TestStanding.NOT_RUN);

        // Request + approve waiver on unmet case, then change test_ref -> waiver expires and standing resets to NOT_RUN
        var w1 = (org.veridger.application.write.WriteResult.TestWaiverResult) batch.batch(Scenario.AUTHOR,
                Scenario.uuid(), List.of(new BatchOpInput.TestWaiver(s.projectId(), "request", ms1Id, null, null,
                        "v1707::alphaRenamed", "NOT_RUN", null, null, Scenario.REASON))).results().getFirst();
        s.bean(org.veridger.application.write.ReviewService.class).review(Scenario.REVIEWER,
                new org.veridger.application.write.TransitionCommand(Scenario.uuid(), "test_waiver", w1.waiverId(),
                        w1.version(), "APPROVED", Scenario.REASON, null, null, null));
        assertThat(standings.of(s.projectId(), ms1Id).get(c1.id())).isEqualTo(TestStanding.WAIVED);
        var refEdited2 = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), c1.id(), refEdited.version(), null, null, null, null, null, null, null,
                "v1707::alphaFinal", null, null, null, null, null, null, Scenario.REASON));
        assertThat(standings.of(s.projectId(), ms1Id).get(c1.id())).isEqualTo(TestStanding.NOT_RUN);
        assertThat(s.ctx().jdbc().sql("SELECT state FROM test_case_waiver WHERE id = ?").param(w1.waiverId())
                .query(String.class).single()).isEqualTo("EXPIRED");

        // PASS -> retire -> reactivate via saveCase -> standing must be NOT_RUN (no stale PASS revival)
        pass(s, "v1707::alphaFinal");
        assertThat(standings.of(s.projectId(), ms1Id).get(c1.id())).isEqualTo(TestStanding.MET);
        var retired1 = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), c1.id(), refEdited2.version(), null, null, null, null, null, null, null,
                null, null, null, null, "RETIRED", null, null, Scenario.REASON));
        var reactivated1 = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), c1.id(), retired1.version(), null, null, null, null, null, null, null,
                null, null, null, null, "ACTIVE", null, null, Scenario.REASON));
        assertThat(standings.of(s.projectId(), ms1Id).get(c1.id())).isEqualTo(TestStanding.NOT_RUN);

        // PASS -> retire -> reactivate via test_sync -> standing must be NOT_RUN (no stale PASS revival)
        pass(s, "v1707::alphaFinal");
        assertThat(standings.of(s.projectId(), ms1Id).get(c1.id())).isEqualTo(TestStanding.MET);
        sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), c1.id(), reactivated1.version(), null, null, null, null, null, null, null,
                null, null, null, null, "RETIRED", null, null, Scenario.REASON));
        sync.sync(Scenario.AUTHOR, new TestSyncCommand(
                Scenario.uuid(), s.projectId(), ms1Id, null, null, null, false,
                List.of(new CaseInput("UNIT", "v1707::alphaFinal", "Alpha case", "Alpha purpose",
                        null, null, null, "P1", "junit", "src/AlphaTest.java", List.of("core"), false)),
                List.of(), null, Scenario.REASON));
        assertThat(standings.of(s.projectId(), ms1Id).get(c1.id())).isEqualTo(TestStanding.NOT_RUN);

        // 5. CLOSED and ARCHIVED milestone protection against author unlink, retire, and selector/ref mutation
        TestCaseSaveResult closedCase = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT", "Closed ms case", "Protected in closed ms",
                null, null, null, "P1", "v1707::closedMs", "junit", "src/ClosedTest.java", List.of("closed-tag"),
                null, List.of(ms2Id), null, Scenario.REASON));
        sync.results(Scenario.AUTHOR, new TestResultsCommand(Scenario.uuid(),
                s.projectId(), ms2Id, null, "fail-closed-1", "linux",
                List.of(new ResultInput(null, "v1707::closedMs", "FAIL", false, 1, 5L, "boom")),
                Scenario.REASON));
        // a case that passed and was retired before the milestone closed: its record of the closed milestone stays retired
        TestCaseSaveResult retiredInClosed = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT", "Retired in closed ms", "Retired before the close",
                null, null, null, "P1", "v1707::retiredInClosed", "junit", "src/RetiredTest.java", List.of("closed-tag"),
                null, List.of(ms2Id), null, Scenario.REASON));
        sync.results(Scenario.AUTHOR, new TestResultsCommand(Scenario.uuid(),
                s.projectId(), ms2Id, null, "pass-closed-1", "linux",
                List.of(new ResultInput(null, "v1707::retiredInClosed", "PASS", false, 1, 5L, null)),
                Scenario.REASON));
        sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), retiredInClosed.id(), retiredInClosed.version(), null, null, null, null,
                null, null, null, null, null, null, null, "RETIRED", null, null, Scenario.REASON));
        msSvc.changeStatus(s.projectId(), ms2Id, org.veridger.domain.rule.MilestoneStatus.CLOSED, true, TestOwners.OWNER);

        Expect.fails(() -> s.bean(LinkService.class).link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(),
                "test_case_milestone", closedCase.id(), ms2Id, Scenario.REASON, true)),
                TransitionCode.MILESTONE_NOT_ACTIVE);
        Expect.fails(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), closedCase.id(), closedCase.version(), null, null, null, null, null,
                null, null, null, null, null, null, "RETIRED", null, null, Scenario.REASON)),
                TransitionCode.MILESTONE_NOT_ACTIVE);
        Expect.fails(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), closedCase.id(), closedCase.version(), null, null, null, null, null,
                null, null, "v1707::closedMsTampered", null, null, null, null, null, null, Scenario.REASON)),
                TransitionCode.MILESTONE_NOT_ACTIVE);
        Expect.fails(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), closedCase.id(), closedCase.version(), null, null, null, null, null,
                null, null, null, null, null, List.of("other-tag"), null, null, null, Scenario.REASON)),
                TransitionCode.MILESTONE_NOT_ACTIVE);
        // the catalog-only sync may not do what the save of a case may not: change the selector of a case of the closed
        // milestone, or bring back a case it held retired
        Expect.fails(() -> sync.sync(Scenario.AUTHOR, new TestSyncCommand(
                Scenario.uuid(), s.projectId(), null, null, null, null, false,
                List.of(new CaseInput("UNIT", "v1707::closedMs", "Closed ms case", "Protected in closed ms",
                        null, null, null, "P1", "junit", "src/Moved.java", List.of("closed-tag"), false)),
                List.of(), null, Scenario.REASON)), TransitionCode.MILESTONE_NOT_ACTIVE);
        Expect.fails(() -> sync.sync(Scenario.AUTHOR, new TestSyncCommand(
                Scenario.uuid(), s.projectId(), null, null, null, null, false,
                List.of(new CaseInput("UNIT", "v1707::closedMs", "Closed ms case", "Protected in closed ms",
                        null, null, null, "P1", "junit", "src/ClosedTest.java", List.of("other-tag"), false)),
                List.of(), null, Scenario.REASON)), TransitionCode.MILESTONE_NOT_ACTIVE);
        Expect.fails(() -> sync.sync(Scenario.AUTHOR, new TestSyncCommand(
                Scenario.uuid(), s.projectId(), null, null, null, null, false,
                List.of(new CaseInput("UNIT", "v1707::retiredInClosed", "Retired in closed ms", "Retired before the close",
                        null, null, null, "P1", "junit", "src/RetiredTest.java", List.of("closed-tag"), false)),
                List.of(), null, Scenario.REASON)), TransitionCode.MILESTONE_NOT_ACTIVE);
        // a change that leaves the selector as it is (the title) is still taken
        sync.sync(Scenario.AUTHOR, new TestSyncCommand(
                Scenario.uuid(), s.projectId(), null, null, null, null, false,
                List.of(new CaseInput("UNIT", "v1707::closedMs", "Closed ms case, renamed", "Protected in closed ms",
                        null, null, null, "P1", "junit", "src/ClosedTest.java", List.of("closed-tag"), false)),
                List.of(), null, Scenario.REASON));
        assertThat(standings.of(s.projectId(), ms2Id).get(closedCase.id())).isEqualTo(TestStanding.FAIL);
        assertThat(oldRef.id()).isNotBlank();
    }

    @Test
    @DisplayName("V17-08: test_sync caps target milestones at 50, rejects self/active renames, and canonicalizes list receipts unambiguously")
    void syncMilestoneCapRenameGuardsAndReceiptCanonicalization(Scenario s) {
        enable(s);
        TestSyncService sync = s.bean(TestSyncService.class);
        s.ensureMilestone("a,b");
        s.ensureMilestone("a");
        s.ensureMilestone("b");

        // 51 milestone entries (even duplicates) are refused before DB lookup with VALIDATION_FAILED on milestone_ids
        List<String> fiftyOneDups = java.util.Collections.nCopies(51, MS1);
        var tooMany = Expect.failure(() -> sync.sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(),
                s.projectId(), null, null, null, fiftyOneDups, false,
                List.of(new CaseInput("UNIT", "cap::c1", "Cap case", "Verify 50-milestone cap",
                        null, null, null, null, null, null, null, false)),
                List.of(), null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(tooMany).path()).isEqualTo("milestone_ids");

        List<String> fiftyDups = java.util.Collections.nCopies(50, MS1);
        var atCap = sync.sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(),
                s.projectId(), null, null, null, fiftyDups, false,
                List.of(new CaseInput("UNIT", "cap::c1", "Cap case", "Verify 50-milestone cap",
                        null, null, null, null, null, null, null, false)),
                List.of(), null, Scenario.REASON));
        assertThat(atCap.totalCases()).isEqualTo(1);

        // Rename guards: from == to and from still present in cases are rejected
        Expect.fails(() -> sync.sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(),
                s.projectId(), null, MS1, null, null, false,
                List.of(new CaseInput("UNIT", "cap::c1", "Cap case", "Same ref",
                        null, null, null, null, null, null, null, false)),
                List.of(new RenameInput("cap::c1", "cap::c1")), null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);

        Expect.fails(() -> sync.sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(),
                s.projectId(), null, MS1, null, null, false,
                List.of(
                        new CaseInput("UNIT", "cap::c1", "Cap case", "Still present",
                                null, null, null, null, null, null, null, false),
                        new CaseInput("UNIT", "cap::c2", "New case", "Target",
                                null, null, null, null, null, null, null, false)),
                List.of(new RenameInput("cap::c1", "cap::c2")), null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);

        // Unambiguous receipt canonicalization: one name that holds a comma and two names, under the same operation key, are
        // different requests: OPERATION_CONFLICT
        String saveOpKey = Scenario.uuid();
        sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(saveOpKey, s.projectId(), null, null, "UNIT",
                "Receipt test", "Verify comma-safe receipt digest", null, null, null, null, null, null, null, null,
                null, null, List.of("a,b"), Scenario.REASON));
        Expect.fails(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(saveOpKey, s.projectId(), null, null,
                "UNIT", "Receipt test", "Verify comma-safe receipt digest", null, null, null, null, null, null, null,
                null, null, null, List.of("a", "b"), Scenario.REASON)), ConflictCode.OPERATION_CONFLICT);

        String syncOpKey = Scenario.uuid();
        sync.sync(Scenario.AUTHOR, new TestSyncCommand(syncOpKey, s.projectId(), null, null, null, List.of("a,b"),
                false, List.of(new CaseInput("UNIT", "cap::rcpt", "Receipt sync", "Comma-safe sync receipt",
                        null, null, null, null, null, null, null, false)),
                List.of(), null, Scenario.REASON));
        Expect.fails(() -> sync.sync(Scenario.AUTHOR, new TestSyncCommand(syncOpKey, s.projectId(), null, null, null,
                List.of("a", "b"), false,
                List.of(new CaseInput("UNIT", "cap::rcpt", "Receipt sync", "Comma-safe sync receipt",
                        null, null, null, null, null, null, null, false)),
                List.of(), null, Scenario.REASON)), ConflictCode.OPERATION_CONFLICT);

        // A second sync that omits optional fields retains the existing values; saveCase clears them when they are sent empty
        sync.sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(), s.projectId(), null, MS1, null, null, false,
                List.of(new CaseInput("UNIT", "cap::retain", "Retain title", "Retain purpose",
                        "Pre-A", "Steps-A", "Expected-A", "P1", "junit", "src/RetainTest.java", List.of("keep"), false)),
                List.of(), null, Scenario.REASON));
        sync.sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(), s.projectId(), null, MS1, null, null, false,
                List.of(new CaseInput("UNIT", "cap::retain", "Retain title 2", "Retain purpose 2",
                        null, null, null, null, null, null, null, false)),
                List.of(), null, Scenario.REASON));
        var retained = s.bean(TestCaseRepository.class)
                .findByRefHash(s.projectId(), org.veridger.domain.value.TestCaseKey.of("cap::retain", "test_ref").hash())
                .orElseThrow();
        assertThat(retained.title()).isEqualTo("Retain title 2");
        assertThat(retained.purpose()).isEqualTo("Retain purpose 2");
        assertThat(retained.preconditions()).isEqualTo("Pre-A");
        assertThat(retained.steps()).isEqualTo("Steps-A");
        assertThat(retained.expectedResult()).isEqualTo("Expected-A");
        assertThat(retained.priority()).isEqualTo(org.veridger.domain.rule.TestCasePriority.P1);
        assertThat(retained.framework()).isEqualTo("junit");
        assertThat(retained.sourcePath()).isEqualTo("src/RetainTest.java");
        assertThat(retained.tags()).isEqualTo("keep");

        // Tags that are not given stay, an empty list clears them and a list replaces them, on a sync and on a save alike
        assertThat(syncedTags(s, null)).isEqualTo("keep");
        assertThat(syncedTags(s, List.of())).isNull();
        assertThat(syncedTags(s, List.of("b", "a", "b"))).isEqualTo("a,b");
        assertThat(savedTags(s, null)).isEqualTo("a,b");
        assertThat(savedTags(s, List.of())).isNull();
        assertThat(savedTags(s, List.of("d", "c", "d"))).isEqualTo("c,d");

        // Case-insensitive state parsing on saveCase (" retired " -> RETIRED)
        var unlinkedForRetire = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(),
                null, null, "MANUAL", "Retire case", "Verifies case-insensitive state", null, null, null, null, null,
                null, null, null, null, null, null, Scenario.REASON));
        var retiredCase = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(),
                unlinkedForRetire.id(), unlinkedForRetire.version(), null, null, null, null, null, null, null, null,
                null, null, null, " retired ", null, null, Scenario.REASON));
        assertThat(retiredCase.state()).isEqualTo("RETIRED");

        // Unlinking a disabled milestone link is allowed even when test_gate=on (consistent with TestCaseSaveOperation)
        sync.sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(), s.projectId(), null, MS1, null, null, false,
                List.of(new CaseInput("UNIT", "cap::dis", "Disabled case", "Disabled link unlink test",
                        null, null, null, null, null, null, null, true)),
                List.of(), null, Scenario.REASON));
        var disCase = s.bean(TestCaseRepository.class)
                .findByRefHash(s.projectId(), org.veridger.domain.value.TestCaseKey.of("cap::dis", "test_ref").hash())
                .orElseThrow();
        String ms1Id = milestoneId(s, MS1);
        s.bean(LinkService.class).link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "test_case_milestone",
                disCase.id(), ms1Id, Scenario.REASON, true));
        assertThat(s.bean(TestCaseRepository.class).findMilestoneLink(s.projectId(), disCase.id(), ms1Id)).isEmpty();

        // TestMilestonePin self-heals when an existing milestone lacks a test_ms_summary row
        s.ctx().jdbc().sql("DELETE FROM test_ms_summary WHERE project_id = ? AND milestone_id = ?")
                .param(s.projectId()).param(ms1Id).update();
        s.bean(org.veridger.database.repository.TestMilestonePin.class).pin(s.projectId(), ms1Id);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_ms_summary WHERE project_id = ? AND milestone_id = ?").param(s.projectId()).param(ms1Id).query(Long.class).single()).isEqualTo(1);
        assertThatThrownBy(() -> s.bean(org.veridger.database.repository.TestMilestonePin.class)
                .pin(s.projectId(), "no-such-ms")).isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
    }

    @Test
    @DisplayName("V17-09: direct V60 test_case (id = prior_id) -> TestCaseV17Backfill coordinator end-to-end with 1,000-case scale, negative classifications, seq sync, idempotency, and rollback on failure")
    void v55ToV56ToBackfillCoordinatorEndToEndWithScaleAndRollback() {
        java.time.Instant t0 = java.time.Instant.parse("2026-12-16T00:00:00Z");
        Timestamp ts = Timestamp.from(t0);
        try (var schema = org.veridger.testing.database.TestDatabase.shared().newSchema()) {
            javax.sql.DataSource ds = schema.dataSource();
            var jdbc = org.springframework.jdbc.core.simple.JdbcClient.create(ds);
            var clock = java.time.Clock.fixed(t0, java.time.ZoneOffset.UTC);
            assertThat(org.veridger.testing.database.TestSchemaServices.migrator(ds,
                    new org.veridger.database.schema.SchemaProperties(
                            org.veridger.database.schema.SchemaProperties.DEFAULT_LOCATION, true, schema.name()), clock)
                    .migrate()).contains(60);

            // Seed two V60 projects with Stage-2 pending cases (id = prior_id):
            // 'big' (1,000 cases covering all 8 kinds + negative cases + 6 child tables)
            // and 'allsec' (1 automated case reclassified away from UNIT so UNIT seq must reset to 0)
            jdbc.sql("INSERT INTO project (id, code, title, display_name, next_issue_no, next_tc_no, next_tp_no, next_tr_no, "
                    + "version, created_by) VALUES "
                    + "('big', 'BIG', 'Big Project', 'Big Project', 1, 1000, 1, 1, 1, 'user:owner'), "
                    + "('allsec', 'SEC', 'Sec Project', 'Sec Project', 1, 1, 1, 1, 1, 'user:owner')").update();
            jdbc.sql("INSERT INTO milestone (id, project_id, name, description, status, sort_order) VALUES "
                    + "('ms-big', 'big', '16.1.0', NULL, 'ACTIVE', 1), ('ms-sec', 'allsec', '16.1.0', NULL, 'ACTIVE', 1)")
                    .update();

            // Batch insert 1,000 cases for 'big': 8 explicit kind cases + 4 negative-unit cases + 988 unit cases
            var jdbcTemplate = new org.springframework.jdbc.core.JdbcTemplate(ds);
            List<@Nullable Object[]> bigRows = new java.util.ArrayList<>(1000);
            @Nullable String[][] explicit = {
                    { "org.veridger.MathTest#add()", "junit5", "Math add", "src/test/MathTest.java", "unit" },
                    { "org.veridger.DbIntegrationTest#save()", "junit5", "DB save", "src/test/DbIntegrationTest.java", "int" },
                    { "org.veridger.CheckoutE2ETest#flow()", "junit5", "E2E flow", "src/test/CheckoutE2ETest.java", "e2e" },
                    { "org.veridger.CsrfSecurityTest#block()", "junit5", "CSRF block", "src/test/CsrfSecurityTest.java", "sec" },
                    { "org.veridger.ViewportUiTest#mobile()", "junit5", "Mobile UI", "src/test/ViewportUiTest.java", "ui" },
                    { "org.veridger.MigrateCliTest#run()", "junit5", "CLI run", "ledger-cli/src/test/MigrateCliTest.java", "cli" },
                    { "org.veridger.LegacyImportTest#v1x()", "junit5", "1x import", "ledger-migrate-1x/src/test/LegacyImportTest.java", "mig" },
                    { "manual:smoke-check", null, "Manual smoke", null, null },
                    { "UuidParserTest#parsesUuid", "junit5", "UUID parser", "ledger-domain/src/test/UuidParserTest.java", null },
                    { "HttpClientTest#get", "junit5", "HTTP get", "ledger-domain/src/test/HttpClientTest.java", null },
                    { "AuditLogTest#appends", "junit5", "Audit append", "ledger-domain/src/test/AuditLogTest.java", null },
                    { "ClipHelperTest#includeClip", "junit5", "Clip helper", "ledger-domain/src/test/ClipHelperTest.java", null }
            };
            for (int i = 1; i <= 1000; i++) {
                String id = String.format("BIG-TC-%06d", i);
                String key;
                String fw;
                String name;
                String src;
                String tags;
                if (i <= explicit.length) {
                    key = explicit[i - 1][0];
                    fw = explicit[i - 1][1];
                    name = explicit[i - 1][2];
                    src = explicit[i - 1][3];
                    tags = explicit[i - 1][4];
                } else {
                    key = "org.veridger.domain.ScaleUnitTest#case" + i + "()";
                    fw = "junit5";
                    name = "Scale case " + i;
                    src = "ledger-domain/src/test/ScaleUnitTest.java";
                    tags = "unit";
                }
                String refHash = fw == null ? null : Sha256.ofText(key).hex();
                String refKey = refHash != null ? refHash : "manual:" + id;
                bigRows.add(new @Nullable Object[] { id, "big", fw == null ? "MANUAL" : "UNIT", i, i, id, name,
                        fw == null ? null : key, refHash, refKey, fw, src, tags,
                        id, "ACTIVE", 0, "claude:a", ts, "claude:a", ts });
            }
            jdbcTemplate.batchUpdate("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, "
                    + "test_ref, test_ref_hash, test_ref_key, framework, source_path, case_tags, prior_id, state, version, "
                    + "created_by, created_at, updated_by, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", bigRows);
            jdbc.sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, test_ref, "
                    + "test_ref_hash, test_ref_key, framework, source_path, case_tags, prior_id, state, version, "
                    + "created_by, created_at, updated_by, updated_at) VALUES "
                    + "('SEC-TC-000001', 'allsec', 'UNIT', 1, 1, 'SEC-TC-000001', 'CSRF', "
                    + "'org.veridger.AuthSecurityTest#csrf()', :h, :h, 'junit5', 'src/test/AuthSecurityTest.java', 'sec', "
                    + "'SEC-TC-000001', 'ACTIVE', 0, 'claude:a', :ts, 'claude:a', :ts)")
                    .param("h", Sha256.ofText("org.veridger.AuthSecurityTest#csrf()").hex()).param("ts", ts).update();

            // Seed all 6 child tables on BIG-TC-000004 (SEC) and BIG-TC-000001 (UNIT)
            jdbc.sql("INSERT INTO test_case_milestone (project_id, case_id, milestone_id, disabled_flag, linked_seq, "
                    + "linked_by, linked_at) VALUES "
                    + "('big', 'BIG-TC-000001', 'ms-big', 0, 1, 'claude:a', :ts), "
                    + "('big', 'BIG-TC-000004', 'ms-big', 0, 1, 'claude:a', :ts)")
                    .param("ts", ts).update();
            jdbc.sql("INSERT INTO test_run (id, project_id, milestone_id, run_no, run_key, params_sha256, source, "
                    + "expected_shards, state, publish_seq, pass_count, fail_count, error_count, skip_count, "
                    + "flaky_count, created_by, created_at, published_at, version) VALUES "
                    + "('BIG-TR-0001', 'big', 'ms-big', 1, 'rk1', :s1, 'LOCAL', 1, 'PUBLISHED', 2, 1, 1, 0, 0, 0, 'claude:a', :ts, :ts, 1)")
                    .param("s1", "2".repeat(64)).param("ts", ts).update();
            jdbc.sql("INSERT INTO test_result (run_id, case_id, shard_no, outcome, flaky_flag, attempts) VALUES "
                    + "('BIG-TR-0001', 'BIG-TC-000001', 1, 'PASS', 0, 1), ('BIG-TR-0001', 'BIG-TC-000004', 1, 'FAIL', 0, 1)")
                    .update();
            jdbc.sql("INSERT INTO test_case_state (project_id, milestone_id, case_id, outcome, flaky_flag, "
                    + "last_run_id, publish_seq, result_at) VALUES "
                    + "('big', 'ms-big', 'BIG-TC-000004', 'FAIL', 0, 'BIG-TR-0001', 2, :ts)")
                    .param("ts", ts).update();
            jdbc.sql("INSERT INTO test_case_waiver (id, project_id, milestone_id, case_id, waiver_kind, "
                    + "reason, state, requested_by, requested_at, version) VALUES "
                    + "('w-big', 'big', 'ms-big', 'BIG-TC-000004', 'FAIL', 'known', 'REQUESTED', 'claude:a', :ts, 0)")
                    .param("ts", ts).update();
            jdbc.sql("INSERT INTO test_scope_member (owner_entity, owner_id, case_id, project_id, milestone_id) "
                    + "VALUES ('ISSUE', 'BIG-I-0001', 'BIG-TC-000004', 'big', 'ms-big')").update();
            jdbc.sql("INSERT INTO test_case_alias (project_id, old_case_id, new_case_id, recorded_by, recorded_at) "
                    + "VALUES ('big', 'BIG-TC-000004', 'BIG-TC-000001', 'claude:a', :ts)")
                    .param("ts", ts).update();

            // Run real TestCaseV17Backfill coordinator with real Spring JDBC TransactionInterceptor
            var txManager = new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds);
            var pinner = new org.veridger.application.gate.ProjectPinner(
                    org.mockito.Mockito.mock(org.veridger.database.repository.ProjectRepository.class)) {
                @Override
                public void pin(org.veridger.domain.value.ProjectId projectId) {
                    jdbc.sql("UPDATE project SET version = version WHERE id = ?").param(projectId.value()).update();
                }
            };
            var sqlBuilder = new org.veridger.database.repository.SqlBuilder(ds);
            var repo = new org.veridger.database.repository.TestCaseV17BackfillRepository(jdbc, sqlBuilder);
            java.util.function.Function<org.veridger.database.repository.TestCaseV17BackfillRepository, TestCaseV17Backfill> wireCoordinator = r -> {
                var worker = new org.veridger.application.admin.TestCaseV17Renumbering(r, pinner);
                var proxyFactory = new org.springframework.aop.framework.ProxyFactory(worker);
                var txAttrSource = new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource();
                proxyFactory.addAdvice(new org.springframework.transaction.interceptor.TransactionInterceptor(
                        (org.springframework.transaction.TransactionManager) txManager, txAttrSource));
                return new TestCaseV17Backfill((org.veridger.application.admin.TestCaseV17Renumbering) proxyFactory.getProxy());
            };
            var coordinator = wireCoordinator.apply(repo);

            // First verify per-project rollback on an injected failure mid-project
            var failingRepo = new org.veridger.database.repository.TestCaseV17BackfillRepository(jdbc, sqlBuilder) {
                private int count;

                @Override
                public void renumberCase(TestCaseRepository.Case oldCase, String newId, String newKind,
                        long newKindSeq, String newTitle, String newPurpose) {
                    super.renumberCase(oldCase, newId, newKind, newKindSeq, newTitle, newPurpose);
                    if ("big".equals(oldCase.projectId()) && ++count == 5) {
                        throw new IllegalStateException("injected mid-project failure");
                    }
                }
            };
            var failingCoordinator = wireCoordinator.apply(failingRepo);
            org.assertj.core.api.Assertions.assertThatThrownBy(failingCoordinator::backfill)
                    .isInstanceOf(IllegalStateException.class).hasMessage("injected mid-project failure");
            // 'allsec' (ordered before 'big') committed in its own transaction, while 'big' rolled back completely (1,000 intact)
            assertThat(jdbc.sql("SELECT id FROM test_case WHERE project_id = 'allsec'").query(String.class).list())
                    .containsExactly("SEC-TC-SEC-0001");
            assertThat(jdbc.sql("SELECT COUNT(*) FROM test_case WHERE project_id = 'big' AND id LIKE 'BIG-TC-00%'")
                    .query(Long.class).single()).isEqualTo(1000L);

            // Retry with real coordinator resumes cleanly and renumbers only remaining 'big' (1,000 cases)
            List<TestCaseV17Backfill.Renumbered> done = coordinator.backfill();
            assertThat(done).extracting(TestCaseV17Backfill.Renumbered::projectId, TestCaseV17Backfill.Renumbered::cases)
                    .containsExactly(org.assertj.core.groups.Tuple.tuple("big", 1000));

            // Verify all 8 kinds, negative unit cases stayed UNIT (1 + 4 + 988 = 993), and allseq UNIT reset to 0
            assertThat(jdbc.sql("SELECT kind_code || '=' || next_no FROM test_case_seq WHERE project_id = 'big' ORDER BY kind_code")
                    .query(String.class).list())
                    .containsExactly("CLI=1", "E2E=1", "INT=1", "MANUAL=1", "MIG=1", "SEC=1", "UI=1", "UNIT=993");
            assertThat(jdbc.sql("SELECT kind_code || '=' || next_no FROM test_case_seq WHERE project_id = 'allsec' ORDER BY kind_code")
                    .query(String.class).list())
                    .containsExactly("SEC=1", "UNIT=0");

            // All 6 child tables repointed to BIG-TC-SEC-0001 and BIG-TC-UNIT-0001
            assertThat(jdbc.sql("SELECT case_id FROM test_case_milestone WHERE project_id = 'big' ORDER BY case_id")
                    .query(String.class).list()).containsExactly("BIG-TC-SEC-0001", "BIG-TC-UNIT-0001");
            assertThat(jdbc.sql("SELECT case_id FROM test_result WHERE run_id = 'BIG-TR-0001' ORDER BY case_id")
                    .query(String.class).list()).containsExactly("BIG-TC-SEC-0001", "BIG-TC-UNIT-0001");
            assertThat(jdbc.sql("SELECT case_id FROM test_case_state WHERE project_id = 'big'")
                    .query(String.class).list()).containsExactly("BIG-TC-SEC-0001");
            assertThat(jdbc.sql("SELECT case_id FROM test_case_waiver WHERE id = 'w-big'")
                    .query(String.class).single()).isEqualTo("BIG-TC-SEC-0001");
            assertThat(jdbc.sql("SELECT case_id FROM test_scope_member WHERE owner_id = 'BIG-I-0001'")
                    .query(String.class).single()).isEqualTo("BIG-TC-SEC-0001");
            assertThat(jdbc.sql("SELECT old_case_id || '->' || new_case_id FROM test_case_alias WHERE project_id = 'big'")
                    .query(String.class).single()).isEqualTo("BIG-TC-SEC-0001->BIG-TC-UNIT-0001");

            // Second run is strictly idempotent
            assertThat(coordinator.backfill()).isEmpty();
        }
    }

    @Test
    @DisplayName("V17-07b: every way back into the count of a milestone runs the case again (a console reactivation, a reactivation with a new test_ref in one save) and ends an approved waiver; a change of source_path or tags names the same automated test, so its result stays")
    void reactivationPathsResetAndPathOrTagChangesKeepTheResult(Scenario s) {
        enable(s);
        String ms1Id = milestoneId(s, MS1);
        TestSyncService sync = s.bean(TestSyncService.class);
        ConsoleTestService console = s.bean(ConsoleTestService.class);
        TestCaseRepository caseRepo = s.bean(TestCaseRepository.class);
        TestStandings standings = s.bean(TestStandings.class);
        TestCaseSaveResult beta = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT", "Beta case", "Beta purpose",
                null, null, null, "P1", "v1707b::beta", "junit", "src/BetaTest.java", List.of("core"),
                null, List.of(ms1Id), null, Scenario.REASON));

        // 1. source_path and tags do not change which automated test the case runs: the result of that test stays
        pass(s, "v1707b::beta");
        assertThat(standings.of(s.projectId(), ms1Id).get(beta.id())).isEqualTo(TestStanding.MET);
        TestCaseRepository.Case stored = caseRepo.findCase(s.projectId(), beta.id()).orElseThrow();
        console.editCase(TestOwners.OWNER, new EditCaseCommand(s.projectId(), beta.id(), stored.version(), stored.title(),
                stored.purpose(), null, null, null, "P1", stored.testRef(), stored.framework(), "src/moved/BetaTest.java",
                "core,moved", null, "move the source of the test", Scenario.uuid()));
        assertThat(caseRepo.findCase(s.projectId(), beta.id()).orElseThrow().sourcePath()).isEqualTo("src/moved/BetaTest.java");
        assertThat(standings.of(s.projectId(), ms1Id).get(beta.id())).isEqualTo(TestStanding.MET);

        // 2. a reactivation in the console runs the case again
        stored = caseRepo.findCase(s.projectId(), beta.id()).orElseThrow();
        console.editCase(TestOwners.OWNER, new EditCaseCommand(s.projectId(), beta.id(), stored.version(), stored.title(),
                stored.purpose(), null, null, null, "P1", stored.testRef(), stored.framework(), stored.sourcePath(),
                stored.tags(), "RETIRED", "retire in the console", Scenario.uuid()));
        stored = caseRepo.findCase(s.projectId(), beta.id()).orElseThrow();
        console.editCase(TestOwners.OWNER, new EditCaseCommand(s.projectId(), beta.id(), stored.version(), stored.title(),
                stored.purpose(), null, null, null, "P1", stored.testRef(), stored.framework(), stored.sourcePath(),
                stored.tags(), "ACTIVE", "reactivate in the console", Scenario.uuid()));
        assertThat(standings.of(s.projectId(), ms1Id).get(beta.id())).isEqualTo(TestStanding.NOT_RUN);

        // 3. an approved waiver ends when the case leaves and comes back, and a reactivation that also names a new
        // test_ref in the same save counts neither the old result nor the waiver
        var waiver = (org.veridger.application.write.WriteResult.TestWaiverResult) s.bean(BatchService.class).batch(
                Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestWaiver(s.projectId(), "request", ms1Id,
                        null, null, "v1707b::beta", "NOT_RUN", null, null, Scenario.REASON))).results().getFirst();
        s.bean(org.veridger.application.write.ReviewService.class).review(Scenario.REVIEWER,
                new org.veridger.application.write.TransitionCommand(Scenario.uuid(), "test_waiver", waiver.waiverId(),
                        waiver.version(), "APPROVED", Scenario.REASON, null, null, null));
        assertThat(standings.of(s.projectId(), ms1Id).get(beta.id())).isEqualTo(TestStanding.WAIVED);
        pass(s, "v1707b::beta");
        stored = caseRepo.findCase(s.projectId(), beta.id()).orElseThrow();
        TestCaseSaveResult retired = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), beta.id(), stored.version(), null, null, null, null, null, null, null,
                null, null, null, null, "RETIRED", null, null, Scenario.REASON));
        TestCaseSaveResult back = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), beta.id(), retired.version(), null, null, null, null, null, null, null,
                "v1707b::gamma", null, null, null, "ACTIVE", null, null, Scenario.REASON));
        assertThat(back.state()).isEqualTo("ACTIVE");
        assertThat(caseRepo.findCase(s.projectId(), beta.id()).orElseThrow().testRef()).isEqualTo("v1707b::gamma");
        long publishSeq = s.bean(org.veridger.database.repository.TestRunRepository.class)
                .summary(s.projectId(), ms1Id).orElseThrow().publishSeq();
        assertThat(publishSeq).isPositive();
        assertThat(caseRepo.findMilestoneLink(s.projectId(), beta.id(), ms1Id).orElseThrow().linkedSeq())
                .isEqualTo(publishSeq);
        assertThat(standings.of(s.projectId(), ms1Id).get(beta.id())).isEqualTo(TestStanding.NOT_RUN);
        assertThat(s.ctx().jdbc().sql("SELECT state FROM test_case_waiver WHERE id = ?").param(waiver.waiverId())
                .query(String.class).single()).isEqualTo("EXPIRED");
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MilestoneStatus.class, names = {"CLOSED", "ARCHIVED"})
    @DisplayName("V17-07c: a retired case that a closed or archived milestone holds disabled is not brought back by a save or by a sync, alone or together with new identifying fields")
    void aDisabledLinkOfAnInactiveMilestoneRefusesReactivationOnBothPaths(MilestoneStatus inactive, Scenario s) {
        enable(s);
        String ms2Id = milestoneId(s, MS2);
        TestSyncService sync = s.bean(TestSyncService.class);
        CaseInput disabled = new CaseInput("UNIT", "v1707c::one", "One", "Held disabled", null, null, null, null, "junit",
                "src/One.java", List.of("t"), true);
        sync.sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(), s.projectId(), ms2Id, null, null, null, false,
                List.of(disabled), List.of(), null, Scenario.REASON));
        TestCaseRepository caseRepo = s.bean(TestCaseRepository.class);
        String id = s.code() + "-TC-UNIT-0001";
        long version = sync.saveCase(Scenario.AUTHOR, stateAndSelector(s, id, 0L, "RETIRED", null, null, null)).version();
        s.bean(MilestoneService.class).changeStatus(s.projectId(), ms2Id, inactive, true, TestOwners.OWNER);
        TestCaseRepository.Case before = caseRepo.findCase(s.projectId(), id).orElseThrow();

        List<TestCaseSaveCommand> saves = List.of(
                stateAndSelector(s, id, version, "ACTIVE", null, null, null),
                stateAndSelector(s, id, version, "ACTIVE", "v1707c::two", null, null),
                stateAndSelector(s, id, version, "ACTIVE", null, "src/Two.java", null),
                stateAndSelector(s, id, version, "ACTIVE", null, null, List.of("u")));
        for (TestCaseSaveCommand save : saves) {
            Expect.fails(() -> sync.saveCase(Scenario.AUTHOR, save), TransitionCode.MILESTONE_NOT_ACTIVE);
        }
        Expect.fails(() -> sync.sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(), s.projectId(), null, null, null,
                null, false, List.of(disabled), List.of(), null, Scenario.REASON)), TransitionCode.MILESTONE_NOT_ACTIVE);
        assertThat(caseRepo.findCase(s.projectId(), id)).contains(before);

        // while the case stays retired, the milestone neither counts it nor gets it back
        assertThat(sync.saveCase(Scenario.AUTHOR, stateAndSelector(s, id, version, null, null, null, List.of("u"))).state())
                .isEqualTo("RETIRED");
    }

    private static TestCaseSaveCommand stateAndSelector(Scenario s, String id, long version, @Nullable String state,
            @Nullable String testRef, @Nullable String sourcePath, @Nullable List<@Nullable String> tags) {
        return new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), id, version, null, null, null, null, null, null,
                null, testRef, null, sourcePath, tags, state, null, null, Scenario.REASON);
    }
}
