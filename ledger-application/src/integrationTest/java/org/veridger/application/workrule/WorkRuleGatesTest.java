// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.ItemStatusService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.MissingRule;
import org.veridger.application.workrule.WorkRuleModels.PublishResult;
import org.veridger.application.workrule.WorkRuleModels.RuleNotice;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchResult;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ConsoleTransitionService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationCommand.ItemInput;
import org.veridger.application.write.RecordVerificationCommand.TargetInput;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.RulesAckCommand;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.application.write.WriteResult.RecordVerificationResult;
import org.veridger.application.write.WriteResult.RulesAckResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleText;
import org.veridger.testing.TestOwners;

/**
 * End-to-end PostgreSQL tests for ACK and CHECK enforcement gates, waivers, {@code rules_notice}, same-batch
 * verification, {@code issue_rule} links, closed {@code RULES_ENFORCEMENT}, {@code verification_required} guard,
 * and owner console non-blocking override audit.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class WorkRuleGatesTest {

    private static void setEnforce(Scenario s, String mode) {
        s.bean(ProjectAttributeService.class).set(s.projectId(),
                List.of(ProjectAttrInput.single(ProjectAttrDef.RULES_ENFORCE, mode)),
                null, TestOwners.OWNER);
    }

    private static DraftItemView addAndPublishRule(Scenario s, String level, List<String> phases, String title,
            String body) {
        DraftItemView draft = s.stageDraft(s.code(),
                new DraftInput(null, WorkRuleDraftAction.ADD, level, phases, "ALL", "PROCESS",
                        null, null, null, 10, title, body));
        s.bean(WorkRulePublishService.class).publishAsOwner(s.code(), "publish rule for gate test", null,
                TestOwners.OWNER);
        return draft;
    }

    private static void ackBoth(Scenario s, WorkRuleReadService read, WorkRuleWriteService ruleWrites) {
        var snap = read.readRules(s.projectId(), null, null, false, null, "json", null);
        ruleWrites.ack(Scenario.AUTHOR, new RulesAckCommand(Scenario.uuid(), s.projectId(),
                snap.rulesRev(), snap.rulesSha256()));
        ruleWrites.ack(Scenario.REVIEWER, new RulesAckCommand(Scenario.uuid(), s.projectId(),
                snap.rulesRev(), snap.rulesSha256()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8881")
    @Test
    @DisplayName("ACK gate blocks unacked writes, exempts rev-0/ack, replays pre-publish writes with fresh rules_notice")
    void ackGateReplayAndDynamicRulesNotice(Scenario s) {
        SaveService saves = s.bean(SaveService.class);
        WorkRuleWriteService ruleWrites = s.bean(WorkRuleWriteService.class);
        WorkRuleNoticeService notices = s.bean(WorkRuleNoticeService.class);
        WorkRuleReadService read = s.bean(WorkRuleReadService.class);

        // Enable ACK when rev is 0 -> writes still allowed, no rules_notice
        setEnforce(s, "ACK");
        String preKey = Scenario.uuid();
        SaveResult prePub = saves.save(Scenario.AUTHOR,
                SaveCommand.of(preKey, "task", null, null, Fields.of(s.taskFields("Pre-publish task")), Scenario.REASON));
        assertThat(notices.forWrite(prePub, List.of())).isEmpty();

        // Publish rule 1 -> rev 1
        addAndPublishRule(s, "MUST", List.of("GENERAL"), "Always log", "Log all decisions");
        var snap = read.readRules(s.projectId(), null, null, false, null, "json", null);
        assertThat(snap.rulesRev()).isEqualTo(1L);

        // New write by AUTHOR is blocked with RULES_NOT_ACKNOWLEDGED and names the oldest hook that can acknowledge
        assertThatThrownBy(() -> saves.save(Scenario.AUTHOR,
                SaveCommand.of(Scenario.uuid(), "task", null, null, Fields.of(s.taskFields("Blocked task")), Scenario.REASON)))
                .isInstanceOfSatisfying(TransitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(TransitionCode.RULES_NOT_ACKNOWLEDGED);
                    assertThat(e.details().get("current_rev")).containsExactly("1");
                    assertThat(e.details().get("rules_sha256")).containsExactly(snap.rulesSha256());
                    assertThat(e.details().get("min_hook_version")).containsExactly(WorkRuleText.MIN_HOOK_VERSION);
                });

        // Replaying pre-publish operationKey succeeds WITHOUT re-checking ACK, and rules_notice is computed fresh!
        SaveResult replayed = saves.save(Scenario.AUTHOR,
                SaveCommand.of(preKey, "task", null, null, Fields.of(s.taskFields("Pre-publish task")), Scenario.REASON));
        assertThat(replayed.id()).isEqualTo(prePub.id());
        List<RuleNotice> freshNotice = notices.forWrite(replayed, List.of());
        assertThat(freshNotice).singleElement().satisfies(n -> {
            assertThat(n.projectId()).isEqualTo(s.projectId());
            assertThat(n.rev()).isEqualTo(1L);
            assertThat(n.ackedRev()).isNull();
        });

        // Wrong rev or sha in ledger_rules_ack -> RULES_REV_MISMATCH
        assertThatThrownBy(() -> ruleWrites.ack(Scenario.AUTHOR,
                new RulesAckCommand(Scenario.uuid(), s.projectId(), 0L, null)))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.RULES_REV_MISMATCH));
        assertThatThrownBy(() -> ruleWrites.ack(Scenario.AUTHOR,
                new RulesAckCommand(Scenario.uuid(), s.projectId(), 1L, "0".repeat(64))))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.RULES_REV_MISMATCH));

        // Ack rev 1 -> succeeds; second ack with DIFFERENT operationKey is idempotent (newlyRecorded=false, no error)
        RulesAckResult ack1 = ruleWrites.ack(Scenario.AUTHOR,
                new RulesAckCommand(Scenario.uuid(), s.projectId(), 1L, snap.rulesSha256()));
        assertThat(ack1.ackedRev()).isEqualTo(1L);
        assertThat(ack1.newlyRecorded()).isTrue();
        RulesAckResult ack2 = ruleWrites.ack(Scenario.AUTHOR,
                new RulesAckCommand(Scenario.uuid(), s.projectId(), 1L, snap.rulesSha256()));
        assertThat(ack2.ackedRev()).isEqualTo(1L);
        assertThat(ack2.newlyRecorded()).isFalse();

        // After ack, write succeeds and rules_notice is empty
        SaveResult afterAck = saves.save(Scenario.AUTHOR,
                SaveCommand.of(Scenario.uuid(), "task", null, null, Fields.of(s.taskFields("After ack task")), Scenario.REASON));
        assertThat(notices.forWrite(afterAck, List.of())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8882")
    @Test
    @DisplayName("CHECK gate enforces MUST+BEFORE_COMPLETE via VER rule_id/ver_no, same-batch VER, NA actual and issue_rule link")
    void checkGateNeedsEveryRequiredRule(Scenario s) {
        WorkRuleWriteService ruleWrites = s.bean(WorkRuleWriteService.class);
        WorkRuleReadService read = s.bean(WorkRuleReadService.class);
        SaveService saves = s.bean(SaveService.class);
        TransitionService transitions = s.bean(TransitionService.class);
        RecordVerificationService verifications = s.bean(RecordVerificationService.class);
        RecordDeliverableService deliverables = s.bean(RecordDeliverableService.class);
        BatchService batch = s.bean(BatchService.class);
        LinkService links = s.bean(LinkService.class);

        // CHECK requires verification_required=Y
        assertThatThrownBy(() -> setEnforce(s, "CHECK"))
                .satisfies(refusal("attributes.rules_enforce", ValidationReason.RULES_CHECK_NEEDS_VERIFICATION));
        s.requireVerification();
        setEnforce(s, "CHECK");

        // Disabling verification_required while rules_enforce=CHECK is refused
        assertThatThrownBy(() -> s.setVerificationRequired(s.projectId(), false))
                .satisfies(refusal("verification_required", ValidationReason.RULES_CHECK_NEEDS_VERIFICATION));

        // Publish 1 MUST+BEFORE_COMPLETE rule and 1 SHOULD+BEFORE_COMPLETE rule
        DraftItemView mustRule = addAndPublishRule(s, "MUST", List.of("BEFORE_COMPLETE"),
                "Check tests", "Verify full suite");
        addAndPublishRule(s, "SHOULD", List.of("BEFORE_COMPLETE"),
                "Advisory check", "Advisory only");
        ackBoth(s, read, ruleWrites);

        // Create a task and move to ACTIVE
        SaveResult task = saves.save(Scenario.AUTHOR,
                SaveCommand.of(Scenario.uuid(), "task", null, null, Fields.of(s.taskFields("Checked task")), Scenario.REASON));
        transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "task", task.id(),
                1L, "ACTIVE", Scenario.REASON, null, null, null, null, null, null, null, null, null));

        // Recording a PASS VER WITHOUT rule_id satisfies VERIFICATION_REQUIRED but fails CHECK (RULES_UNCHECKED)
        verifications.recordVerification(Scenario.REVIEWER, new RecordVerificationCommand(Scenario.uuid(), s.projectId(),
                List.of(new TargetInput("task", task.id())), "checked general",
                List.of(new ItemInput("general check", "ran", "pass", "passed", "PASS", null)),
                "PASS", Scenario.REASON, null, null, List.of()));

        assertThatThrownBy(() -> transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "task",
                task.id(), 2L, "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.AUTHOR), null, null, null, null, null)))
                .isInstanceOfSatisfying(TransitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(TransitionCode.RULES_UNCHECKED);
                    assertThat(e.details().get("missing_rules")).containsExactly(mustRule.ruleId() + "@v1");
                });

        // NA item with rule_id requires actual; NA without rule_id does not
        assertThatThrownBy(() -> verifications.recordVerification(Scenario.REVIEWER, new RecordVerificationCommand(Scenario.uuid(),
                s.projectId(), List.of(new TargetInput("task", task.id())), "na without actual",
                List.of(new ItemInput("rule check", "na", "na", null, "NA", mustRule.ruleId())),
                "PASS", Scenario.REASON, null, null, List.of())))
                .satisfies(refusal("items[0].actual", ValidationReason.WORK_RULE_NA_REASON_REQUIRED, mustRule.ruleId()));

        // Record PASS VER checking mustRule at ver_no 1
        RecordVerificationResult ver = verifications.recordVerification(Scenario.REVIEWER, new RecordVerificationCommand(Scenario.uuid(),
                s.projectId(), List.of(new TargetInput("task", task.id())), "checked must rule",
                List.of(new ItemInput("check rule", "verified", "ok", "ok", "PASS", mustRule.ruleId())),
                "PASS", Scenario.REASON, null, null, List.of()));
        assertThat(ver.id()).isNotBlank();

        // Now completing task succeeds!
        transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "task", task.id(),
                2L, "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.AUTHOR), null, null, null, null, null));

        // Update mustRule -> ver_no 2; old VER ver_no 1 is stale for a new task, but same-batch VER + transition passes!
        s.stageDraft(s.code(),
                new DraftInput(mustRule.ruleId(), WorkRuleDraftAction.CHANGE, "MUST", List.of("BEFORE_COMPLETE"),
                        "ALL", "PROCESS", null, null, null, 10, "Check tests v2", "Verify full suite v2"));
        PublishResult rev3 = s.bean(WorkRulePublishService.class).publishAsOwner(s.code(), "bump must rule", null,
                TestOwners.OWNER);
        assertThat(rev3.setRevNo()).isEqualTo(3L);
        ackBoth(s, read, ruleWrites);

        // Grant REVIEWER task scope too so it can run same-batch VER + transition in one batch
        s.bean(GrantService.class).grant(new GrantCommand(Scenario.REVIEWER, s.projectId(), List.of("task_update"), null,
                null), TestOwners.OWNER);
        SaveResult task2 = saves.save(Scenario.AUTHOR,
                SaveCommand.of(Scenario.uuid(), "task", null, null, Fields.of(s.taskFields("Same-batch task")), Scenario.REASON));
        transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "task", task2.id(),
                1L, "ACTIVE", Scenario.REASON, null, null, null, null, null, null, null, null, null));

        BatchResult sameBatch = batch.batch(Scenario.REVIEWER, Scenario.uuid(), List.of(
                new BatchOpInput.RecordVerification(s.projectId(),
                        List.of(new TargetInput("task", task2.id())), "batch ver",
                        List.of(new ItemInput("rule v2", "ran", "ok", "ok", "PASS", mustRule.ruleId())),
                        "PASS", Scenario.REASON, null, null, List.of()),
                BatchOpInput.Transition.of("task", task2.id(), 2L, "COMPLETED", Scenario.REASON,
                        Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.REVIEWER))));
        assertThat(sameBatch.results()).hasSize(2);

        // A deliverable that finishes its issue goes through the same gate
        SaveResult issue = saves.save(Scenario.AUTHOR,
                SaveCommand.of(Scenario.uuid(), "issue", null, null, Fields.of(s.issueFields("Delivered issue")), Scenario.REASON));
        verifications.recordVerification(Scenario.REVIEWER, new RecordVerificationCommand(Scenario.uuid(), s.projectId(),
                List.of(new TargetInput("issue", issue.id())), "general ver",
                List.of(new ItemInput("general", "ran", "ok", "ok", "PASS", null)),
                "PASS", Scenario.REASON, null, null, List.of()));
        assertThatThrownBy(() -> deliverables.recordDeliverable(Scenario.AUTHOR, s.justRead(RecordDeliverableCommand.of(Scenario.uuid(),
                "issue", issue.id(), "code_change", Scenario.ref('a'), Scenario.REASON, "repo", "summary",
                null, null, null, true, s.archivedAttachment(Scenario.AUTHOR)))))
                .isInstanceOfSatisfying(TransitionException.class,
                        e -> assertThat(e.code()).isEqualTo(TransitionCode.RULES_UNCHECKED));

        // issue_rule link add/remove works for effective rule, rejects unknown rule
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_rule", issue.id(), mustRule.ruleId(),
                Scenario.REASON, false));
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_rule", issue.id(), mustRule.ruleId(),
                Scenario.REASON, true));
        assertThatThrownBy(() -> links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_rule",
                issue.id(), s.code() + "-R-9999", Scenario.REASON, false)))
                .satisfies(refusal("b", ValidationReason.WORK_RULE_NOT_APPLICABLE, s.code() + "-R-9999"));

        // Closed RULES_ENFORCEMENT group and reserved RELATION_KIND/issue_rule rejected
        CommonCodeService codes = s.bean(CommonCodeService.class);
        assertThatThrownBy(() -> codes.set(CommonCodeService.CodeCommand.of(CodeGroup.RULES_ENFORCEMENT.name(),
                "STRICT", "엄격", "Strict", null, null, 40, CodeState.ACTIVE.name()),
                TestOwners.OWNER))
                .satisfies(refusal("code", ValidationReason.CLOSED_CODE_GROUP, CodeGroup.RULES_ENFORCEMENT.name()));
        assertThatThrownBy(() -> codes.set(CommonCodeService.CodeCommand.of(CodeGroup.RULES_ENFORCEMENT.name(),
                "NONE", "끄기", "None", null, null, 10, CodeState.INACTIVE.name()),
                TestOwners.OWNER))
                .satisfies(refusal("state", ValidationReason.CLOSED_CODE_GROUP, CodeGroup.RULES_ENFORCEMENT.name()));
        assertThatThrownBy(() -> codes.set(CommonCodeService.CodeCommand.of(CodeGroup.RELATION_KIND.name(),
                "issue_rule", "규칙", "Rule", null, null, 99, CodeState.ACTIVE.name()),
                TestOwners.OWNER))
                .satisfies(refusal("code", ValidationReason.RESERVED_LINK_TOKEN, "issue_rule"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10067")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "TASK"})
    @DisplayName("an issue or a task whose verification did not check a required rule is completed only by the owner, who gives a reason; the reason stays with the completion")
    void onlyTheOwnerGoesPastAnUncheckedRule(HistoryEntity kind, Scenario s) {
        s.requireVerification();
        setEnforce(s, "CHECK");
        DraftItemView rule = addAndPublishRule(s, "MUST", List.of("BEFORE_COMPLETE"), "Check tests", "Verify full suite");
        ackBoth(s, s.bean(WorkRuleReadService.class), s.bean(WorkRuleWriteService.class));
        String id = s.completable(kind);
        s.bean(RecordVerificationService.class).recordVerification(Scenario.AUTHOR, new RecordVerificationCommand(
                Scenario.uuid(), s.projectId(), List.of(new TargetInput(kind.token(), id)), "checked in general",
                List.of(new ItemInput("general check", "ran", "pass", "passed", "PASS", null)),
                "PASS", Scenario.REASON, null, null, List.of()));
        String before = s.stateOf(kind, id);
        String done = kind == HistoryEntity.ISSUE ? "RESOLVED" : "COMPLETED";
        long version = kind == HistoryEntity.ISSUE ? s.issue(id).version() : s.task(id).version();
        String reason = "The release lead accepts it without the check";

        Expect.fails(() -> s.bean(TransitionService.class).transition(Scenario.AUTHOR, new TransitionCommand(
                Scenario.uuid(), kind.token(), id, version, done, Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.AUTHOR), null, null, reason, null, null)), TransitionCode.RULES_UNCHECKED);
        Expect.fails(() -> completeAsOwner(s, kind, id, version, done, null), TransitionCode.RULES_UNCHECKED);
        assertThat(s.stateOf(kind, id)).isEqualTo(before);

        completeAsOwner(s, kind, id, version, done, reason);
        assertThat(s.stateOf(kind, id)).isEqualTo(done);
        assertThat(s.bean(WorkRuleReadRepository.class).waiversOfTarget(DeliverableTarget.of(kind), id))
                .singleElement().satisfies(w -> {
                    assertThat(w.reason()).isEqualTo(reason);
                    assertThat(w.missingRules()).contains(rule.ruleId());
                });
        assertThat(s.bean(OwnerAuditRepository.class).findByActorOrderById(TestOwners.OWNER.value()))
                .anyMatch(a -> a.operation() == OwnerAction.RULE_GATE_OVERRIDE && a.subject().contains(id));
    }

    /** A task whose passing verification did not check the required rule that is published here. */
    private static String uncheckedTask(Scenario s) {
        s.requireVerification();
        setEnforce(s, "CHECK");
        addAndPublishRule(s, "MUST", List.of("BEFORE_COMPLETE"), "Check tests", "Verify full suite");
        ackBoth(s, s.bean(WorkRuleReadService.class), s.bean(WorkRuleWriteService.class));
        String task = s.completable(HistoryEntity.TASK);
        verifyTask(s, task, null);
        return task;
    }

    private static void verifyTask(Scenario s, String task, @Nullable String ruleId) {
        s.bean(RecordVerificationService.class).recordVerification(Scenario.REVIEWER, new RecordVerificationCommand(
                Scenario.uuid(), s.projectId(), List.of(new TargetInput("task", task)), "checked in general",
                List.of(new ItemInput("general check", "ran", "pass", "passed", "PASS", ruleId)),
                "PASS", Scenario.REASON, null, null, List.of()));
    }

    /** Completes the record as the admin page does; the rules that the page warns of. */
    private static List<MissingRule> completeOnThePage(Scenario s, String key, HistoryEntity kind, String id, long version,
            String done, @Nullable String rulesWaiver) {
        return s.bean(ItemStatusService.class).changeWithRuleWarning(TestOwners.OWNER, key, kind.token(), id, version, done,
                Scenario.REASON, null, null, rulesWaiver);
    }

    private static long overrides(Scenario s, String id) {
        return s.bean(OwnerAuditRepository.class).findBySubjectOrderById(id).stream()
                .filter(row -> row.operation() == OwnerAction.RULE_GATE_OVERRIDE).count();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10252")
    @Test
    @DisplayName("a completion past an unchecked rule that is sent twice is warned of and audited once")
    void aRepeatedOverrideIsAuditedOnce(Scenario s) {
        String task = uncheckedTask(s);
        long version = s.task(task).version();
        String key = Scenario.uuid();
        String reason = "The release lead accepts it without the check";

        assertThat(completeOnThePage(s, key, HistoryEntity.TASK, task, version, "COMPLETED", reason))
                .extracting(MissingRule::title).containsExactly("Check tests");
        assertThat(completeOnThePage(s, key, HistoryEntity.TASK, task, version, "COMPLETED", reason)).isEmpty();

        assertThat(overrides(s, task)).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10253")
    @Test
    @DisplayName("undoing the return of a reported record goes past no rule: the owner is not warned and nothing is audited")
    void anUndoneReturnIsNoOverride(Scenario s) {
        String issue = s.resolvedIssue("reported before the rule").id();
        String reviewer = s.actorWith("verify");
        s.bean(ReviewService.class).review(reviewer, s.withEvidence(reviewer,
                s.move("issue", issue, s.issue(issue).version(), "OPEN", Scenario.EVIDENCE)));
        s.requireVerification();
        setEnforce(s, "CHECK");
        addAndPublishRule(s, "MUST", List.of("BEFORE_COMPLETE"), "Check tests", "Verify full suite");

        assertThat(completeOnThePage(s, Scenario.uuid(), HistoryEntity.ISSUE, issue, s.issue(issue).version(), "RESOLVED", null))
                .isEmpty();

        assertThat(s.stateOf(HistoryEntity.ISSUE, issue)).isEqualTo("RESOLVED");
        assertThat(overrides(s, issue)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10254")
    @Test
    @DisplayName("a rule that is checked while the owner's completion waits for the record is not gone past: no warning, no audit")
    void aRuleCheckedInTheMeantimeIsNoOverride(Scenario s) throws Exception {
        String task = uncheckedTask(s);
        long version = s.task(task).version();
        String ruleId = s.bean(ConsoleTransitionService.class).rulesCheckStatus("task", task, s.projectId(), null)
                .missing().getFirst().ruleId();
        HeldTransaction<Boolean> checking = HeldTransaction.start(s.ctx(), () -> {
            verifyTask(s, task, ruleId);
            return true;
        });

        List<MissingRule> warned = checking.commitBefore(() -> completeOnThePage(s, Scenario.uuid(), HistoryEntity.TASK, task,
                version, "COMPLETED", "The release lead accepts it without the check"));

        assertThat(warned).isEmpty();
        assertThat(s.stateOf(HistoryEntity.TASK, task)).isEqualTo("COMPLETED");
        assertThat(overrides(s, task)).isZero();
    }

    private static void completeAsOwner(Scenario s, HistoryEntity kind, String id, long version, String done,
            @Nullable String rulesWaiver) {
        s.bean(ConsoleTransitionService.class).change(TestOwners.OWNER, Scenario.uuid(), kind.token(), id, version, done,
                Scenario.REASON, null, null, rulesWaiver);
    }
}
