// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.apptest.Refusals.failedWith;
import static org.veridger.apptest.Refusals.refusal;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.ci.CiAuthService;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.ci.CiTokenService;
import org.veridger.application.read.TestReadService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchResult;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ConsoleTestCaseOperation.EditCaseCommand;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestMilestones;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.TestInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.WriteResult.LinkResult;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.application.write.WriteResult.TestWaiverResult;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.veridger.testing.TestOwners;

/**
 * End-to-end tests of the test case catalog of a project: {@code TestCaseSaveOperation}, multi-milestone
 * {@code test_case_milestone} linkage and {@code linked_seq} stale-result guards, Anti-Gaming hard refusals with admin console
 * overrides, and {@code CommonCodeService} {@code TEST_CASE_KIND} and reserved link token validation.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class TestCaseV17Test {

    private static final String MS1 = "17.0.0";
    private static final String MS2 = "17.1.0";

    private static void enable(Scenario s) {
        TestRuns.enable(s, MS1);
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

    private static void pass(Scenario s, String title) {
        TestRuns.publish(s, MS1, "PASS", title);
    }

    private static TestCaseSaveResult save(Scenario s, TestCaseSaveCommand command) {
        return s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, command);
    }

    /** A new unit case without a milestone; {@code version}, {@code tags}, {@code state} and the milestones as a caller sends them. */
    private static TestCaseSaveCommand unitCase(Scenario s, @Nullable Long version, @Nullable List<@Nullable String> tags,
            @Nullable String state, @Nullable List<@Nullable String> milestoneIds) {
        return new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), null, version, "UNIT", "T", "P", null, null, null,
                null, null, null, null, tags, state, milestoneIds, null, null, Scenario.REASON);
    }

    /** An edit of the kind, title and purpose of a case. */
    private static TestCaseSaveCommand edit(Scenario s, String id, @Nullable Long version, @Nullable String kind,
            @Nullable String title, @Nullable String purpose) {
        return new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), id, version, kind, title, purpose, null, null, null,
                null, null, null, null, null, null, null, null, null, Scenario.REASON);
    }

    /** An edit of what counts a case: its state and its tags. */
    private static TestCaseSaveCommand change(Scenario s, String id, long version, @Nullable String state,
            @Nullable List<@Nullable String> tags) {
        return new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), id, version, null, null, null, null, null, null,
                null, null, null, null, tags, state, null, null, null, Scenario.REASON);
    }

    private static TestCaseRepository.Case stored(Scenario s, String id) {
        return s.bean(TestCaseRepository.class).findCase(s.projectId(), id).orElseThrow();
    }

    /** Changes the tags and the state of the case in the console and leaves its text. */
    private static TestCaseSaveResult console(Scenario s, String id, List<String> tags, String state) {
        TestCaseRepository.Case c = stored(s, id);
        return s.bean(ConsoleTestService.class).editCase(TestOwners.OWNER, new EditCaseCommand(s.projectId(), id, c.version(),
                c.title(), c.purpose(), null, null, null, null, null, null, null, tags, state,
                "Changed by the owner in the console", Scenario.uuid()));
    }

    /** The stored tags of the case after a save that gives these tags and another title. */
    private static List<String> savedTags(Scenario s, String id, @Nullable List<@Nullable String> tags) {
        TestCaseRepository.Case before = stored(s, id);
        save(s, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), id, before.version(), null, before.title() + "+",
                null, null, null, null, null, null, null, null, tags, null, null, null, null, Scenario.REASON));
        return TestRuns.tagsOf(s, id);
    }

    private static TestReadService.CaseRow caseRow(Scenario s, String id) {
        return Objects.requireNonNull(s.bean(TestReadService.class).read(new TestReadService.Query(s.projectId(), null, null,
                "case", id, null, null, null, null)).testCase());
    }

    private static TestWaiverResult approvedWaiver(Scenario s, String milestoneId, String caseId) {
        TestWaiverResult waiver = (TestWaiverResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.TestWaiver(s.projectId(), "request", milestoneId, null, caseId, "NOT_RUN", null,
                        null, Scenario.REASON))).results().getFirst();
        s.bean(ReviewService.class).review(Scenario.REVIEWER, new TransitionCommand(Scenario.uuid(), "test_waiver",
                waiver.waiverId(), waiver.version(), "APPROVED", Scenario.REASON, null, null, null));
        return waiver;
    }

    private static String waiverState(Scenario s, TestWaiverResult waiver) {
        return s.ctx().jdbc().sql("SELECT state FROM test_case_waiver WHERE id = ?").param(waiver.waiverId())
                .query(String.class).single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7387")
    @Test
    @DisplayName("V17-01: TestCaseSaveOperation creates cases with every text field, enforces optimistic lock and immutable kind, clears optional fields, and preserves ledger IDs in QA prose")
    void testCaseSaveCreateEditAndProsePreservation(Scenario s) {
        enable(s);
        String issueRef = s.issueId(1);
        String specRef = s.specId(2);

        // 1. Create a manual case with ledger IDs preserved in QA prose
        TestCaseSaveResult manual = save(s, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "MANUAL",
                "Verify fix for " + issueRef,
                "Validates requirement from " + specRef + " against " + issueRef,
                "User signed in per " + specRef,
                "An expired token of " + issueRef,
                "1. Open detail for " + issueRef + "\n2. Verify state",
                "Banner references " + specRef + " cleanly",
                "The session of " + issueRef + " is closed",
                "Staging with " + specRef,
                "P1", List.of(TestRuns.tag(s, "qa"), TestRuns.tag(s, "manual")), null,
                null, List.of(MS1), null, Scenario.REASON));
        assertThat(manual.id()).isEqualTo(s.code() + "-TC-MANUAL-0001");
        assertThat(manual.kind()).isEqualTo("MANUAL");
        assertThat(manual.state()).isEqualTo("ACTIVE");
        assertThat(manual.version()).isZero();
        assertThat(manual.milestoneIds()).containsExactly(milestoneId(s, MS1));

        TestCaseRepository.Case manualRow = stored(s, manual.id());
        assertThat(manualRow.title()).isEqualTo("Verify fix for " + issueRef);
        assertThat(manualRow.purpose()).isEqualTo("Validates requirement from " + specRef + " against " + issueRef);
        assertThat(manualRow.preconditions()).isEqualTo("User signed in per " + specRef);
        assertThat(manualRow.inputs()).isEqualTo("An expired token of " + issueRef);
        assertThat(manualRow.steps()).isEqualTo("1. Open detail for " + issueRef + "\n2. Verify state");
        assertThat(manualRow.expectedResult()).isEqualTo("Banner references " + specRef + " cleanly");
        assertThat(manualRow.postconditions()).isEqualTo("The session of " + issueRef + " is closed");
        assertThat(manualRow.environment()).isEqualTo("Staging with " + specRef);
        assertThat(TestRuns.tagsOf(s, manual.id())).containsExactly("MANUAL", "QA");

        // 2. Two cases may have the same title: the number tells them apart
        TestCaseSaveResult first = TestRuns.newCase(s, "auth::tokenRefresh");
        TestCaseSaveResult second = TestRuns.newCase(s, "auth::tokenRefresh");
        assertThat(first.id()).isEqualTo(s.code() + "-TC-UNIT-0001");
        assertThat(second.id()).isEqualTo(s.code() + "-TC-UNIT-0002");
        assertThat(first.milestoneIds()).isEmpty();

        // 3. Edit guards: missing expected_version, wrong expected_version, immutable kind, blank title
        var missingVer = Expect.failure(() -> save(s, edit(s, manual.id(), null, null, "New title", null)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(missingVer).reason()).isEqualTo(ValidationReason.REQUIRED);

        Expect.fails(() -> save(s, edit(s, manual.id(), 99L, null, "New title", null)), ConflictCode.VERSION_CONFLICT);

        var immutableKind = Expect.failure(() -> save(s, edit(s, manual.id(), 0L, "UNIT", null, null)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(immutableKind).reason()).isEqualTo(ValidationReason.NOT_AN_EDITABLE_FIELD_OF);

        // An edit checks the form of a given kind before it compares it, as a create does
        var lowerKind = Expect.failure(() -> save(s, edit(s, manual.id(), 0L, "manual", null, null)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(lowerKind).reason()).isEqualTo(ValidationReason.TEST_CASE_KIND_FORMAT);

        var blankTitle = Expect.failure(() -> save(s, edit(s, manual.id(), 0L, null, "   ", null)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(blankTitle).satisfies(refusal("title", ValidationReason.MUST_NOT_BE_BLANK));

        // 4. Edit preserving null fields, clearing optional fields with "", and keeping ledger IDs in edited prose
        TestCaseSaveResult editedManual = save(s, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), manual.id(), 0L, null,
                null, "Updated purpose tracking " + issueRef + " and " + specRef,
                "", "", "", "", "", "", "", List.of(), null, null, null, null, Scenario.REASON));
        assertThat(editedManual.version()).isEqualTo(1L);
        TestCaseRepository.Case afterManual = stored(s, manual.id());
        assertThat(afterManual.title()).isEqualTo("Verify fix for " + issueRef);
        assertThat(afterManual.purpose()).isEqualTo("Updated purpose tracking " + issueRef + " and " + specRef);
        assertThat(afterManual.preconditions()).isNull();
        assertThat(afterManual.inputs()).isNull();
        assertThat(afterManual.steps()).isNull();
        assertThat(afterManual.expectedResult()).isNull();
        assertThat(afterManual.postconditions()).isNull();
        assertThat(afterManual.environment()).isNull();
        assertThat(afterManual.priority()).isNull();
        assertThat(TestRuns.tagsOf(s, manual.id())).isEmpty();

        // 5. Read via TestReadService (case and filtered catalog views)
        TestReadService.CaseRow single = caseRow(s, manual.id());
        assertThat(single.id()).isEqualTo(manual.id());
        assertThat(single.milestoneIds()).containsExactly(milestoneId(s, MS1));

        TestReadService.View byKind = s.bean(TestReadService.class).read(new TestReadService.Query(s.projectId(), null, null,
                "catalog", null, "UNIT", "ACTIVE", null, null, null, null, null, 20, null));
        assertThat(byKind.cases()).extracting(TestReadService.CaseRow::id).containsExactly(first.id(), second.id());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7388")
    @Test
    @DisplayName("V17-02: multi-milestone lifecycle via ledger_link(test_case_milestone), ledger_batch(test_case_save + link), independent standings, and unlink/relink linked_seq stale-result guard")
    void multiMilestoneLinkBatchAndStaleResultGuard(Scenario s) {
        enable(s);
        String ms1Id = milestoneId(s, MS1);
        String ms2Id = milestoneId(s, MS2);
        LinkService links = s.bean(LinkService.class);
        TestStandings standings = s.bean(TestStandings.class);

        TestCaseSaveResult existing = TestRuns.newCase(s, "multi::case1", MS1);

        // Atomic batch: create a second case on ms1 AND link the first case onto ms2 via test_case_milestone
        BatchResult batchRes = s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.TestCaseSave(s.projectId(), null, null, "E2E",
                        "Batched E2E case", "Created inside batch", null, null, null, null, null, null, "P2",
                        List.of(TestRuns.tag(s, "e2e")), null, List.of(ms1Id), null, null, Scenario.REASON),
                new BatchOpInput.Link("test_case_milestone", existing.id(), ms2Id, Scenario.REASON, false)));
        assertThat(batchRes.count()).isEqualTo(2);
        TestCaseSaveResult batchedCase = (TestCaseSaveResult) batchRes.results().get(0);
        LinkResult linkedInBatch = (LinkResult) batchRes.results().get(1);
        assertThat(batchedCase.id()).isEqualTo(s.code() + "-TC-E2E-0001");
        assertThat(linkedInBatch.historyId()).isGreaterThan(batchedCase.historyId());
        assertThat(s.ctx().jdbc().sql("SELECT entity_id FROM history WHERE id = ?")
                .param(batchedCase.historyId()).query(String.class).single()).isEqualTo(batchedCase.id());
        assertThat(linkedInBatch.removed()).isFalse();

        // Duplicate link is refused with NOTHING_CHANGES
        Expect.fails(() -> links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "test_case_milestone",
                existing.id(), ms2Id, Scenario.REASON, false)), TransitionCode.NOTHING_CHANGES);

        // Verify case detail lists both milestones
        assertThat(caseRow(s, existing.id()).milestoneIds()).containsExactlyInAnyOrder(ms1Id, ms2Id);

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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7389")
    @Test
    @DisplayName("V17-03: Anti-Gaming hard refuses Channel.AUTHOR on unlink, disable and retire (TEST_CASE_UNMET_PROTECTED and TEST_SCOPE_REDUCED) while Channel.ADMIN console overrides succeed")
    void antiGamingAuthorHardRefusalsAndAdminOverrides(Scenario s) {
        enable(s);
        String ms1Id = milestoneId(s, MS1);
        TestCaseSaveResult c1 = TestRuns.newCase(s, "ag::c1", MS1);
        TestCaseSaveResult c2 = TestRuns.newCase(s, "ag::c2", MS1);
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(TestRuns.rule(s, "task", taskIn(s, MS1), "INCLUDE", "CASE", c1.id())));
        List<TestInput> firstOff = List.of(TestRuns.test(s, "ag::c1", true));

        // 1. Unmet c1 on gated active milestone, then c1 met but the SOLE case in the scope of the open task
        for (ValidationReason reason : List.of(ValidationReason.TEST_CASE_UNMET_PROTECTED,
                ValidationReason.TEST_SCOPE_REDUCED)) {
            var unlink = Expect.failure(() -> TestRuns.unlink(s, "ag::c1", ms1Id), ValidationCode.VALIDATION_FAILED);
            assertThat(Expect.firstIssue(unlink).reason()).isEqualTo(reason);
            var disable = Expect.failure(() -> TestRuns.sync(s, MS1, firstOff), ValidationCode.VALIDATION_FAILED);
            assertThat(Expect.firstIssue(disable).reason()).isEqualTo(reason);
            var retire = Expect.failure(() -> save(s, change(s, c1.id(), c1.version(), "RETIRED", null)),
                    ValidationCode.VALIDATION_FAILED);
            assertThat(Expect.firstIssue(retire).reason()).isEqualTo(reason);
            pass(s, "ag::c1");
        }

        // 2. Channel.ADMIN (owner console) overrides succeed cleanly on unmet cases and open scopes
        assertThat(console(s, c2.id(), List.of(), "RETIRED").state()).isEqualTo("RETIRED");
        s.bean(ConsoleTestService.class).changeCaseMilestone(TestOwners.OWNER, c1.id(), ms1Id, true, Scenario.uuid());
        assertThat(s.bean(TestCaseRepository.class).findMilestoneLink(s.projectId(), c1.id(), ms1Id)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7390")
    @Test
    @DisplayName("V17-04: CommonCodeService rejects lowercase TEST_CASE_KIND and reserved structural link tokens in RELATION_KIND, while accepting custom uppercase TEST_CASE_KIND")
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

        var saveLower = Expect.failure(() -> save(s, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), null, null,
                "perf", "Lowercase kind", "Verify unified format error", null, null, null, null, null, null, null, null,
                null, null, null, null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(saveLower).reason()).isEqualTo(ValidationReason.TEST_CASE_KIND_FORMAT);

        // The tokens of the structural links of a case are refused in RELATION_KIND
        for (String token : List.of("test_case_milestone", "test_case_spec")) {
            var reserved = Expect.failure(() -> codes.set(new CodeCommand("RELATION_KIND", token,
                    "예약 토큰", "Reserved", null, null, 90, null), TestOwners.OWNER), ValidationCode.VALIDATION_FAILED);
            assertThat(Expect.firstIssue(reserved).reason()).isEqualTo(ValidationReason.RESERVED_LINK_TOKEN);
        }

        // Valid uppercase TEST_CASE_KIND code is accepted and usable for new test case creation
        String customKind = "PERF_" + s.code();
        codes.set(new CodeCommand("TEST_CASE_KIND", customKind, "성능 테스트", "Performance", null, null, 90, null),
                TestOwners.OWNER);
        TestCaseSaveResult created = save(s, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), null, null, customKind,
                "Latency budget check", "Verify p95 latency stays within SLA", null, null, null, null, null, null, "P2",
                null, null, null, null, null, Scenario.REASON));
        assertThat(created.id()).isEqualTo(s.code() + "-TC-" + customKind + "-0001");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9916")
    @Test
    @DisplayName("V17-06: Cross-milestone selector mutation protection, control-char guards, the bounds of a saved case, console link guards and the filter of active milestones")
    void selectorMutationAntiGamingAndEdgeHardening(Scenario s) {
        enable(s);
        String ms1Id = milestoneId(s, MS1);
        String ms2Id = milestoneId(s, MS2);
        ConsoleTestService console = s.bean(ConsoleTestService.class);
        TestCaseSaveResult failing = TestRuns.newCase(s, "critical::fail", MS1, MS2);

        // 1. An open task in MS2 holds the case by its tag: an edit that drops the tag is REFUSED and changes nothing
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(TestRuns.rule(s, "task", taskIn(s, MS2), "INCLUDE", "TAG", "critical")));
        var crossMsTagDrop = Expect.failure(() -> save(s, change(s, failing.id(), failing.version(), null,
                List.of(TestRuns.tag(s, "evaded")))), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(crossMsTagDrop).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);
        assertThat(TestRuns.tagsOf(s, failing.id())).containsExactly("CRITICAL");

        // 2. Control/Bidi characters in the framework or the path of a test are refused
        for (TestInput bad : List.of(
                new TestInput("critical::fail", "UNIT", List.of(failing.id()), "junit\u202Ebad", null, null),
                new TestInput("critical::fail", "UNIT", List.of(failing.id()), null, "src/test/Bad\u0007Path.java", null))) {
            var refused = Expect.failure(() -> TestRuns.sync(s, MS1, List.of(bad)), ValidationCode.VALIDATION_FAILED);
            assertThat(Expect.firstIssue(refused).reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        }

        // 3. TestCaseSaveOperation validation boundaries: expected_version/state/milestone_ids/tags
        var versionOnCreate = Expect.failure(() -> save(s, unitCase(s, 1L, null, null, null)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(versionOnCreate).path()).isEqualTo("expected_version");

        var stateOnCreate = Expect.failure(() -> save(s, unitCase(s, null, null, "RETIRED", null)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(stateOnCreate).path()).isEqualTo("state");

        var missingVersionOnEdit = Expect.failure(() -> save(s, edit(s, failing.id(), null, null, "T", "P")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(missingVersionOnEdit).path()).isEqualTo("expected_version");

        var negVersionOnEdit = Expect.failure(() -> save(s, edit(s, failing.id(), -1L, null, "T", "P")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(negVersionOnEdit).reason()).isEqualTo(ValidationReason.MUST_NOT_BE_NEGATIVE);

        var msOnEdit = Expect.failure(() -> save(s, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), failing.id(),
                0L, null, "T", "P", null, null, null, null, null, null, null, null, null, List.of(ms1Id), null, null,
                Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(msOnEdit).path()).isEqualTo("milestone_ids");

        var tooManyMs = Expect.failure(() -> save(s, unitCase(s, null, null, null,
                Collections.nCopies(TestCaseSaveCommand.MAX_MILESTONES + 1, ms1Id))), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(tooManyMs).reason()).isEqualTo(ValidationReason.MUST_HOLD_ITEMS);

        // A blank tag is refused, never skipped
        var blankTag = Expect.failure(() -> save(s, unitCase(s, null, Arrays.asList(" ", "", null), null, null)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(blankTag).path()).isEqualTo("tags[0]");
        assertThat(Expect.firstIssue(blankTag).reason()).isEqualTo(ValidationReason.MUST_NOT_BE_BLANK);
        TestCaseSaveResult noTags = save(s, unitCase(s, null, List.of(), null, null));
        assertThat(TestRuns.tagsOf(s, noTags.id())).isEmpty();

        // 4. ConsoleTestCaseOperation link boundary guards: NOTHING_CHANGES, RETIRED case, and CLOSED milestone
        Expect.fails(() -> console.changeCaseMilestone(TestOwners.OWNER, noTags.id(), ms1Id, true, Scenario.uuid()),
                TransitionCode.NOTHING_CHANGES);
        console.changeCaseMilestone(TestOwners.OWNER, noTags.id(), ms1Id, false, Scenario.uuid());
        Expect.fails(() -> console.changeCaseMilestone(TestOwners.OWNER, noTags.id(), ms1Id, false, Scenario.uuid()),
                TransitionCode.NOTHING_CHANGES);
        console(s, noTags.id(), List.of(), "RETIRED");
        Expect.refused(() -> console.changeCaseMilestone(TestOwners.OWNER, noTags.id(), ms2Id, false, Scenario.uuid()), "a",
                ValidationReason.TEST_CASE_NOT_IN_MILESTONE, noTags.id());

        s.bean(MilestoneService.class).add(s.projectId(), "16.9.0", null);
        String closedMsId = milestoneId(s, "16.9.0");
        s.bean(MilestoneService.class).changeStatus(s.projectId(), closedMsId, MilestoneStatus.CLOSED, true,
                TestOwners.OWNER);
        Expect.fails(() -> console.changeCaseMilestone(TestOwners.OWNER, failing.id(), closedMsId, false, Scenario.uuid()),
                TransitionCode.MILESTONE_NOT_ACTIVE);

        // 5. TestMilestones activeMilestones validation: a blank name or id is missing, a control character is refused as such
        TestMilestones tm = s.bean(TestMilestones.class);
        Expect.refused(() -> tm.activeMilestones(s.projectId(), null, null, List.of(" "), null), "milestone_ids",
                ValidationReason.REQUIRED);
        Expect.refused(() -> tm.activeMilestones(s.projectId(), null, null, null, List.of(" ")), "milestones",
                ValidationReason.REQUIRED);
        Expect.refused(() -> tm.activeMilestones(s.projectId(), null, null, List.of("\t"), null), "milestone_ids",
                ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009");
        Expect.refused(() -> tm.activeMilestones(s.projectId(), null, null, null, List.of("\t")), "milestones",
                ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7393")
    @Test
    @DisplayName("V17-07: Inactive milestone protection, reactivation stale-result reset, save no-op guard, and sync idempotency")
    void inactiveMilestoneProtectionResetNoOpAndIdempotentSync(Scenario s) {
        enable(s);
        String ms1Id = milestoneId(s, MS1);
        String ms2Id = milestoneId(s, MS2);
        TestStandings standings = s.bean(TestStandings.class);

        // 1. No-op saveCase edit throws NOTHING_CHANGES without version bump or history row
        TestCaseSaveResult c1 = TestRuns.newCase(s, "core::alpha", MS1);
        long histBeforeNoOp = s.historyCount();
        Expect.fails(() -> save(s, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), c1.id(), c1.version(), null,
                "core::alpha", "Verify core::alpha", null, null, null, null, null, null, null, List.of("CORE"), "ACTIVE",
                null, null, null, Scenario.REASON)), TransitionCode.NOTHING_CHANGES);
        assertThat(stored(s, c1.id()).version()).isEqualTo(c1.version());
        assertThat(s.historyCount()).isEqualTo(histBeforeNoOp);

        // 2. An idempotent test_sync re-run creates no history rows and no version bump
        List<TestInput> suite = TestRuns.tests(s, "core::alpha", "core::beta");
        assertThat(TestRuns.sync(s, MS1, suite).historyId()).isNotNull();
        long histAfterFirstSync = s.historyCount();
        long summaryVerAfterFirst = summaryVersion(s, ms1Id);
        var secondSync = TestRuns.sync(s, MS1, suite);
        assertThat(secondSync.milestoneLinked()).isZero();
        assertThat(secondSync.unlinkedCases()).isZero();
        assertThat(secondSync.historyId()).isNull();
        assertThat(s.historyCount()).isEqualTo(histAfterFirstSync);
        assertThat(summaryVersion(s, ms1Id)).isEqualTo(summaryVerAfterFirst);

        // 3. PASS -> retire -> reactivate via saveCase -> standing must be NOT_RUN (no stale PASS revival)
        pass(s, "core::alpha");
        assertThat(standings.of(s.projectId(), ms1Id).get(c1.id())).isEqualTo(TestStanding.MET);
        var retired = save(s, change(s, c1.id(), c1.version(), "RETIRED", null));
        // a retired case is written back by a person, never by a sync
        var syncOfRetired = Expect.failure(() -> TestRuns.sync(s, MS1, suite), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(syncOfRetired).reason()).isEqualTo(ValidationReason.TEST_CASES_RETIRED);
        save(s, change(s, c1.id(), retired.version(), "ACTIVE", null));
        assertThat(standings.of(s.projectId(), ms1Id).get(c1.id())).isEqualTo(TestStanding.NOT_RUN);

        // 4. CLOSED milestone protection against author unlink, retire, and selector mutation
        TestCaseSaveResult closedCase = TestRuns.newCase(s, "closed-tag::fails", MS2);
        TestRuns.publish(s, MS2, "FAIL", "closed-tag::fails");
        // a case that passed and was retired before the milestone closed: its record of the closed milestone stays retired
        TestCaseSaveResult retiredInClosed = TestRuns.newCase(s, "closed-tag::retired", MS2);
        TestRuns.publish(s, MS2, "PASS", "closed-tag::retired");
        long retiredVersion = save(s, change(s, retiredInClosed.id(), retiredInClosed.version(), "RETIRED", null)).version();
        s.bean(MilestoneService.class).changeStatus(s.projectId(), ms2Id, MilestoneStatus.CLOSED, true, TestOwners.OWNER);

        Expect.fails(() -> TestRuns.unlink(s, "closed-tag::fails", ms2Id), TransitionCode.MILESTONE_NOT_ACTIVE);
        Expect.fails(() -> save(s, change(s, closedCase.id(), closedCase.version(), "RETIRED", null)),
                TransitionCode.MILESTONE_NOT_ACTIVE);
        Expect.fails(() -> save(s, change(s, closedCase.id(), closedCase.version(), null, List.of(TestRuns.tag(s, "other-tag")))),
                TransitionCode.MILESTONE_NOT_ACTIVE);
        Expect.fails(() -> save(s, change(s, retiredInClosed.id(), retiredVersion, "ACTIVE", null)),
                TransitionCode.MILESTONE_NOT_ACTIVE);
        // a change that leaves the selector as it is (the title) is still taken
        save(s, edit(s, closedCase.id(), closedCase.version(), null, "Closed ms case, renamed", null));
        assertThat(standings.of(s.projectId(), ms2Id).get(closedCase.id())).isEqualTo(TestStanding.FAIL);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9917")
    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MilestoneStatus.class, names = {"CLOSED", "ARCHIVED"})
    @DisplayName("a closed or archived milestone refuses to let a case go, to have it retired and to take its results, alone, in a batch and from CI; its links and its summary stay")
    void anInactiveMilestoneRefusesEveryPath(MilestoneStatus inactive, Scenario s) {
        enable(s);
        String ms1Id = milestoneId(s, MS1);
        TestCaseSaveResult met = TestRuns.newCase(s, "in::met", MS1);
        pass(s, "in::met");
        CiCaller ci = s.bean(CiAuthService.class).authenticateBearer(s.bean(CiTokenService.class).issue(
                new CiTokenService.IssueCommand(s.projectId(), ms1Id, "ci-runner", 7), TestOwners.OWNER).rawToken())
                .orElseThrow();
        s.bean(MilestoneService.class).changeStatus(s.projectId(), ms1Id, inactive, true, TestOwners.OWNER);
        BatchService batch = s.bean(BatchService.class);
        TestSyncService tests = s.bean(TestSyncService.class);
        TestCaseRepository.Case before = stored(s, met.id());
        long summary = summaryVersion(s, ms1Id);
        List<ThrowingCallable> writes = List.of(
                () -> TestRuns.unlink(s, "in::met", ms1Id),
                () -> batch.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.Link("test_case_milestone",
                        met.id(), ms1Id, Scenario.REASON, true))),
                () -> save(s, change(s, met.id(), met.version(), "RETIRED", null)),
                () -> batch.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestCaseSave(s.projectId(),
                        met.id(), met.version(), null, null, null, null, null, null, null, null, null, null, null, "RETIRED",
                        null, null, null, Scenario.REASON))),
                () -> TestRuns.sync(s, MS1, TestRuns.tests(s, "in::met")),
                () -> pass(s, "in::met"),
                () -> tests.resultsAsCi(ci, new TestResultsCommand(Scenario.uuid(), s.projectId(), ms1Id, null, null, "ci",
                        List.of(TestRuns.result(s, "in::met", "PASS")), Scenario.REASON)));

        for (ThrowingCallable write : writes) {
            assertThatThrownBy(write).satisfies(failedWith(TransitionCode.MILESTONE_NOT_ACTIVE, MS1, inactive.name()));
        }

        assertThat(stored(s, met.id())).isEqualTo(before);
        assertThat(s.bean(TestCaseRepository.class).findMilestoneLink(s.projectId(), met.id(), ms1Id)).isPresent();
        assertThat(summaryVersion(s, ms1Id)).isEqualTo(summary);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9918")
    @Test
    @DisplayName("results name only cases that are on in the milestone: a case that is switched off there, one without a link to it and one of another project are refused at their place, and no run is written")
    void resultsOfACaseThatIsNotOnInTheMilestoneAreRefused(Scenario s) {
        enable(s);
        TestRuns.sync(s, MS1, List.of(TestRuns.test(s, "on::one", false), TestRuns.test(s, "off::two", true)));
        String on = TestRuns.caseId(s, "on::one");
        List<String> refused = List.of(TestRuns.caseId(s, "off::two"), TestRuns.newCase(s, "un::linked", MS2).id(),
                TestRuns.caseOfAnotherProject(s));

        for (String caseId : refused) {
            Expect.refused(() -> s.bean(TestSyncService.class).results(Scenario.AUTHOR, new TestResultsCommand(
                    Scenario.uuid(), s.projectId(), null, MS1, null, "linux", List.of(
                            new ResultInput(on, "PASS", null, null, null, null, null),
                            new ResultInput(caseId, "PASS", null, null, null, null, null)), Scenario.REASON)),
                    "results[1]", ValidationReason.TEST_CASE_NOT_IN_MILESTONE, caseId);
        }

        assertThat(s.testRunCountInProject()).isZero();
    }

    private static long summaryVersion(Scenario s, String milestoneId) {
        return s.ctx().jdbc().sql("SELECT version FROM test_ms_summary WHERE project_id = ? AND milestone_id = ?")
                .params(s.projectId(), milestoneId).query(Long.class).single();
    }

    /** A sync of one test without a number for the milestones with these names. */
    private static TestSyncCommand syncFor(Scenario s, String key, List<String> milestones) {
        return new TestSyncCommand(key, s.projectId(), null, null, null, milestones, "backend",
                List.of(new TestInput("cap::c1", "UNIT", null, null, null, null)), null, Scenario.REASON);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9996")
    @Test
    @DisplayName("V17-08: test_sync caps target milestones at 50 and list receipts are canonicalized unambiguously; tags are kept, cleared or replaced, a disabled link may be taken out, and a missing summary row heals")
    void syncMilestoneCapAndReceiptCanonicalization(Scenario s) {
        enable(s);
        TestSyncService sync = s.bean(TestSyncService.class);
        s.ensureMilestone("a,b");
        s.ensureMilestone("a");
        s.ensureMilestone("b");

        // 51 milestone entries (even duplicates) are refused before DB lookup with VALIDATION_FAILED on milestone_ids
        var tooMany = Expect.failure(() -> sync.sync(Scenario.AUTHOR,
                syncFor(s, Scenario.uuid(), Collections.nCopies(51, MS1))), ValidationCode.VALIDATION_FAILED);
        assertThat(tooMany).satisfies(refusal("milestone_ids", ValidationReason.MUST_HOLD_ITEMS, "0", "50"));
        var atCap = sync.sync(Scenario.AUTHOR, syncFor(s, Scenario.uuid(), Collections.nCopies(50, MS1)));
        assertThat(atCap.milestoneIds()).containsExactly(milestoneId(s, MS1));

        // Unambiguous receipt canonicalization: one name that holds a comma and two names, under the same operation key, are
        // different requests: OPERATION_CONFLICT
        String saveOpKey = Scenario.uuid();
        save(s, inMilestones(s, saveOpKey, List.of("a,b")));
        Expect.fails(() -> save(s, inMilestones(s, saveOpKey, List.of("a", "b"))), ConflictCode.OPERATION_CONFLICT);

        String syncOpKey = Scenario.uuid();
        sync.sync(Scenario.AUTHOR, syncFor(s, syncOpKey, List.of("a,b")));
        Expect.fails(() -> sync.sync(Scenario.AUTHOR, syncFor(s, syncOpKey, List.of("a", "b"))),
                ConflictCode.OPERATION_CONFLICT);

        // Tags that are not given stay, an empty list clears them and a list replaces them
        String tagged = TestRuns.newCase(s, "keep::retain").id();
        assertThat(savedTags(s, tagged, null)).containsExactly("KEEP");
        assertThat(savedTags(s, tagged, List.of())).isEmpty();
        assertThat(savedTags(s, tagged, List.of(TestRuns.tag(s, "d"), TestRuns.tag(s, "c"), "D"))).containsExactly("C", "D");

        // Case-insensitive state parsing on saveCase (" retired " -> RETIRED)
        TestCaseSaveResult unlinked = TestRuns.newCase(s, "Retire case");
        assertThat(save(s, change(s, unlinked.id(), unlinked.version(), " retired ", null)).state()).isEqualTo("RETIRED");

        // Unlinking a disabled milestone link is allowed even when test_gate=on (consistent with TestCaseSaveOperation)
        TestRuns.sync(s, MS1, List.of(TestRuns.test(s, "cap::dis", true)));
        String ms1Id = milestoneId(s, MS1);
        TestRuns.unlink(s, "cap::dis", ms1Id);
        assertThat(s.bean(TestCaseRepository.class).findMilestoneLink(s.projectId(), TestRuns.caseId(s, "cap::dis"), ms1Id))
                .isEmpty();

        // TestMilestonePin self-heals when an existing milestone lacks a test_ms_summary row
        TestMilestonePin pin = s.bean(TestMilestonePin.class);
        s.ctx().jdbc().sql("DELETE FROM test_ms_summary WHERE project_id = ? AND milestone_id = ?")
                .param(s.projectId()).param(ms1Id).update();
        pin.pin(s.projectId(), ms1Id);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_ms_summary WHERE project_id = ? AND milestone_id = ?").param(s.projectId()).param(ms1Id).query(Long.class).single()).isEqualTo(1);
        assertThatThrownBy(() -> pin.pin(s.projectId(), "no-such-ms")).isInstanceOfSatisfying(LookupException.class,
                e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
    }

    private static TestCaseSaveCommand inMilestones(Scenario s, String key, List<@Nullable String> milestones) {
        return new TestCaseSaveCommand(key, s.projectId(), null, null, "UNIT", "Receipt test",
                "Verify comma-safe receipt digest", null, null, null, null, null, null, null, null, null, null, milestones,
                null, Scenario.REASON);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9997")
    @Test
    @DisplayName("V17-07b: every way back into the count of a milestone runs the case again (a reactivation in the console or by a save) and ends an approved waiver; a change of tags or of the test that checks the case leaves its result")
    void reactivationPathsResetAndTagChangesKeepTheResult(Scenario s) {
        enable(s);
        String ms1Id = milestoneId(s, MS1);
        TestStandings standings = s.bean(TestStandings.class);
        TestCaseSaveResult beta = TestRuns.newCase(s, "core::beta", MS1);

        // 1. neither the tags nor another name of the test change what the case checks: its result stays
        pass(s, "core::beta");
        assertThat(standings.of(s.projectId(), ms1Id).get(beta.id())).isEqualTo(TestStanding.MET);
        console(s, beta.id(), List.of("CORE", TestRuns.tag(s, "moved")), "ACTIVE");
        TestRuns.sync(s, MS1, TestRuns.tests(s, "core::beta"));
        TestRuns.sync(s, MS1, List.of(new TestInput("core::renamed", "UNIT", List.of(beta.id()), null, null, null)));
        assertThat(standings.of(s.projectId(), ms1Id).get(beta.id())).isEqualTo(TestStanding.MET);

        // 2. a reactivation in the console runs the case again
        console(s, beta.id(), List.of("CORE"), "RETIRED");
        console(s, beta.id(), List.of("CORE"), "ACTIVE");
        assertThat(standings.of(s.projectId(), ms1Id).get(beta.id())).isEqualTo(TestStanding.NOT_RUN);

        // 3. an approved waiver ends when the case leaves and comes back, and neither the old result nor the waiver counts
        TestWaiverResult waiver = approvedWaiver(s, ms1Id, beta.id());
        assertThat(standings.of(s.projectId(), ms1Id).get(beta.id())).isEqualTo(TestStanding.WAIVED);
        pass(s, "core::beta");
        TestCaseSaveResult retired = save(s, change(s, beta.id(), stored(s, beta.id()).version(), "RETIRED", null));
        TestCaseSaveResult back = save(s, change(s, beta.id(), retired.version(), "ACTIVE", null));
        assertThat(back.state()).isEqualTo("ACTIVE");
        long publishSeq = s.bean(TestRunRepository.class).summary(s.projectId(), ms1Id).orElseThrow().publishSeq();
        assertThat(publishSeq).isEqualTo(2);
        assertThat(s.bean(TestCaseRepository.class).findMilestoneLink(s.projectId(), beta.id(), ms1Id).orElseThrow()
                .linkedSeq()).isEqualTo(publishSeq);
        assertThat(standings.of(s.projectId(), ms1Id).get(beta.id())).isEqualTo(TestStanding.NOT_RUN);
        assertThat(waiverState(s, waiver)).isEqualTo("EXPIRED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9998")
    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MilestoneStatus.class, names = {"CLOSED", "ARCHIVED"})
    @DisplayName("V17-07c: a retired case that a closed or archived milestone holds disabled is not brought back by a save, alone or together with new tags, nor by a sync")
    void aDisabledLinkOfAnInactiveMilestoneRefusesReactivationOnBothPaths(MilestoneStatus inactive, Scenario s) {
        enable(s);
        List<TestInput> disabled = List.of(TestRuns.test(s, "t::one", true));
        TestRuns.sync(s, MS2, disabled);
        String id = TestRuns.caseId(s, "t::one");
        long version = save(s, change(s, id, 0L, "RETIRED", null)).version();
        s.bean(MilestoneService.class).changeStatus(s.projectId(), milestoneId(s, MS2), inactive, true, TestOwners.OWNER);
        TestCaseRepository.Case before = stored(s, id);

        for (TestCaseSaveCommand save : List.of(change(s, id, version, "ACTIVE", null),
                change(s, id, version, "ACTIVE", List.of(TestRuns.tag(s, "u"))))) {
            Expect.fails(() -> save(s, save), TransitionCode.MILESTONE_NOT_ACTIVE);
        }
        var synced = Expect.failure(() -> s.bean(TestSyncService.class).sync(Scenario.AUTHOR, new TestSyncCommand(
                Scenario.uuid(), s.projectId(), null, null, null, null, "backend", disabled, null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(synced).reason()).isEqualTo(ValidationReason.TEST_CASES_RETIRED);
        assertThat(stored(s, id)).isEqualTo(before);

        // while the case stays retired, the milestone neither counts it nor gets it back
        assertThat(save(s, change(s, id, version, null, List.of("U"))).state()).isEqualTo("RETIRED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10058")
    @Test
    @DisplayName("V17-09a: after a case is created, linked, unlinked, retired or reactivated and after a waiver is approved, the summary of each milestone holds what a count of all its cases gives")
    void theSummaryAfterAChangeOfOneCaseIsTheCountOfAllCases(Scenario s) {
        enable(s);
        s.ensureMilestone(MS2);
        for (String title : List.of("s::pass", "s::fail", "s::skip", "s::open")) {
            TestRuns.newCase(s, title, MS1, MS2);
            assertSummariesAreFullCounts(s);
        }
        pass(s, "s::pass");
        TestRuns.publish(s, MS1, "FAIL", "s::fail");
        TestRuns.publish(s, MS1, "SKIP", "s::skip");
        TestRuns.publish(s, MS2, "PASS", "s::fail");

        approvedWaiver(s, milestoneId(s, MS1), TestRuns.caseId(s, "s::open"));
        assertSummariesAreFullCounts(s);

        for (String title : List.of("s::pass", "s::fail", "s::skip", "s::open")) {
            String id = TestRuns.caseId(s, title);
            console(s, id, List.of(), "RETIRED");
            assertSummariesAreFullCounts(s);
            console(s, id, List.of(), "ACTIVE");
            assertSummariesAreFullCounts(s);
        }

        pass(s, "s::pass");
        String passed = TestRuns.caseId(s, "s::pass");
        link(s, passed, milestoneId(s, MS1), true);
        assertSummariesAreFullCounts(s);
        link(s, passed, milestoneId(s, MS1), false);
        assertSummariesAreFullCounts(s);
        assertThat(summary(s, MS1).members()).isEqualTo(4);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10059")
    @Test
    @DisplayName("V17-09b: a change of one case moves the stored summary by that case alone; a summary that was never counted and a milestone that takes no work are counted whole")
    void aChangeOfOneCaseMovesTheStoredSummary(Scenario s) {
        enable(s);
        TestRuns.newCase(s, "m::one", MS1);
        TestRuns.newCase(s, "m::two", MS1);
        String ms1Id = milestoneId(s, MS1);
        String one = TestRuns.caseId(s, "m::one");

        // counts that no count of the two cases gives: they stay but for the case that changes
        s.ctx().jdbc().sql("UPDATE test_ms_summary SET member_count = 1002, not_run_count = 1002 WHERE project_id = ? "
                + "AND milestone_id = ?").params(s.projectId(), ms1Id).update();
        console(s, one, List.of(), "RETIRED");
        assertThat(summary(s, MS1).members()).isEqualTo(1001);
        console(s, one, List.of(), "ACTIVE");
        assertThat(summary(s, MS1).members()).isEqualTo(1002);
        link(s, one, ms1Id, true);
        assertThat(summary(s, MS1).members()).isEqualTo(1001);
        link(s, one, ms1Id, false);
        assertThat(summary(s, MS1).members()).isEqualTo(1002);

        // the row is missing: the empty one that is made for it holds no count yet
        s.ctx().jdbc().sql("DELETE FROM test_ms_summary WHERE project_id = ? AND milestone_id = ?")
                .params(s.projectId(), ms1Id).update();
        console(s, one, List.of(), "RETIRED");
        assertThat(summary(s, MS1).members()).isEqualTo(1);

        // the case leaves the closed milestone uncounted, so what is unlinked there counts the milestone again
        console(s, one, List.of(), "ACTIVE");
        s.bean(MilestoneService.class).changeStatus(s.projectId(), ms1Id, MilestoneStatus.CLOSED, true, TestOwners.OWNER);
        console(s, one, List.of(), "RETIRED");
        assertThat(summary(s, MS1).members()).isEqualTo(2);
        link(s, one, ms1Id, true);
        assertThat(summary(s, MS1).members()).isEqualTo(1);
    }

    /** Links the case to the milestone in the console, or takes it out. */
    private static void link(Scenario s, String caseId, String milestoneId, boolean remove) {
        s.bean(ConsoleTestService.class).changeCaseMilestone(TestOwners.OWNER, caseId, milestoneId, remove, Scenario.uuid());
    }

    private static TestRunRepository.Summary summary(Scenario s, String milestone) {
        return s.bean(TestRunRepository.class).summary(s.projectId(), milestoneId(s, milestone)).orElseThrow();
    }

    private static void assertSummariesAreFullCounts(Scenario s) {
        for (String milestone : List.of(MS1, MS2)) {
            TestTally all = TestTally.of(s.bean(TestStandings.class).of(s.projectId(), milestoneId(s, milestone)).values());
            TestRunRepository.Summary stored = summary(s, milestone);
            assertThat(List.of(stored.members(), stored.pass(), stored.fail(), stored.notRun(), stored.waived()))
                    .as("members, met, failed, not run and waived of %s", milestone)
                    .containsExactly(all.members(), all.met(), all.failed() + all.errored() + all.unstable(),
                            all.notRun() + all.skipped(), all.waived());
        }
    }
}
