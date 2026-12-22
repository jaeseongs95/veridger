// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.apptest.Refusals.refusal;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.workrule.WorkRuleModels.DraftDiff;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.MissingRule;
import org.veridger.application.workrule.WorkRuleModels.ProposalView;
import org.veridger.application.workrule.WorkRuleModels.PublishPreview;
import org.veridger.application.workrule.WorkRuleModels.PublishResult;
import org.veridger.application.workrule.WorkRuleModels.RuleChanges;
import org.veridger.application.workrule.WorkRuleModels.RuleCheckStatus;
import org.veridger.application.workrule.WorkRuleModels.RuleDraftsView;
import org.veridger.application.workrule.WorkRuleModels.RuleItemView;
import org.veridger.application.workrule.WorkRuleModels.RuleNotice;
import org.veridger.application.workrule.WorkRuleModels.RuleViolationView;
import org.veridger.application.workrule.WorkRuleModels.RulesSnapshot;
import org.veridger.application.write.BatchResult;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.WriteResult;
import org.veridger.application.write.WriteResult.AdrResult;
import org.veridger.application.write.WriteResult.CorrectResult;
import org.veridger.application.write.WriteResult.LinkResult;
import org.veridger.application.write.WriteResult.MilestoneResult;
import org.veridger.application.write.WriteResult.RecordCaseResult;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.application.write.WriteResult.RecordVerificationResult;
import org.veridger.application.write.WriteResult.RuleDecideResult;
import org.veridger.application.write.WriteResult.RuleProposeResult;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.application.write.WriteResult.RulesAckResult;
import org.veridger.application.write.WriteResult.RulesPublishResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.application.write.WriteResult.TestScopeResult;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.application.write.WriteResult.TestWaiverResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.application.write.WriteStatus;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.workrule.RulesEnforce;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.testing.TestOwners;

/**
 * Boundary tests for {@link WorkRuleNoticeService}, {@link WorkRuleModels}, {@link WorkRuleAckGate},
 * and {@link WorkRuleEnforcementPolicy}.
 */
@LedgerServiceTest
class WorkRuleNoticeBoundaryTest {

    private static final String PUBLISH_REASON = "publish rules for notice boundary verification";

    @Test
    @DisplayName("WorkRuleNoticeService resolves notices across all WriteResult variants, batches, hints, and entity lookups")
    void noticeResolutionAcrossAllWriteResultTypesAndHints(Scenario s) {
        WorkRuleDraftService drafts = s.bean(WorkRuleDraftService.class);
        WorkRulePublishService publish = s.bean(WorkRulePublishService.class);
        WorkRuleNoticeService noticeService = s.bean(WorkRuleNoticeService.class);
        ProjectService projects = s.bean(ProjectService.class);
        SaveService saves = s.bean(SaveService.class);

        // Publish 1 rule on primary project so unacked session author receives notice rev=1
        drafts.saveDraftAsOwner(s.code(), new DraftInput(null, WorkRuleDraftAction.ADD, "MUST",
                List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10, "Primary rule", "Must follow"),
                TestOwners.OWNER);
        publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER);

        // Create a second project with published rules to verify extraProjects and multi-project merging
        String project2 = s.projectId() + "-extra";
        String code2 = s.code() + "EX";
        projects.add(new ProjectCommand(project2, code2, "Extra Project"), TestOwners.OWNER);
        drafts.saveDraftAsOwner(code2, new DraftInput(null, WorkRuleDraftAction.ADD, "SHOULD",
                List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10, "Extra rule", "Extra body"),
                TestOwners.OWNER);
        publish.publishAsOwner(code2, PUBLISH_REASON, null, TestOwners.OWNER);

        // Real history row + entity in primary project
        SaveResult saved = saves.save(Scenario.AUTHOR,
                new SaveCommand(Scenario.uuid(), "task", null, null, Fields.of(s.taskFields("Notice task")),
                        Scenario.REASON));
        long hid = saved.historyId();
        String p1 = s.projectId();
        String author = Scenario.AUTHOR;

        // Null / RulesAckResult / non-session author -> always empty
        assertThat(noticeService.forWrite(null, List.of(p1))).isEmpty();
        assertThat(noticeService.forWrite(
                new RulesAckResult(WriteStatus.COMMITTED, p1, 1L, "sha", true, hid, author, "ledger_author"),
                List.of(p1))).isEmpty();
        assertThat(noticeService.forWrite(
                new SaveResult(WriteStatus.COMMITTED, "task", saved.id(), 1L, hid, AuthorId.OWNER.value(), "ledger_author"),
                List.of(p1))).isEmpty();
        assertThat(noticeService.forWrite(
                new SaveResult(WriteStatus.COMMITTED, "task", saved.id(), 1L, hid, null, "ledger_author"),
                List.of(p1))).isEmpty();

        // All history-backed WriteResult variants resolve project from history_id
        List<WriteResult> historyBacked = List.of(
                saved,
                new TransitionResult(WriteStatus.COMMITTED, "task", saved.id(), "PLANNED", "ACTIVE", 2L, hid, author,
                        "ledger_author", null),
                new RecordDeliverableResult(WriteStatus.COMMITTED, "task", saved.id(), 1L, "ACTIVE", author, 2L, hid,
                        null, author, "ledger_author"),
                new RecordCaseResult(WriteStatus.COMMITTED, "issue", "X-I-0001", 1L, "X-I-0001", hid, author, "ledger_author"),
                new LinkResult(WriteStatus.COMMITTED, "link", "X", false, hid, author, "ledger_author"),
                new CorrectResult(WriteStatus.COMMITTED, hid, hid, author, "ledger_author"));
        for (WriteResult wr : historyBacked) {
            assertThat(noticeService.forWrite(wr, null))
                    .extracting(RuleNotice::projectId, RuleNotice::rev)
                    .containsExactly(org.assertj.core.groups.Tuple.tuple(p1, 1L));
        }

        // All direct project_id-carrying WriteResult variants
        List<WriteResult> directProject = List.of(
                new AdrResult(WriteStatus.COMMITTED, "adr", "A-1", p1, 1L, "PROPOSED", List.of(), hid, author, "ledger_author"),
                new RecordVerificationResult(WriteStatus.COMMITTED, "V-1", p1, "PASS", List.of(), hid, author, "ledger_author"),
                new TestCaseSaveResult(WriteStatus.COMMITTED, p1, "P-TC-UNIT-0001", "UNIT", "Title", "ACTIVE", 1L,
                        List.of("M1"), hid, author, "ledger_author"),
                new TestSyncResult(WriteStatus.COMMITTED, p1, List.of("M1"), 1, 1, 0, 1, 0, 0, 0, hid, author,
                        "ledger_author", null),
                new TestResultsResult(WriteStatus.COMMITTED, p1, "M1", "RUN1", "k", false, 1, 0, 0, 0, 0, 1, 1,
                        0, hid, author, "ledger_author", "COMPLETE", null),
                new TestScopeResult(WriteStatus.COMMITTED, p1, "task", saved.id(), "M1", "ADD", 1, 1, 0, hid, author,
                        "ledger_author"),
                new TestWaiverResult(WriteStatus.COMMITTED, p1, "M1", "W1", "C1", "ACTIVE", 1L, hid, author, "ledger_author"),
                new MilestoneResult(p1, "M1", "v1", true, 1L, 0, 0, author, Scenario.REASON),
                new RuleProposeResult(WriteStatus.COMMITTED, s.code() + "-P-0001", p1, s.code(), "ADD", hid, author,
                        "ledger_author"),
                new RuleDecideResult(WriteStatus.COMMITTED, s.code() + "-P-0001", p1, s.code(), "ACCEPTED", 1L, hid,
                        author, "ledger_author"),
                new RulesPublishResult(WriteStatus.COMMITTED, p1, s.code(), 1L, "sha", 1L, "sha", List.of(), author,
                        "ledger_author"));
        for (WriteResult wr : directProject) {
            assertThat(noticeService.forWrite(wr, null))
                    .extracting(RuleNotice::projectId, RuleNotice::rev)
                    .containsExactly(org.assertj.core.groups.Tuple.tuple(p1, 1L));
        }

        // Blank/null projectId in direct-project result produces no notice unless extraProjects supplies one
        AdrResult blankProj = new AdrResult(WriteStatus.COMMITTED, "adr", "A-1", "   ", 1L, "PROPOSED", List.of(), hid,
                author, "ledger_author");
        assertThat(noticeService.forWrite(blankProj, Arrays.asList(null, "  ", project2)))
                .extracting(RuleNotice::projectId)
                .containsExactly(project2);
        AdrResult nullProj = new AdrResult(WriteStatus.COMMITTED, "adr", "A-1", null, 1L, "PROPOSED", List.of(), hid,
                author, "ledger_author");
        assertThat(noticeService.forWrite(nullProj, null)).isEmpty();

        // forBatch boundaries: null, empty, non-session author, multi-item + RulesAckResult + extraProjects
        assertThat(noticeService.forBatch(null, List.of(p1))).isEmpty();
        assertThat(noticeService.forBatch(new BatchResult(WriteStatus.COMMITTED, 0, List.of()), List.of(p1))).isEmpty();
        assertThat(noticeService.forBatch(
                new BatchResult(WriteStatus.COMMITTED, 1,
                        List.of(new MilestoneResult(p1, "M1", "v1", true, 1L, 0, 0, AuthorId.OWNER.value(), "r"))),
                List.of(p1))).isEmpty();
        assertThat(noticeService.forBatch(
                new BatchResult(WriteStatus.COMMITTED, 1,
                        List.of(new MilestoneResult(p1, "M1", "v1", true, 1L, 0, 0, null, "r"))),
                List.of(p1))).isEmpty();

        BatchResult mixedBatch = new BatchResult(WriteStatus.COMMITTED, 3, List.of(
                new RulesAckResult(WriteStatus.COMMITTED, p1, 1L, "sha", true, hid, author, "ledger_author"),
                saved,
                new MilestoneResult(p1, "M1", "v1", false, 1L, 0, 0, author, "r")));
        assertThat(noticeService.forBatch(mixedBatch, Arrays.asList(null, "  ", project2)))
                .extracting(RuleNotice::projectId)
                .containsExactlyInAnyOrder(p1, project2);
        assertThat(noticeService.forBatch(mixedBatch, null))
                .extracting(RuleNotice::projectId)
                .containsExactly(p1);

        // forHints boundaries: null/non-session author, null collections, blank entries, invalid/missing history IDs, entity lookup
        assertThat(noticeService.forHints(null, List.of(p1), List.of(hid), List.of(saved.id()))).isEmpty();
        assertThat(noticeService.forHints(AuthorId.OWNER.value(), List.of(p1), List.of(hid), List.of(saved.id())))
                .isEmpty();
        assertThat(noticeService.forHints(author, null, null, null)).isEmpty();
        assertThat(noticeService.forHints(author, Arrays.asList(null, "  ", project2),
                Arrays.asList(null, 0L, -5L, 999_999_999L, hid), List.of()))
                .extracting(RuleNotice::projectId)
                .containsExactlyInAnyOrder(p1, project2);
        assertThat(noticeService.forHints(author, List.of(), List.of(), List.of(saved.id())))
                .extracting(RuleNotice::projectId)
                .containsExactly(p1);

        // projectsOfEntities boundaries
        assertThat(noticeService.projectsOfEntities(null)).isEmpty();
        assertThat(noticeService.projectsOfEntities(List.of())).isEmpty();
        assertThat(noticeService.projectsOfEntities(Arrays.asList(null, "   "))).isEmpty();
        assertThat(noticeService.projectsOfEntities(List.of(saved.id(), "NONEXISTENT-T-9999")))
                .containsExactly(p1);
    }

    @Test
    @DisplayName("WorkRuleAckGate enforces bypass rules, empty active rule sets, cache reuse, and unacked refusal details")
    void ackGateBoundariesAndPolicyParsing(Scenario s) {
        WorkRuleDraftService drafts = s.bean(WorkRuleDraftService.class);
        WorkRulePublishService publish = s.bean(WorkRulePublishService.class);
        WorkRuleAckGate ackGate = s.bean(WorkRuleAckGate.class);
        WorkRuleEnforcementPolicy policy = s.bean(WorkRuleEnforcementPolicy.class);
        ProjectAttributeService attrs = s.bean(ProjectAttributeService.class);

        ProjectId pid = ProjectId.of(s.projectId());
        AuthorId author = AuthorId.of(Scenario.AUTHOR);

        // WorkRuleEnforcementPolicy.parseCandidate boundaries
        assertThat(policy.parseCandidate(null)).isEqualTo(RulesEnforce.NONE);
        assertThat(policy.parseCandidate("   ")).isEqualTo(RulesEnforce.NONE);
        assertThat(policy.parseCandidate("ACK")).isEqualTo(RulesEnforce.ACK);
        assertThatThrownBy(() -> policy.parseCandidate("INVALID"))
                .satisfies(refusal("rules_enforce", ValidationReason.UNKNOWN_VALUE, "INVALID"));

        // Console / ADMIN / null or empty projects always bypass ACK gate
        ackGate.requireAcknowledged(author, Channel.AUTHOR, true, List.of(pid), null);
        ackGate.requireAcknowledged(author, Channel.ADMIN, false, List.of(pid), null);
        ackGate.requireAcknowledged(author, Channel.AUTHOR, false, null, null);
        ackGate.requireAcknowledged(author, Channel.AUTHOR, false, List.of(), null);

        // Enable ACK while rev=0 -> allowed; also check lockless cache path
        attrs.set(s.projectId(), List.of(ProjectAttrInput.single(ProjectAttrDef.RULES_ENFORCE, "ACK")), null,
                TestOwners.OWNER);
        WorkRuleHeadCache cache = new WorkRuleHeadCache();
        ackGate.requireAcknowledged(author, Channel.AUTHOR, false, List.of(pid), cache);
        ackGate.requireAcknowledged(author, Channel.AUTHOR, false, List.of(pid), null);

        // Publish 1 rule -> rev 1 with 1 active rule -> unacked blocked with RULES_NOT_ACKNOWLEDGED
        DraftItemView rule = drafts.saveDraftAsOwner(s.code(), new DraftInput(null, WorkRuleDraftAction.ADD, "MUST",
                List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10, "Gate rule", "Body"),
                TestOwners.OWNER);
        publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER);

        assertThatThrownBy(() -> ackGate.requireAcknowledged(author, Channel.AUTHOR, false, List.of(pid), null))
                .isInstanceOfSatisfying(TransitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(TransitionCode.RULES_NOT_ACKNOWLEDGED);
                    assertThat(e.details()).containsKeys("project_id", "current_rev", "rules_sha256",
                            "min_hook_version", "how_to_ack");
                });

        // Locked head check with null sha256 still refuses cleanly without rules_sha256 key
        assertThatThrownBy(() -> ackGate.requireAcknowledgedForLockedHead(author, pid, 1L, null))
                .isInstanceOfSatisfying(TransitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(TransitionCode.RULES_NOT_ACKNOWLEDGED);
                    assertThat(e.details()).doesNotContainKey("rules_sha256");
                });

        // Once the only rule is retired, revision 2 has no active rule and the ACK gate lets a call pass without an ack
        drafts.saveDraftAsOwner(s.code(), new DraftInput(rule.ruleId(), WorkRuleDraftAction.RETIRE, "MUST",
                List.of("GENERAL"), "ALL", "PROCESS", null, null, null, null, null, null), TestOwners.OWNER);
        publish.publishAsOwner(s.code(), "retire all rules in project", null, TestOwners.OWNER);
        ackGate.requireAcknowledged(author, Channel.AUTHOR, false, List.of(pid), new WorkRuleHeadCache());
        ackGate.requireAcknowledgedForLockedHead(author, pid, 0L, null);
    }

    @Test
    @DisplayName("WorkRuleModels and TogglePreview normalize null collections to empty immutable lists")
    void modelCompactConstructorsNormalizeNullLists() {
        Instant now = Instant.parse("2026-12-13T00:00:00Z");

        assertThat(new RuleItemView("R-1", "S", 1L, WorkRuleLevel.MUST, null, WorkRuleRole.ALL, "PROCESS", 1, "T", "B",
                null, null, null, "user:owner", now).phases()).isEmpty();
        RuleChanges changes = new RuleChanges(null, null, null);
        assertThat(changes.added()).isEmpty();
        assertThat(changes.changed()).isEmpty();
        assertThat(changes.retired()).isEmpty();

        RulesSnapshot snap = new RulesSnapshot("p1", 0L, null, RulesEnforce.NONE, null, null, null, null);
        assertThat(snap.composition()).isEmpty();
        assertThat(snap.rules()).isEmpty();

        assertThat(new DraftItemView("R-1", "S", WorkRuleDraftAction.ADD, WorkRuleLevel.MUST, null, WorkRuleRole.ALL,
                "PROCESS", null, null, null, 1, "T", "B", null, null, 0L).phases()).isEmpty();
        assertThat(new ProposalView("P-1", "p1", "S", WorkRuleDraftAction.ADD, null, null, null, false, false,
                WorkRuleLevel.MUST, null, WorkRuleRole.ALL, "PROCESS", null, null, null, "T", "B", "reason text",
                WorkRuleProposalState.PENDING, Scenario.AUTHOR, now, null, null, null, 0L).phases()).isEmpty();

        DraftDiff diff = new DraftDiff(null, null, null);
        assertThat(diff.added()).isEmpty();
        assertThat(diff.changed()).isEmpty();
        assertThat(diff.retired()).isEmpty();

        PublishPreview preview = new PublishPreview("S", 0L, true, 0, 200, 65536, 0, false, diff, null, null);
        assertThat(preview.affectedProjects()).isEmpty();
        assertThat(preview.exceededProjects()).isEmpty();

        PublishResult pub = new PublishResult("S", 1L, "sha", null, null);
        assertThat(pub.affectedProjects()).isEmpty();
        assertThat(pub.newVersions()).isEmpty();

        assertThat(new RuleViolationView("R-1", "S", "T", null).issueIds()).isEmpty();
        assertThat(new RuleViolationView("R-1", "S", "T", List.of("I-1")).issueIds()).containsExactly("I-1");

        RuleDraftsView draftsView = new RuleDraftsView("p1", "S", 0L, null, diff, 0, 200, 0, 65536, null, true);
        assertThat(draftsView.items()).isEmpty();
        assertThat(draftsView.pendingProposals()).isEmpty();

        assertThat(new DraftInput(null, WorkRuleDraftAction.ADD, "MUST", null, "ALL", "PROCESS", null, null, null, 1,
                "T", "B").phases()).isEmpty();

        RuleCheckStatus emptyStatus = new RuleCheckStatus(true, 1L, null);
        assertThat(emptyStatus.missing()).isEmpty();
        assertThat(emptyStatus.hasMissing()).isFalse();
        assertThat(new RuleCheckStatus(false, 1L, List.of(new MissingRule("R-1", 1L, "T"))).hasMissing()).isFalse();
        assertThat(new RuleCheckStatus(true, 1L, List.of(new MissingRule("R-1", 1L, "T"))).hasMissing()).isTrue();

        WorkRuleSetService.TogglePreview toggle = new WorkRuleSetService.TogglePreview("S", true, 0, false, 0, null,
                null);
        assertThat(toggle.exceededProjects()).isEmpty();
        assertThat(toggle.projects()).isEmpty();
    }
}
