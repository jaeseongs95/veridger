// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.workrule.WorkRuleModels.AckView;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.LinkedSetView;
import org.veridger.application.workrule.WorkRuleModels.ProposalView;
import org.veridger.application.workrule.WorkRuleModels.RuleChanges;
import org.veridger.application.workrule.WorkRuleModels.RuleCheckRow;
import org.veridger.application.workrule.WorkRuleModels.RuleCheckStatus;
import org.veridger.application.workrule.WorkRuleModels.RuleItemView;
import org.veridger.application.workrule.WorkRuleModels.RuleNotice;
import org.veridger.application.workrule.WorkRuleModels.RuleViolationView;
import org.veridger.application.workrule.WorkRuleModels.RulesSnapshot;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchResult;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationCommand.ItemInput;
import org.veridger.application.write.RecordVerificationCommand.TargetInput;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.RuleProposeCommand;
import org.veridger.application.write.RulesAckCommand;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WorkRuleCheckGate;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.application.write.WriteResult.RecordVerificationResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.testing.TestOwners;

/**
 * Boundary tests for {@link WorkRuleReadService} and {@link WorkRuleCheckGate}.
 */
@LedgerServiceTest
class WorkRuleReadBoundaryTest {

    private static final String PUBLISH_REASON = "publish rules for read boundary verification";

    private static DraftInput addRule(String level, List<String> phases, String role, String title, String body,
            @Nullable String overrides, int sortOrder) {
        return new DraftInput(null, WorkRuleDraftAction.ADD, level, phases, role, "PROCESS",
                null, null, overrides, sortOrder, title, body);
    }

    @Test
    @DisplayName("readRules validates format/lang/markdown-conflicts/since_rev and filters by phase, role, and revision diffs")
    void readRulesValidationFiltersAndSinceRevDiff(Scenario s) {
        WorkRuleReadService read = s.bean(WorkRuleReadService.class);
        WorkRuleDraftService drafts = s.bean(WorkRuleDraftService.class);
        WorkRulePublishService publish = s.bean(WorkRulePublishService.class);

        // Unknown project -> NOT_FOUND
        assertThatThrownBy(() -> read.readRules("no-such-project", null, null, null, null, "json", "en", null))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
        assertThatThrownBy(() -> read.findProjectSet("no-such-project"))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        // Invalid format & lang
        assertThatThrownBy(() -> read.readRules(s.projectId(), null, null, null, null, "xml", "en", null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));
        assertThatThrownBy(() -> read.readRules(s.projectId(), null, null, null, null, "json", "fr", null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));

        // Blank format/lang default cleanly
        assertThat(read.readRules(s.projectId(), "  ", "  ", null, null, "  ", "  ", List.of()).rules()).isEmpty();

        // The language is read by the one parser of the export: Unicode white space around it is stripped, and an unknown
        // language names the value without its white space
        assertThat(read.renderMarkdown(s.projectId(), "\u3000ko\u2003")).contains("lang=ko").contains("# 작업 규칙: ");
        assertThatThrownBy(() -> read.readRules(s.projectId(), null, null, null, null, "json", "\u3000fr ", null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reasonArgs()).containsExactly("fr"));

        // Markdown conflict with phase, role, sinceRev, and fields
        assertThatThrownBy(() -> read.readRules(s.projectId(), "GENERAL", null, null, null, "markdown", "en", null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.WORK_RULES_MARKDOWN_CONFLICT));
        assertThatThrownBy(() -> read.readRules(s.projectId(), null, "AUTHOR", null, null, "markdown", "en", null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.WORK_RULES_MARKDOWN_CONFLICT));
        assertThatThrownBy(() -> read.readRules(s.projectId(), null, null, null, 0L, "markdown", "en", null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.WORK_RULES_MARKDOWN_CONFLICT));
        assertThatThrownBy(() -> read.readRules(s.projectId(), null, null, null, null, "markdown", "en", List.of("id")))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.WORK_RULES_MARKDOWN_CONFLICT));

        // Publish rev 1 with AUTHOR, REVIEWER, ALL rules across different phases
        DraftItemView rAuthor = drafts.saveDraftAsOwner(s.code(),
                addRule("MUST", List.of("BEFORE_COMPLETE"), "AUTHOR", "Author rule", "Author body", null, 10),
                TestOwners.OWNER);
        DraftItemView rReviewer = drafts.saveDraftAsOwner(s.code(),
                addRule("SHOULD", List.of("BEFORE_REVIEW"), "REVIEWER", "Reviewer rule", "Reviewer body", null, 20),
                TestOwners.OWNER);
        DraftItemView rAll = drafts.saveDraftAsOwner(s.code(),
                addRule("MUST", List.of("GENERAL", "BEFORE_COMPLETE"), "ALL", "All rule", "All body", null, 30),
                TestOwners.OWNER);
        publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER);

        // Role filtering: ALL matches only ALL; AUTHOR matches AUTHOR+ALL; REVIEWER matches REVIEWER+ALL
        assertThat(read.readRules(s.projectId(), null, "ALL", false, null, "json", "en", null).rules())
                .extracting(RuleItemView::ruleId)
                .containsExactly(rAll.ruleId());
        assertThat(read.readRules(s.projectId(), null, "AUTHOR", false, null, "json", "en", null).rules())
                .extracting(RuleItemView::ruleId)
                .containsExactly(rAuthor.ruleId(), rAll.ruleId());
        assertThat(read.readRules(s.projectId(), null, "REVIEWER", false, null, "json", "en", null).rules())
                .extracting(RuleItemView::ruleId)
                .containsExactly(rReviewer.ruleId(), rAll.ruleId());

        // Phase filter automatically includes body text even when includeText=false
        RulesSnapshot byPhase = read.readRules(s.projectId(), "BEFORE_COMPLETE", "AUTHOR", false, null, "json", "en",
                null);
        assertThat(byPhase.rules()).extracting(RuleItemView::ruleId).containsExactly(rAuthor.ruleId(), rAll.ruleId());
        assertThat(byPhase.rules()).allSatisfy(r -> assertThat(r.body()).isNotBlank());

        // since_rev out of range (< 0 and > head.revNo)
        assertThatThrownBy(() -> read.readRules(s.projectId(), null, null, false, -1L, "json", "en", null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.OUT_OF_RANGE));
        assertThatThrownBy(() -> read.readRules(s.projectId(), null, null, false, 2L, "json", "en", null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.OUT_OF_RANGE));

        // since_rev = 0 reports all current rules as added
        RulesSnapshot fromZero = read.readRules(s.projectId(), null, null, true, 0L, "json", "en", null);
        assertThat(Objects.requireNonNull(fromZero.changes()).added()).hasSize(3);
        assertThat(fromZero.changes().changed()).isEmpty();
        assertThat(fromZero.changes().retired()).isEmpty();

        // Publish rev 2: change rAuthor, retire rReviewer, add rNew
        drafts.saveDraftAsOwner(s.code(),
                new DraftInput(rAuthor.ruleId(), WorkRuleDraftAction.CHANGE, "MUST", List.of("BEFORE_COMPLETE"),
                        "AUTHOR", "PROCESS", null, null, null, 10, "Author rule v2", "Author body v2"),
                TestOwners.OWNER);
        drafts.saveDraftAsOwner(s.code(),
                new DraftInput(rReviewer.ruleId(), WorkRuleDraftAction.RETIRE, "SHOULD", List.of("BEFORE_REVIEW"),
                        "REVIEWER", "PROCESS", null, null, null, null, null, null),
                TestOwners.OWNER);
        DraftItemView rNew = drafts.saveDraftAsOwner(s.code(),
                addRule("SHOULD", List.of("GENERAL"), "ALL", "New rule", "New body", null, 40),
                TestOwners.OWNER);
        publish.publishAsOwner(s.code(), "update and retire rules for diff test", null, TestOwners.OWNER);

        RulesSnapshot diff12 = read.readRules(s.projectId(), null, null, true, 1L, "json", "en", null);
        assertThat(Objects.requireNonNull(diff12.changes()).added()).extracting(RuleItemView::ruleId)
                .containsExactly(rNew.ruleId());
        assertThat(diff12.changes().changed()).singleElement().satisfies(c -> {
            assertThat(c.ruleId()).isEqualTo(rAuthor.ruleId());
            assertThat(c.fromVerNo()).isEqualTo(1L);
            assertThat(c.toVerNo()).isEqualTo(2L);
        });
        assertThat(diff12.changes().retired()).extracting(RuleItemView::ruleId).containsExactly(rReviewer.ruleId());

        // diffSetRevs handles toRev <= 0 and fromRev <= 0
        RuleChanges toZero = read.diffSetRevs(s.code(), 1L, 0L);
        assertThat(toZero.retired()).hasSize(3);
        RuleChanges fromZeroSet = read.diffSetRevs(s.code(), 0L, 1L);
        assertThat(fromZeroSet.added()).hasSize(3);
    }

    @Test
    @DisplayName("noticesFor, headSummaries, acks, unackedAuthorCount, violations, beforeReleaseChecklist, and proposal enrichment")
    void noticesAcksViolationsChecklistAndProposalEnrichment(Scenario s) {
        WorkRuleReadService read = s.bean(WorkRuleReadService.class);
        WorkRuleSetService sets = s.bean(WorkRuleSetService.class);
        WorkRuleDraftService drafts = s.bean(WorkRuleDraftService.class);
        WorkRulePublishService publish = s.bean(WorkRulePublishService.class);
        WorkRuleWriteService writes = s.bean(WorkRuleWriteService.class);
        ProjectService projects = s.bean(ProjectService.class);
        GrantService grants = s.bean(GrantService.class);
        SaveService saves = s.bean(SaveService.class);
        LinkService links = s.bean(LinkService.class);

        // Baseline rev-0 checks
        assertThat(read.noticesFor(null, List.of(s.projectId()))).isEmpty();
        assertThat(read.noticesFor(AuthorId.of(Scenario.AUTHOR), null)).isEmpty();
        assertThat(read.noticesFor(AuthorId.of(Scenario.AUTHOR), List.of())).isEmpty();
        assertThat(read.noticesFor(AuthorId.of(Scenario.AUTHOR), List.of("missing-proj", s.projectId()))).isEmpty();
        assertThat(read.beforeReleaseChecklist(s.projectId())).isEmpty();
        assertThat(read.unackedAuthorCount(s.projectId())).isZero();

        // Create two shared sets: one unpublished (linked), one published (linked)
        String unpubShared = "UNP" + s.code();
        String pubShared = "PUB" + s.code();
        sets.addSharedSet(unpubShared, "Unpublished Shared", TestOwners.OWNER);
        sets.addSharedSet(pubShared, "Published Shared", TestOwners.OWNER);
        DraftItemView sharedRel = drafts.saveDraftAsOwner(pubShared,
                addRule("MUST", List.of("BEFORE_RELEASE"), "ALL", "Shared release check", "Shared release body", null, 10),
                TestOwners.OWNER);
        publish.publishAsOwner(pubShared, PUBLISH_REASON, null, TestOwners.OWNER);
        sets.linkSharedSet(s.projectId(), unpubShared, 10, TestOwners.OWNER);
        sets.linkSharedSet(s.projectId(), pubShared, 20, TestOwners.OWNER);

        List<LinkedSetView> linked = read.linkedSetsOfProject(s.projectId());
        assertThat(linked).hasSize(2);
        assertThat(linked.get(0).latestRevNo()).isNull();
        assertThat(linked.get(1).latestRevNo()).isEqualTo(1L);

        // Project rule overriding shared BEFORE_RELEASE rule + a GENERAL rule
        DraftItemView projOverride = drafts.saveDraftAsOwner(s.code(),
                addRule("MUST", List.of("BEFORE_RELEASE"), "ALL", "Project release override", "Local release body",
                        sharedRel.ruleId(), 10),
                TestOwners.OWNER);
        DraftItemView projGeneral = drafts.saveDraftAsOwner(s.code(),
                addRule("SHOULD", List.of("GENERAL"), "ALL", "General rule", "General body", null, 20),
                TestOwners.OWNER);
        publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER);

        // headSummaries includes project head at rev 2
        Map<String, WorkRuleReadService.HeadSummary> summaries = read.headSummaries();
        assertThat(summaries).containsKey(s.projectId());
        assertThat(summaries.get(s.projectId()).revNo()).isEqualTo(2L);
        assertThat(summaries.get(s.projectId()).sha256()).isNotBlank();

        // beforeReleaseChecklist excludes overridden shared rule and non-BEFORE_RELEASE general rule
        assertThat(read.beforeReleaseChecklist(s.projectId()))
                .extracting(RuleItemView::ruleId)
                .containsExactly(projOverride.ruleId());

        // Ack at rev 2 by AUTHOR, then publish rev 3 and ack rev 3 by REVIEWER -> AUTHOR behind=true, REVIEWER behind=false
        RulesSnapshot snap2 = read.readRules(s.projectId(), null, null, false, null, "json", "en", null);
        writes.ack(Scenario.AUTHOR, new RulesAckCommand(Scenario.uuid(), s.projectId(), snap2.rulesRev(),
                snap2.rulesSha256()));
        assertThat(read.unackedAuthorCount(s.projectId())).isGreaterThan(0);

        drafts.saveDraftAsOwner(s.code(),
                new DraftInput(projGeneral.ruleId(), WorkRuleDraftAction.CHANGE, "SHOULD", List.of("GENERAL"),
                        "ALL", "PROCESS", null, null, null, 20, "General rule v2", "General body v2"),
                TestOwners.OWNER);
        publish.publishAsOwner(s.code(), "advance project to rev 3", null, TestOwners.OWNER);
        RulesSnapshot snap3 = read.readRules(s.projectId(), null, null, false, null, "json", "en", null);
        writes.ack(Scenario.REVIEWER, new RulesAckCommand(Scenario.uuid(), s.projectId(), snap3.rulesRev(),
                snap3.rulesSha256()));

        List<AckView> acks = read.acknowledgementsOfProject(s.projectId());
        assertThat(acks).anySatisfy(a -> {
            assertThat(a.authorId()).isEqualTo(Scenario.AUTHOR);
            assertThat(a.behind()).isTrue();
        });
        assertThat(acks).anySatisfy(a -> {
            assertThat(a.authorId()).isEqualTo(Scenario.REVIEWER);
            assertThat(a.behind()).isFalse();
        });

        // noticesFor reports behind rev for AUTHOR and omits up-to-date REVIEWER
        assertThat(read.noticesFor(AuthorId.of(Scenario.AUTHOR), List.of(s.projectId())))
                .containsExactly(new RuleNotice(s.projectId(), 3L, 2L));
        assertThat(read.noticesFor(AuthorId.of(Scenario.REVIEWER), List.of(s.projectId()))).isEmpty();

        // Project at rev > 0 with 0 active rules is omitted from noticesFor and has unackedAuthorCount = 0
        String emptyAfterRetireProj = s.projectId() + "-empty";
        String emptyCode = s.code() + "EMP";
        projects.add(new ProjectCommand(emptyAfterRetireProj, emptyCode, "Empty After Retire"), TestOwners.OWNER);
        DraftItemView tempRule = drafts.saveDraftAsOwner(emptyCode,
                addRule("SHOULD", List.of("GENERAL"), "ALL", "Temp", "Temp body", null, 10), TestOwners.OWNER);
        publish.publishAsOwner(emptyCode, PUBLISH_REASON, null, TestOwners.OWNER);
        drafts.saveDraftAsOwner(emptyCode, new DraftInput(tempRule.ruleId(), WorkRuleDraftAction.RETIRE, "SHOULD",
                List.of("GENERAL"), "ALL", "PROCESS", null, null, null, null, null, null), TestOwners.OWNER);
        publish.publishAsOwner(emptyCode, "retire sole rule", null, TestOwners.OWNER);
        assertThat(read.noticesFor(AuthorId.of(Scenario.AUTHOR), List.of(emptyAfterRetireProj))).isEmpty();
        assertThat(read.unackedAuthorCount(emptyAfterRetireProj)).isZero();

        // Violations: link an issue to projGeneral -> only projGeneral appears in violationsOfProject
        SaveResult issue = saves.save(Scenario.AUTHOR,
                new SaveCommand(Scenario.uuid(), "issue", null, null, Fields.of(s.issueFields("Rule breach")),
                        Scenario.REASON));
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_rule", issue.id(), projGeneral.ruleId(),
                Scenario.REASON, false));
        List<RuleViolationView> violations = read.violationsOfProject(s.projectId());
        assertThat(violations).singleElement().satisfies(v -> {
            assertThat(v.ruleId()).isEqualTo(projGeneral.ruleId());
            assertThat(v.issueIds()).containsExactly(issue.id());
        });

        // Proposal enrichment: CHANGE targeting projOverride (which overrides external sharedRel) -> ownerOnlyOverride=true
        grants.grant(new GrantCommand(Scenario.AUTHOR, s.projectId(), List.of("rule_propose"), null, null),
                TestOwners.OWNER);
        writes.propose(Scenario.AUTHOR, new RuleProposeCommand(Scenario.uuid(), s.projectId(), s.code(), "CHANGE",
                projOverride.ruleId(), "Edit override title", null, null, null, null, null, null, null, null,
                Scenario.REASON));
        // Also an ADD proposal directly overriding external sharedRel -> ownerOnlyOverride=true
        writes.propose(Scenario.AUTHOR, new RuleProposeCommand(Scenario.uuid(), s.projectId(), s.code(), "ADD",
                null, "New external override", "Body", "MUST", List.of("GENERAL"), "ALL", "PROCESS", null, null,
                sharedRel.ruleId(), Scenario.REASON));
        List<ProposalView> projProposals = read.proposalsOfProject(s.projectId(), WorkRuleProposalState.PENDING);
        assertThat(projProposals).hasSize(2);
        assertThat(projProposals).allSatisfy(p -> assertThat(p.ownerOnlyOverride()).isTrue());
        assertThat(read.proposalsOfProject(s.projectId(), null)).hasSize(2);
    }

    @Test
    @DisplayName("ruleCheckTable covers PASS/NA/STALE_VER/WAIVED/MISSING/empty-required and WorkRuleCheckGate supports batch waivers")
    void ruleCheckTableMatrixAndBatchWaiver(Scenario s) {
        s.requireVerification();
        WorkRuleReadService read = s.bean(WorkRuleReadService.class);
        WorkRuleSetService sets = s.bean(WorkRuleSetService.class);
        WorkRuleDraftService drafts = s.bean(WorkRuleDraftService.class);
        WorkRulePublishService publish = s.bean(WorkRulePublishService.class);
        WorkRuleWriteService ruleWrites = s.bean(WorkRuleWriteService.class);
        WorkRuleCheckGate checkGate = s.bean(WorkRuleCheckGate.class);
        ProjectAttributeService attrs = s.bean(ProjectAttributeService.class);
        SaveService saves = s.bean(SaveService.class);
        TransitionService transitions = s.bean(TransitionService.class);
        RecordVerificationService verifications = s.bean(RecordVerificationService.class);
        BatchService batch = s.bean(BatchService.class);

        // Check gate status when enforce == NONE and when enforce == CHECK at rev 0
        assertThat(checkGate.status(HistoryEntity.TASK, "T-1", ProjectId.of(s.projectId())).enforced()).isFalse();
        attrs.set(s.projectId(), List.of(ProjectAttrInput.single(ProjectAttrDef.RULES_ENFORCE, "CHECK")), null,
                TestOwners.OWNER);
        assertThat(checkGate.status(HistoryEntity.TASK, "T-1", ProjectId.of(s.projectId())).enforced()).isFalse();
        assertThat(read.ruleCheckTable(s.projectId(), DeliverableTarget.TASK, "T-1", null)).isEmpty();

        // Publish only non-required rules (SHOULD, REVIEWER-only MUST, GENERAL MUST) + overridden MUST BEFORE_COMPLETE
        String sharedCode = "CHK" + s.code();
        sets.addSharedSet(sharedCode, "Shared Check Base", TestOwners.OWNER);
        DraftItemView sharedMust = drafts.saveDraftAsOwner(sharedCode,
                addRule("MUST", List.of("BEFORE_COMPLETE"), "ALL", "Shared MUST", "Shared body", null, 10),
                TestOwners.OWNER);
        publish.publishAsOwner(sharedCode, PUBLISH_REASON, null, TestOwners.OWNER);
        sets.linkSharedSet(s.projectId(), sharedCode, 10, TestOwners.OWNER);

        // Override sharedMust with a SHOULD rule so required MUST BEFORE_COMPLETE list is EMPTY
        drafts.saveDraftAsOwner(s.code(),
                addRule("SHOULD", List.of("BEFORE_COMPLETE"), "ALL", "Downgraded override", "Local should",
                        sharedMust.ruleId(), 10),
                TestOwners.OWNER);
        drafts.saveDraftAsOwner(s.code(),
                addRule("MUST", List.of("BEFORE_COMPLETE"), "REVIEWER", "Reviewer MUST", "Reviewer only", null, 20),
                TestOwners.OWNER);
        drafts.saveDraftAsOwner(s.code(),
                addRule("MUST", List.of("GENERAL"), "AUTHOR", "General MUST", "General only", null, 30),
                TestOwners.OWNER);
        publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER);

        // Both ruleCheckTable and checkGate treat empty required list as satisfied
        assertThat(read.ruleCheckTable(s.projectId(), DeliverableTarget.TASK, "T-1", null)).isEmpty();
        RuleCheckStatus noReqStatus = checkGate.status(HistoryEntity.TASK, "T-1", ProjectId.of(s.projectId()));
        assertThat(noReqStatus.enforced()).isTrue();
        assertThat(noReqStatus.hasMissing()).isFalse();

        // Publish 4 required MUST BEFORE_COMPLETE rules (mix of AUTHOR and ALL)
        DraftItemView rPass = drafts.saveDraftAsOwner(s.code(),
                addRule("MUST", List.of("BEFORE_COMPLETE"), "AUTHOR", "Rule Pass", "Body 1", null, 40),
                TestOwners.OWNER);
        DraftItemView rNa = drafts.saveDraftAsOwner(s.code(),
                addRule("MUST", List.of("BEFORE_COMPLETE"), "ALL", "Rule NA", "Body 2", null, 50),
                TestOwners.OWNER);
        DraftItemView rStale = drafts.saveDraftAsOwner(s.code(),
                addRule("MUST", List.of("BEFORE_COMPLETE"), "AUTHOR", "Rule Stale", "Body 3", null, 60),
                TestOwners.OWNER);
        DraftItemView rWaived = drafts.saveDraftAsOwner(s.code(),
                addRule("MUST", List.of("BEFORE_COMPLETE"), "ALL", "Rule Waived", "Body 4", null, 70),
                TestOwners.OWNER);
        publish.publishAsOwner(s.code(), "publish four required rules", null, TestOwners.OWNER);

        // Ack rev 3 for AUTHOR and REVIEWER
        RulesSnapshot snap3 = read.readRules(s.projectId(), null, null, false, null, "json", "en", null);
        ruleWrites.ack(Scenario.AUTHOR, new RulesAckCommand(Scenario.uuid(), s.projectId(), snap3.rulesRev(),
                snap3.rulesSha256()));
        ruleWrites.ack(Scenario.REVIEWER, new RulesAckCommand(Scenario.uuid(), s.projectId(), snap3.rulesRev(),
                snap3.rulesSha256()));

        // Create a task and record an initial PASS VER checking rPass(v1), rNa(v1), rStale(v1), plus an unrelated non-rule item
        SaveResult task1 = saves.save(Scenario.AUTHOR,
                new SaveCommand(Scenario.uuid(), "task", null, null, Fields.of(s.taskFields("Matrix task")),
                        Scenario.REASON));
        transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "task", task1.id(), 1L,
                "ACTIVE", Scenario.REASON, null, null, null, null));

        RecordVerificationResult verOldRev = verifications.recordVerification(Scenario.REVIEWER,
                new RecordVerificationCommand(Scenario.uuid(), s.projectId(),
                        List.of(new TargetInput("task", task1.id())), "ver at rev 3",
                        List.of(
                                new ItemInput("general", "ran", "ok", "ok", "PASS", null),
                                new ItemInput("pass rule", "ran", "ok", "passed", "PASS", rPass.ruleId()),
                                new ItemInput("na rule", "ran", "na", "not applicable to docs", "NA", rNa.ruleId()),
                                new ItemInput("stale rule", "ran", "ok", "v1 ok", "PASS", rStale.ruleId())),
                        "PASS", Scenario.REASON, null, null, List.of()));

        // Complete task1 at rev 3 via batch with waiver for rWaived -> exercises deferred batch waiver!
        BatchResult waivedBatch = batch.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.Transition("task", task1.id(), 2L, "COMPLETED", Scenario.REASON,
                        Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), null, null,
                        "Waived rule 4 inside batch transaction")));
        assertThat(waivedBatch.results()).hasSize(1);
        assertThat(s.bean(WorkRuleReadRepository.class).waiversOfTarget(DeliverableTarget.TASK, task1.id()))
                .singleElement()
                .satisfies(w -> {
                    assertThat(w.rulesRev()).isEqualTo(snap3.rulesRev());
                    assertThat(w.missingRules()).contains(rWaived.ruleId());
                });

        // At rev 3, task1 ruleCheckTable shows PASS, NA, PASS(rStale v1), WAIVED(rWaived)
        List<RuleCheckRow> tableRev3 = read.ruleCheckTable(s.projectId(), DeliverableTarget.TASK, task1.id(),
                verOldRev.id());
        assertThat(tableRev3).extracting(RuleCheckRow::ruleId, RuleCheckRow::status).containsExactly(
                org.assertj.core.groups.Tuple.tuple(rPass.ruleId(), "PASS"),
                org.assertj.core.groups.Tuple.tuple(rNa.ruleId(), "NA"),
                org.assertj.core.groups.Tuple.tuple(rStale.ruleId(), "PASS"),
                org.assertj.core.groups.Tuple.tuple(rWaived.ruleId(), "WAIVED"));

        // Bump rStale to v2 and add rMissing -> rev 4; old rev-3 waiver is ignored, verOldRev shows STALE_VER + MISSING
        drafts.saveDraftAsOwner(s.code(),
                new DraftInput(rStale.ruleId(), WorkRuleDraftAction.CHANGE, "MUST", List.of("BEFORE_COMPLETE"),
                        "AUTHOR", "PROCESS", null, null, null, 60, "Rule Stale v2", "Updated body"),
                TestOwners.OWNER);
        DraftItemView rMissing = drafts.saveDraftAsOwner(s.code(),
                addRule("MUST", List.of("BEFORE_COMPLETE"), "ALL", "Rule Missing", "Body 5", null, 80),
                TestOwners.OWNER);
        publish.publishAsOwner(s.code(), "bump rStale and add rMissing", null, TestOwners.OWNER);

        List<RuleCheckRow> tableRev4 = read.ruleCheckTable(s.projectId(), DeliverableTarget.TASK, task1.id(),
                verOldRev.id());
        assertThat(tableRev4).extracting(RuleCheckRow::ruleId, RuleCheckRow::status).containsExactly(
                org.assertj.core.groups.Tuple.tuple(rPass.ruleId(), "PASS"),
                org.assertj.core.groups.Tuple.tuple(rNa.ruleId(), "NA"),
                org.assertj.core.groups.Tuple.tuple(rStale.ruleId(), "STALE_VER"),
                org.assertj.core.groups.Tuple.tuple(rWaived.ruleId(), "MISSING"),
                org.assertj.core.groups.Tuple.tuple(rMissing.ruleId(), "MISSING"));

        // Without verificationId or target -> all MISSING
        assertThat(read.ruleCheckTable(s.projectId(), null, null, null))
                .hasSize(5)
                .allSatisfy(row -> assertThat(row.status()).isEqualTo("MISSING"));

        // Create task2 at rev 4 with a FAILing verification -> checkGate sees non-passing VER and refuses RULES_UNCHECKED
        RulesSnapshot snap4 = read.readRules(s.projectId(), null, null, false, null, "json", "en", null);
        ruleWrites.ack(Scenario.AUTHOR, new RulesAckCommand(Scenario.uuid(), s.projectId(), snap4.rulesRev(),
                snap4.rulesSha256()));
        ruleWrites.ack(Scenario.REVIEWER, new RulesAckCommand(Scenario.uuid(), s.projectId(), snap4.rulesRev(),
                snap4.rulesSha256()));
        SaveResult task2 = saves.save(Scenario.AUTHOR,
                new SaveCommand(Scenario.uuid(), "task", null, null, Fields.of(s.taskFields("Failing VER task")),
                        Scenario.REASON));
        transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "task", task2.id(), 1L,
                "ACTIVE", Scenario.REASON, null, null, null, null));
        verifications.recordVerification(Scenario.REVIEWER,
                new RecordVerificationCommand(Scenario.uuid(), s.projectId(),
                        List.of(new TargetInput("task", task2.id())), "fail ver",
                        List.of(new ItemInput("failed check", "ran", "ok", "failed", "FAIL", rPass.ruleId())),
                        "FAIL", Scenario.REASON, null, null, List.of()));
        assertThatThrownBy(() -> transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "task",
                task2.id(), 2L, "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.AUTHOR), "waive verification to reach check gate", null, null)))
                .isInstanceOfSatisfying(TransitionException.class,
                        e -> assertThat(e.code()).isEqualTo(TransitionCode.RULES_UNCHECKED));

        // Now pass VER with stale v1 item for rStale (wait: VER records current verNo=2, so check with NA + PASS + waive rStale/rWaived/rMissing)
        RecordVerificationResult verPass2 = verifications.recordVerification(Scenario.REVIEWER,
                new RecordVerificationCommand(Scenario.uuid(), s.projectId(),
                        List.of(new TargetInput("task", task2.id())), "partial pass ver",
                        List.of(
                                new ItemInput("pass rule", "ran", "ok", "ok", "PASS", rPass.ruleId()),
                                new ItemInput("na rule", "ran", "na", "not applicable", "NA", rNa.ruleId())),
                        "PASS", Scenario.REASON, null, null, List.of()));
        transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "task", task2.id(), 2L,
                "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.AUTHOR), null, null,
                "Waiving remaining 3 rules after manual sign-off"));
        assertThat(read.ruleCheckTable(s.projectId(), DeliverableTarget.TASK, task2.id(), verPass2.id()))
                .extracting(RuleCheckRow::ruleId, RuleCheckRow::status).containsExactly(
                        org.assertj.core.groups.Tuple.tuple(rPass.ruleId(), "PASS"),
                        org.assertj.core.groups.Tuple.tuple(rNa.ruleId(), "NA"),
                        org.assertj.core.groups.Tuple.tuple(rStale.ruleId(), "WAIVED"),
                        org.assertj.core.groups.Tuple.tuple(rWaived.ruleId(), "WAIVED"),
                        org.assertj.core.groups.Tuple.tuple(rMissing.ruleId(), "WAIVED"));
    }
}
