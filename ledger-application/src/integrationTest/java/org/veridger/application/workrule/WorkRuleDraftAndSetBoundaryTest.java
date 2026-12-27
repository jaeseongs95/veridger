// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.apptest.Refusals.failedWith;
import static org.veridger.apptest.Refusals.refusal;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.support.LinkedSetOrder;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.WorkRuleContext;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.ProjectLimitStatus;
import org.veridger.application.workrule.WorkRuleModels.PublishResult;
import org.veridger.application.workrule.WorkRuleModels.RevertResult;
import org.veridger.application.workrule.WorkRuleModels.RuleSetView;
import org.veridger.application.workrule.WorkRuleSetService.TogglePreview;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrService;
import org.veridger.application.write.RuleDecideCommand;
import org.veridger.application.write.RuleProposeCommand;
import org.veridger.application.write.RulesAckCommand;
import org.veridger.application.write.RulesPublishCommand;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.application.write.WriteResult.AdrResult;
import org.veridger.application.write.WriteResult.RuleDecideResult;
import org.veridger.application.write.WriteResult.RuleProposeResult;
import org.veridger.application.write.WriteResult.RulesAckResult;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleSetState;
import org.veridger.domain.workrule.WorkRuleText;
import org.veridger.testing.TestOwners;

/**
 * Boundary, negative-path, and S8786 linear-time Markdown import regression tests for
 * {@link WorkRuleDraftService}, {@link WorkRuleSetService}, {@link WorkRulePublishService}, {@link WorkRulePlanner},
 * and delegated rule write operations.
 */
@VeridgerKind("INT")
@WorkRuleContext
class WorkRuleDraftAndSetBoundaryTest {

    private static final String PUBLISH_REASON = "publish rules for draft and set boundary test";
    private static final String PROPOSER = "claude:boundary-proposer";
    private static final String PUBLISHER = "codex:boundary-publisher";

    private static DraftInput addInput(String title, String body, Integer sortOrder) {
        return new DraftInput(null, WorkRuleDraftAction.ADD, "MUST", List.of("GENERAL"), "ALL", "PROCESS",
                null, null, null, sortOrder, title, body);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8877")
    @Test
    @DisplayName("Markdown import parses headings/bullets/numbers/levels, truncates long titles, and handles pathological inputs in linear time")
    void markdownImportNormalEdgeAndPathologicalInputs(Scenario s) {
        WorkRuleDraftService drafts = s.bean(WorkRuleDraftService.class);
        WorkRuleSetService sets = s.bean(WorkRuleSetService.class);

        // Null content -> REQUIRED; unknown set -> NOT_FOUND (dryRun and real); retired set -> WORK_RULE_SET_CONSTRAINT
        assertThatThrownBy(() -> drafts.importMarkdownAsOwner(s.code(), null, true, TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));
        assertThatThrownBy(() -> drafts.importMarkdownAsOwner("NOSUCHSET", "- MUST verify", true, TestOwners.OWNER))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
        assertThatThrownBy(() -> drafts.importMarkdownAsOwner("NOSUCHSET", "- MUST verify", false, TestOwners.OWNER))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        String retiredSet = "RET" + s.code();
        sets.addSharedSet(retiredSet, "Retired Import Target", TestOwners.OWNER);
        sets.retireSharedSet(retiredSet, TestOwners.OWNER);
        assertThatThrownBy(() -> drafts.importMarkdownAsOwner(retiredSet, "- MUST verify", false, TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.WORK_RULE_SET_CONSTRAINT));

        // Normal + syntactic edge cases: code/EN/KO/unrecognized headings, #, #NoSpace, plain text, !nonDigit,
        // -, *, 12., 12, 12a, -NoSpace, blank bullet, MUST/반드시/SHOULD/권장/default, >200 char title truncation
        String longItem = "MUST " + "x".repeat(WorkRuleText.MAX_TITLE + 40);
        String markdown = String.join("\n",
                "",
                "   ",
                "Plain introductory line",
                "!exclamation line before digit range",
                "###",
                "#NoSpaceHeading",
                "# SECURITY",
                "- MUST validate all untrusted payloads",
                "  * 반드시 비밀번호를 로그에 남기지 않는다",
                "## Quality",
                "12. SHOULD add boundary tests",
                "12",
                "12a not a numbered item",
                "-NoSpaceBullet",
                "-    ",
                "- " + Character.toString(0x3164),
                "### Unknown Heading Keeps Previous Kind",
                "- 권장 코드 리뷰 체크리스트",
                "# 보안",
                "- Plain rule defaults cleanly",
                "## Environment",
                "- Another rule matched by heading",
                "- " + longItem);

        // Pre-seed one draft so nextSortOrder iterates existing drafts as well
        s.stageDraft(s.code(), addInput("Pre-existing draft", "Body", 50));

        List<DraftItemView> dryRun = drafts.importMarkdownAsOwner(s.code(), markdown, true, TestOwners.OWNER);
        assertThat(dryRun).hasSize(7);
        assertThat(dryRun.getFirst().kindCode()).isEqualTo("SECURITY");
        assertThat(dryRun.get(0).level()).isEqualTo(WorkRuleLevel.MUST);
        assertThat(dryRun.get(0).sortOrder()).isEqualTo(60);
        assertThat(dryRun.get(1).level()).isEqualTo(WorkRuleLevel.MUST);
        assertThat(dryRun.get(2).kindCode()).isEqualTo("QUALITY");
        assertThat(dryRun.get(2).level()).isEqualTo(WorkRuleLevel.SHOULD);
        assertThat(dryRun.get(3).kindCode()).isEqualTo("QUALITY");
        assertThat(dryRun.get(3).level()).isEqualTo(WorkRuleLevel.SHOULD);
        assertThat(dryRun.get(4).kindCode()).isEqualTo("SECURITY");
        assertThat(dryRun.get(4).level()).isEqualTo(WorkRuleLevel.SHOULD);
        assertThat(dryRun.get(5).kindCode()).isEqualTo("ENV");
        assertThat(dryRun.get(6).title()).hasSize(WorkRuleText.MAX_TITLE);
        assertThat(dryRun.get(6).body()).hasSize(longItem.length());

        // Real import persists all 7 items
        List<DraftItemView> imported = drafts.importMarkdownAsOwner(s.code(), markdown, false, TestOwners.OWNER);
        assertThat(imported).hasSize(7);

        // Pathological ReDoS-triggering inputs complete deterministically with zero false items
        String pathological = String.join("\n",
                "# " + " ".repeat(40_000),
                "- " + " ".repeat(40_000),
                " ".repeat(40_000) + "9".repeat(20_000),
                "#".repeat(40_000) + " ".repeat(20_000) + "SECURITY",
                "1." + " ".repeat(40_000) + "MUST stay linear");
        List<DraftItemView> pathologicalRes = drafts.importMarkdownAsOwner(s.code(), pathological, true,
                TestOwners.OWNER);
        assertThat(pathologicalRes).singleElement().satisfies(item -> {
            assertThat(item.kindCode()).isEqualTo("SECURITY");
            assertThat(item.level()).isEqualTo(WorkRuleLevel.MUST);
            assertThat(item.title()).isEqualTo("MUST stay linear");
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8878")
    @Test
    @DisplayName("WorkRuleDraftService enforces validation, wrong-set, self-override, ADD-update, delete, revert, ADR, and proposal decision boundaries")
    void draftServiceBoundariesAndOwnerDecisions(Scenario s) {
        WorkRuleDraftService drafts = s.bean(WorkRuleDraftService.class);
        WorkRuleSetService sets = s.bean(WorkRuleSetService.class);
        WorkRulePublishService publish = s.bean(WorkRulePublishService.class);
        WorkRuleReadService read = s.bean(WorkRuleReadService.class);
        WorkRuleWriteService writes = s.bean(WorkRuleWriteService.class);
        AdrService adrs = s.bean(AdrService.class);
        ProjectService projects = s.bean(ProjectService.class);
        GrantService grants = s.bean(GrantService.class);

        // Null input / null action / unknown set / retired set
        assertThatThrownBy(() -> drafts.saveDraftAsOwner(s.code(), null, 0L, TestOwners.OWNER))
                .satisfies(refusal("action", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> drafts.saveDraftAsOwner(s.code(),
                new DraftInput(null, null, "MUST", List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 1, "T", "B"), read.findSet(s.code()).draftRev(),
                TestOwners.OWNER))
                .satisfies(refusal("action", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> drafts.saveDraftAsOwner("NOSUCHSET", addInput("T", "B", 1), 0L, TestOwners.OWNER))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        String retiredSet = "DRS" + s.code();
        sets.addSharedSet(retiredSet, "Retired", TestOwners.OWNER);
        sets.retireSharedSet(retiredSet, TestOwners.OWNER);
        assertThatThrownBy(() -> drafts.saveDraftAsOwner(retiredSet, addInput("T", "B", 1),
                s.shownDraftRev(retiredSet), TestOwners.OWNER))
                .satisfies(refusal("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, retiredSet));

        // ADD draft creation (with blank ruleId and blank overridesRuleId) -> update existing ADD draft -> delete
        DraftItemView added = s.stageDraft(s.code(),
                new DraftInput("   ", WorkRuleDraftAction.ADD, "MUST", List.of("GENERAL"), "ALL", "PROCESS",
                        null, null, "   ", 15, "Draft 1", "Body 1"));
        DraftItemView updatedExplicit = s.stageDraft(s.code(),
                new DraftInput(added.ruleId(), WorkRuleDraftAction.ADD, "SHOULD", List.of("GENERAL"), "ALL", "QUALITY",
                        null, null, null, 25, "Draft 1 edited", "Body 1 edited"));
        assertThat(updatedExplicit.sortOrder()).isEqualTo(25);
        DraftItemView updatedKeepSort = s.stageDraft(s.code(),
                new DraftInput(added.ruleId(), WorkRuleDraftAction.ADD, "MUST", List.of("GENERAL"), "ALL", "QUALITY",
                        null, null, null, null, "Draft 1 edited 2", "Body 1 edited 2"));
        assertThat(updatedKeepSort.sortOrder()).isEqualTo(25);

        // Updating non-existent ADD draft or an ADD draft belonging to another set -> NOT_FOUND
        assertThatThrownBy(() -> drafts.saveDraftAsOwner(s.code(),
                new DraftInput(s.code() + "-R-9999", WorkRuleDraftAction.ADD, "MUST", List.of("GENERAL"), "ALL",
                        "PROCESS", null, null, null, 1, "T", "B"), read.findSet(s.code()).draftRev(),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
        String foreignDraftSet = "FDS" + s.code();
        sets.addSharedSet(foreignDraftSet, "Foreign Draft Set", TestOwners.OWNER);
        DraftItemView foreignDraft = s.stageDraft(foreignDraftSet, addInput("Foreign", "Body", 10));
        assertThatThrownBy(() -> drafts.saveDraftAsOwner(s.code(),
                new DraftInput(foreignDraft.ruleId(), WorkRuleDraftAction.ADD, "MUST", List.of("GENERAL"), "ALL",
                        "PROCESS", null, null, null, 1, "T", "B"), read.findSet(s.code()).draftRev(),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        // deleteDraftAsOwner boundaries: unknown set, unknown draft, existing draft
        assertThatThrownBy(() -> drafts.deleteDraftAsOwner("NOSUCHSET", added.ruleId(), 0L, TestOwners.OWNER))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
        assertThatThrownBy(() -> drafts.deleteDraftAsOwner(s.code(), s.code() + "-R-9999",
                s.shownDraftRev(s.code()), TestOwners.OWNER))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
        s.discardDraft(s.code(), added.ruleId());
        assertThat(read.draftsOfSet(s.code())).isEmpty();

        // Publish two rules (r1, r2) and create a shared set with s1 for cross-set & ADR checks
        DraftItemView r1 = s.stageDraft(s.code(), addInput("Rule 1", "Body 1", 10));
        DraftItemView r2 = s.stageDraft(s.code(), addInput("Rule 2", "Body 2", 20));
        publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER);

        String otherSet = "OTH" + s.code();
        sets.addSharedSet(otherSet, "Other Shared", TestOwners.OWNER);
        DraftItemView s1 = s.stageDraft(otherSet, addInput("Shared 1", "Shared body", 10));
        publish.publishAsOwner(otherSet, PUBLISH_REASON, null, TestOwners.OWNER);

        // CHANGE draft with null sortOrder preserves latest.sortOrder(); trying to overwrite CHANGE draft via ADD -> NOT_FOUND
        DraftItemView changedKeepSort = s.stageDraft(s.code(),
                new DraftInput(r1.ruleId(), WorkRuleDraftAction.CHANGE, "MUST", List.of("GENERAL"), "ALL", "PROCESS",
                        null, null, null, null, "Rule 1 keep sort", "Body 1"));
        assertThat(changedKeepSort.sortOrder()).isEqualTo(10);
        assertThatThrownBy(() -> drafts.saveDraftAsOwner(s.code(),
                new DraftInput(r1.ruleId(), WorkRuleDraftAction.ADD, "MUST", List.of("GENERAL"), "ALL", "PROCESS",
                        null, null, null, 10, "Wrong action", "Body"), read.findSet(s.code()).draftRev(),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
        s.discardDraft(s.code(), r1.ruleId());

        // CHANGE / RETIRE wrong set -> WORK_RULE_WRONG_SET; self-override -> WORK_RULE_OVERRIDE_INVALID
        assertThatThrownBy(() -> drafts.saveDraftAsOwner(s.code(),
                new DraftInput(s1.ruleId(), WorkRuleDraftAction.CHANGE, "MUST", List.of("GENERAL"), "ALL", "PROCESS",
                        null, null, null, 10, "Cross set", "Body"), read.findSet(s.code()).draftRev(),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.WORK_RULE_WRONG_SET));
        assertThatThrownBy(() -> drafts.saveDraftAsOwner(s.code(),
                new DraftInput(s1.ruleId(), WorkRuleDraftAction.RETIRE, "MUST", List.of("GENERAL"), "ALL", "PROCESS",
                        null, null, null, null, null, null), read.findSet(s.code()).draftRev(),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.WORK_RULE_WRONG_SET));
        assertThatThrownBy(() -> drafts.saveDraftAsOwner(s.code(),
                new DraftInput(r1.ruleId(), WorkRuleDraftAction.CHANGE, "MUST", List.of("GENERAL"), "ALL", "PROCESS",
                        null, null, r1.ruleId(), 10, "Self override", "Body"), read.findSet(s.code()).draftRev(),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.WORK_RULE_OVERRIDE_INVALID));

        // validateAdrRef: unknown set, nonexistent ADR, cross-project ADR on PROJECT set, valid ADR on SHARED set
        String otherProj = s.projectId() + "-adr";
        String otherProjCode = s.code() + "ADR";
        projects.add(new ProjectCommand(otherProj, otherProjCode, "Other ADR Project"), TestOwners.OWNER);
        grants.grant(new GrantCommand(Scenario.AUTHOR, otherProj, List.of("adr_create"), null, null), TestOwners.OWNER);
        AdrResult otherAdr = adrs.save(Scenario.AUTHOR, new AdrSaveCommand(Scenario.uuid(), null, 0L, otherProj,
                "Other ADR", "ctx", "dec", null, null, null, null, null, List.of(), null, List.of(), Scenario.REASON));
        assertThatThrownBy(() -> drafts.validateAdrRef("NOSUCHSET", otherAdr.id()))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "work_rule_set", "NOSUCHSET"));
        assertThatThrownBy(() -> drafts.validateAdrRef(s.code(), s.code() + "-ADR-9999"))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.WORK_RULE_ADR_INVALID));
        assertThatThrownBy(() -> drafts.validateAdrRef(s.code(), otherAdr.id()))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.WORK_RULE_ADR_INVALID));
        assertThat(drafts.validateAdrRef(otherSet, otherAdr.id())).isEqualTo(otherAdr.id());

        // revertDraftsToRevAsOwner boundaries: rev < 1, unknown set, unknown rev, valid revert
        assertThatThrownBy(() -> drafts.revertDraftsToRevAsOwner(s.code(), 0L, 0L, TestOwners.OWNER))
                .satisfies(refusal("rev_no", ValidationReason.OUT_OF_RANGE, "1", "MAX"));
        assertThatThrownBy(() -> drafts.revertDraftsToRevAsOwner("NOSUCHSET", 1L, 0L, TestOwners.OWNER))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "work_rule_set", "NOSUCHSET"));
        assertThatThrownBy(() -> drafts.revertDraftsToRevAsOwner(s.code(), 99L,
                s.shownDraftRev(s.code()), TestOwners.OWNER))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "work_rule_rev", s.code() + "@99"));
        RevertResult rev1 = drafts.revertDraftsToRevAsOwner(s.code(), 1L,
                s.shownDraftRev(s.code()), TestOwners.OWNER);
        assertThat(rev1.createdDrafts()).isEqualTo(2);
        s.discardDraft(s.code(), r1.ruleId());
        s.discardDraft(s.code(), r2.ruleId());

        // decideProposalAsOwner: accept CHANGE with blank reason (uses default), accept RETIRE with explicit reason,
        // reject with blank reason -> REASON_INVALID, stale version -> VERSION_CONFLICT
        grants.grant(new GrantCommand(Scenario.AUTHOR, s.projectId(), List.of("rule_propose"), null, null),
                TestOwners.OWNER);
        RuleProposeResult propChange = writes.propose(Scenario.AUTHOR, new RuleProposeCommand(Scenario.uuid(),
                s.projectId(), s.code(), "CHANGE", r1.ruleId(), "Proposed R1 v2", "Proposed Body 1 v2", "SHOULD",
                List.of("BEFORE_COMPLETE"), "AUTHOR", "QUALITY", null, null, null, Scenario.REASON));
        RuleProposeResult propRetire = writes.propose(Scenario.AUTHOR, new RuleProposeCommand(Scenario.uuid(),
                s.projectId(), s.code(), "RETIRE", r2.ruleId(), null, null, null, null, null, null, null, null, null,
                Scenario.REASON));

        assertThatThrownBy(() -> drafts.decideProposalAsOwner(s.code(), propChange.proposalId(), false, "   ", 0L,
                s.shownDraftRev(s.code()), TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ValidationCode.REASON_INVALID));
        assertThatThrownBy(() -> drafts.decideProposalAsOwner(s.code(), propChange.proposalId(), true, null, 99L,
                s.shownDraftRev(s.code()), TestOwners.OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));

        long revAfterChange = drafts.decideProposalAsOwner(s.code(), propChange.proposalId(), true, "   ", 0L,
                s.shownDraftRev(s.code()), TestOwners.OWNER);
        assertThat(revAfterChange).isGreaterThan(0L);
        long revAfterRetire = drafts.decideProposalAsOwner(s.code(), propRetire.proposalId(), true,
                "Owner explicitly accepts retire proposal", 0L, s.shownDraftRev(s.code()), TestOwners.OWNER);
        assertThat(revAfterRetire).isGreaterThan(revAfterChange);
        // Re-deciding already accepted proposal -> VERSION_CONFLICT
        assertThatThrownBy(() -> drafts.decideProposalAsOwner(s.code(), propChange.proposalId(), false,
                "Cannot reject after accept", 1L, s.shownDraftRev(s.code()), TestOwners.OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8879")
    @Test
    @DisplayName("WorkRuleSetService, WorkRulePublishService, and WorkRulePlanner enforce set constraints, reorder, cycles, and 64 KiB limits")
    void setServicePublishAndPlannerBoundaries(Scenario s) {
        WorkRuleSetService sets = s.bean(WorkRuleSetService.class);
        WorkRulePublishService publish = s.bean(WorkRulePublishService.class);

        // renameSharedSet: unknown, PROJECT set, valid
        assertThatThrownBy(() -> sets.renameSharedSet("NOSUCHSET", "New Name", TestOwners.OWNER))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "work_rule_set", "NOSUCHSET"));
        assertThatThrownBy(() -> sets.renameSharedSet(s.code(), "Cannot Rename Project Set", TestOwners.OWNER))
                .satisfies(refusal("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, s.code()));

        String setA = "SA" + s.code();
        String setB = "SB" + s.code();
        sets.addSharedSet(setA, "Set A", TestOwners.OWNER);
        sets.addSharedSet(setB, "Set B", TestOwners.OWNER);
        RuleSetView renamedA = sets.renameSharedSet(setA, "Set A Renamed", TestOwners.OWNER);
        assertThat(renamedA.name()).isEqualTo("Set A Renamed");

        // retireSharedSet: unknown, PROJECT set, linked set, valid retire, idempotent second retire
        assertThatThrownBy(() -> sets.retireSharedSet("NOSUCHSET", TestOwners.OWNER))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "work_rule_set", "NOSUCHSET"));
        assertThatThrownBy(() -> sets.retireSharedSet(s.code(), TestOwners.OWNER))
                .satisfies(refusal("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, s.code()));

        String setRet = "SR" + s.code();
        sets.addSharedSet(setRet, "Retirable", TestOwners.OWNER);
        RuleSetView retired = sets.retireSharedSet(setRet, TestOwners.OWNER);
        assertThat(retired.state()).isEqualTo(WorkRuleSetState.RETIRED);
        assertThat(sets.retireSharedSet(setRet, TestOwners.OWNER).state()).isEqualTo(WorkRuleSetState.RETIRED);

        // linkSharedSet / unlinkSharedSet boundaries
        assertThatThrownBy(() -> sets.linkSharedSet("no-such-proj", setA, 10, TestOwners.OWNER))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "project", "no-such-proj"));
        assertThatThrownBy(() -> sets.linkSharedSet(s.projectId(), "NOSUCHSET", 10, TestOwners.OWNER))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "work_rule_set", "NOSUCHSET"));
        assertThatThrownBy(() -> sets.linkSharedSet(s.projectId(), s.code(), 10, TestOwners.OWNER))
                .satisfies(refusal("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, s.code()));
        assertThatThrownBy(() -> sets.linkSharedSet(s.projectId(), setRet, 10, TestOwners.OWNER))
                .satisfies(refusal("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, setRet));
        sets.linkSharedSet(s.projectId(), setA, 10, TestOwners.OWNER);
        assertThatThrownBy(() -> sets.linkSharedSet(s.projectId(), setA, 20, TestOwners.OWNER))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));

        assertThatThrownBy(() -> sets.unlinkSharedSet("no-such-proj", setA, TestOwners.OWNER))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "project", "no-such-proj"));
        assertThatThrownBy(() -> sets.unlinkSharedSet(s.projectId(), "NOSUCHSET", TestOwners.OWNER))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "work_rule_set", "NOSUCHSET"));
        assertThatThrownBy(() -> sets.unlinkSharedSet(s.projectId(), setB, TestOwners.OWNER))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "work_rule_set_project", s.projectId() + ":" + setB));

        // reorderLinkedSets boundaries: unknown project, null list, duplicate, unknown set, mismatched set, unpublished no-bump
        sets.linkSharedSet(s.projectId(), setB, 20, TestOwners.OWNER);
        String shown = LinkedSetOrder.shown(s.bean(WorkRuleReadService.class), s.projectId());
        assertThatThrownBy(() -> sets.reorderLinkedSets("no-such-proj", List.of(setA, setB), "not compared", TestOwners.OWNER))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "project", "no-such-proj"));
        assertThatThrownBy(() -> sets.reorderLinkedSets(s.projectId(), null, shown, TestOwners.OWNER))
                .satisfies(refusal("set_codes", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> sets.reorderLinkedSets(s.projectId(), List.of(setA, setA), shown, TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.LISTED_TWICE));
        assertThatThrownBy(() -> sets.reorderLinkedSets(s.projectId(), List.of("NOSUCHSET"), shown, TestOwners.OWNER))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "work_rule_set", "NOSUCHSET"));
        assertThatThrownBy(() -> sets.reorderLinkedSets(s.projectId(), List.of(setA), shown, TestOwners.OWNER))
                .satisfies(refusal("set_codes", ValidationReason.UNKNOWN_VALUE, setA));
        // Reordering unpublished sets produces no head bump
        assertThat(sets.reorderLinkedSets(s.projectId(), List.of(setB, setA), shown, TestOwners.OWNER)).isEmpty();

        // publishAsOwner boundaries: retired set, unknown set (both null and non-null expectedDraftRev)
        assertThatThrownBy(() -> publish.publishAsOwner(setRet, PUBLISH_REASON, null, TestOwners.OWNER))
                .satisfies(refusal("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, setRet));
        assertThatThrownBy(() -> publish.publishAsOwner("NOSUCHSET", PUBLISH_REASON, null, TestOwners.OWNER))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "work_rule_set", "NOSUCHSET"));
        assertThatThrownBy(() -> publish.publishAsOwner("NOSUCHSET", PUBLISH_REASON, 0L, TestOwners.OWNER))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "work_rule_set", "NOSUCHSET"));

        // Cross-set override cycle detection: ruleA in setA, ruleB in setB overrides ruleA, then ruleA tries to override ruleB
        DraftItemView ruleA = s.stageDraft(setA, addInput("Rule A", "Body A", 10));
        publish.publishAsOwner(setA, PUBLISH_REASON, null, TestOwners.OWNER);
        DraftItemView ruleB = s.stageDraft(setB,
                new DraftInput(null, WorkRuleDraftAction.ADD, "MUST", List.of("GENERAL"), "ALL", "PROCESS",
                        null, null, ruleA.ruleId(), 10, "Rule B", "Body B"));
        publish.publishAsOwner(setB, PUBLISH_REASON, null, TestOwners.OWNER);
        // Reordering published sets bumps head
        assertThat(sets.reorderLinkedSets(s.projectId(), List.of(setA, setB),
                LinkedSetOrder.shown(s.bean(WorkRuleReadService.class), s.projectId()), TestOwners.OWNER)).isPresent();

        s.stageDraft(setA,
                new DraftInput(ruleA.ruleId(), WorkRuleDraftAction.CHANGE, "MUST", List.of("GENERAL"), "ALL", "PROCESS",
                        null, null, ruleB.ruleId(), 10, "Rule A cycle", "Body A"));
        assertThatThrownBy(() -> publish.publishAsOwner(setA, "attempt override cycle", null, TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.WORK_RULE_OVERRIDE_INVALID));
        s.discardDraft(setA, ruleA.ruleId());

        // sameCanonicalContent field-by-field change detection: change level, role, kindCode, sortOrder, phases, body
        DraftItemView base = s.stageDraft(s.code(),
                new DraftInput(null, WorkRuleDraftAction.ADD, "MUST", List.of("GENERAL"), "ALL", "PROCESS",
                        null, null, null, 10, "Base Title", "Base Body"));
        publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER);
        List<DraftInput> singleFieldMutations = List.of(
                new DraftInput(base.ruleId(), WorkRuleDraftAction.CHANGE, "SHOULD", List.of("GENERAL"), "ALL", "PROCESS",
                        null, null, null, 10, "Base Title", "Base Body"),
                new DraftInput(base.ruleId(), WorkRuleDraftAction.CHANGE, "SHOULD", List.of("GENERAL"), "AUTHOR", "PROCESS",
                        null, null, null, 10, "Base Title", "Base Body"),
                new DraftInput(base.ruleId(), WorkRuleDraftAction.CHANGE, "SHOULD", List.of("GENERAL"), "AUTHOR", "QUALITY",
                        null, null, null, 10, "Base Title", "Base Body"),
                new DraftInput(base.ruleId(), WorkRuleDraftAction.CHANGE, "SHOULD", List.of("GENERAL"), "AUTHOR", "QUALITY",
                        null, null, null, 20, "Base Title", "Base Body"),
                new DraftInput(base.ruleId(), WorkRuleDraftAction.CHANGE, "SHOULD", List.of("GENERAL", "BEFORE_COMPLETE"),
                        "AUTHOR", "QUALITY", null, null, null, 20, "Base Title", "Base Body"),
                new DraftInput(base.ruleId(), WorkRuleDraftAction.CHANGE, "SHOULD", List.of("GENERAL", "BEFORE_COMPLETE"),
                        "AUTHOR", "QUALITY", null, null, null, 20, "Base Title", "Updated Body"));
        long expectedVer = 1L;
        for (DraftInput mutation : singleFieldMutations) {
            s.stageDraft(s.code(), mutation);
            PublishResult pub = publish.publishAsOwner(s.code(), "verify single field version bump", null,
                    TestOwners.OWNER);
            expectedVer++;
            long targetVer = expectedVer;
            assertThat(pub.newVersions()).singleElement().satisfies(v -> assertThat(v.verNo()).isEqualTo(targetVer));
        }

        // previewAllProjectsToggle & setAllProjects boundaries (unknown, PROJECT, retired, idempotent no-op, 64 KiB limit)
        assertThatThrownBy(() -> sets.previewAllProjectsToggle("NOSUCHSET", true))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "work_rule_set", "NOSUCHSET"));
        assertThatThrownBy(() -> sets.previewAllProjectsToggle(s.code(), true))
                .satisfies(refusal("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, s.code()));
        assertThatThrownBy(() -> sets.previewAllProjectsToggle(setRet, true))
                .satisfies(refusal("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, setRet));
        assertThatThrownBy(() -> sets.setAllProjects("NOSUCHSET", true, PUBLISH_REASON, TestOwners.OWNER))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "work_rule_set", "NOSUCHSET"));
        assertThatThrownBy(() -> sets.setAllProjects(s.code(), true, PUBLISH_REASON, TestOwners.OWNER))
                .satisfies(refusal("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, s.code()));
        assertThatThrownBy(() -> sets.setAllProjects(setRet, true, PUBLISH_REASON, TestOwners.OWNER))
                .satisfies(refusal("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, setRet));
        // Already false -> no-op returns empty
        AtomicInteger spentOnNothing = new AtomicInteger();
        assertThat(sets.setAllProjects(setA, false, PUBLISH_REASON, null, TestOwners.OWNER,
                spentOnNothing::incrementAndGet)).isEmpty();
        assertThat(spentOnNothing).as("a request that changes nothing keeps the re-authentication").hasValue(0);

        // 64 KiB canonical byte limit across two shared sets -> previewAllProjectsToggle and setAllProjects/linkSharedSet refuse RULES_LIMIT
        String big1 = "BG1" + s.code();
        String big2 = "BG2" + s.code();
        sets.addSharedSet(big1, "Big Global 1", TestOwners.OWNER);
        sets.addSharedSet(big2, "Big Global 2", TestOwners.OWNER);
        String chunk = "z".repeat(3800);
        for (int i = 0; i < 10; i++) {
            s.stageDraft(big1, addInput("Big1-" + i, chunk, i * 10));
            s.stageDraft(big2, addInput("Big2-" + i, chunk, i * 10));
        }
        publish.publishAsOwner(big1, PUBLISH_REASON, null, TestOwners.OWNER);
        publish.publishAsOwner(big2, PUBLISH_REASON, null, TestOwners.OWNER);

        // Make big1 global (~39 KiB, fits cleanly)
        sets.setAllProjects(big1, true, "enable first large global set", TestOwners.OWNER);
        try {
            // Staging >64 KiB directly inside global set big1 triggers globalLimitExceeded during planPublish / publishAsOwner
            for (int i = 10; i < 20; i++) {
                s.stageDraft(big1, addInput("Big1Extra-" + i, chunk, i * 10));
            }
            assertThat(publish.previewPublish(big1).limitExceeded()).isTrue();
            assertThat(publish.previewPublish(big1).exceededProjects()).contains("ALL_PROJECTS");
            assertThatThrownBy(() -> publish.publishAsOwner(big1, "exceed global set bytes on publish", null,
                    TestOwners.OWNER))
                    .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.code()).isEqualTo(ConflictCode.RULES_LIMIT));
            for (DraftItemView d : s.bean(WorkRuleReadService.class).draftsOfSet(big1)) {
                s.discardDraft(big1, d.ruleId());
            }

            // Preview making big2 global too (~78 KiB > 65,536) -> limitExceeded with ALL_PROJECTS
            TogglePreview overPreview = sets.previewAllProjectsToggle(big2, true);
            assertThat(overPreview.limitExceeded()).isTrue();
            assertThat(overPreview.exceededProjects()).contains("ALL_PROJECTS");
            WorkRuleReadRepository rows = s.bean(WorkRuleReadRepository.class);
            int rulesNow = rows.compositionOf(s.projectId(), rows.findHead(s.projectId()).orElseThrow().revNo()).stream()
                    .mapToInt(set -> rows.rulesOfSetRev(set.setCode(), set.setRevNo()).size()).sum();
            assertThat(overPreview.projects()).filteredOn(project -> project.projectId().equals(s.projectId()))
                    .singleElement().extracting(ProjectLimitStatus::totalRules)
                    .as("the rules, not the sets, of the project with the ten rules of the second set").isEqualTo(rulesNow + 10);
            assertThat(overPreview.maxObservedBytes()).isEqualTo(overPreview.projects().stream()
                    .mapToInt(ProjectLimitStatus::canonicalBytes).max().orElseThrow());
            AtomicInteger spent = new AtomicInteger();
            assertThatThrownBy(() -> sets.setAllProjects(big2, true, "exceed global canonical limit", null, TestOwners.OWNER,
                    spent::incrementAndGet))
                    .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.code()).isEqualTo(ConflictCode.RULES_LIMIT));
            assertThat(spent).as("a refused change keeps the re-authentication").hasValue(0);

            // Linking big2 directly to project (while big1 is already global) exceeds 64 KiB composition limit -> RULES_LIMIT
            assertThatThrownBy(() -> sets.linkSharedSet(s.projectId(), big2, 50, TestOwners.OWNER))
                    .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.code()).isEqualTo(ConflictCode.RULES_LIMIT));
        } finally {
            // Clean up global set big1 so other tests in shared context are unaffected
            sets.setAllProjects(big1, false, "disable global set after limit test", TestOwners.OWNER);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8880")
    @Test
    @DisplayName("Delegated rule write operations validate inputs, optional field clearing, global proposals, rejects, and self-authored pre-check")
    void delegatedOperationsBoundaryPaths(Scenario s) {
        GrantService grants = s.bean(GrantService.class);
        WorkRuleWriteService writes = s.bean(WorkRuleWriteService.class);
        WorkRuleDraftService drafts = s.bean(WorkRuleDraftService.class);
        WorkRuleSetService sets = s.bean(WorkRuleSetService.class);
        WorkRulePublishService publish = s.bean(WorkRulePublishService.class);
        WorkRuleReadService read = s.bean(WorkRuleReadService.class);
        AdrService adrs = s.bean(AdrService.class);

        grants.grant(new GrantCommand(PROPOSER, s.projectId(), List.of("rule_propose", "adr_create"), null, null),
                TestOwners.OWNER);
        grants.grant(new GrantCommand(PUBLISHER, s.projectId(), List.of("rule_publish", "rule_propose"), null, null),
                TestOwners.OWNER);

        // RulesAckOperation boundaries: null rev, negative rev, rev 0 with non-null sha, rev 0 with blank sha
        assertThatThrownBy(() -> writes.ack(PROPOSER, new RulesAckCommand(Scenario.uuid(), s.projectId(), null, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));
        assertThatThrownBy(() -> writes.ack(PROPOSER, new RulesAckCommand(Scenario.uuid(), s.projectId(), -1L, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.OUT_OF_RANGE));
        assertThatThrownBy(() -> writes.ack(PROPOSER,
                new RulesAckCommand(Scenario.uuid(), s.projectId(), 0L, "deadbeef")))
                .isInstanceOfSatisfying(ConflictException.class, e -> {
                    assertThat(e.code()).isEqualTo(ConflictCode.RULES_REV_MISMATCH);
                    assertThat(e.details()).doesNotContainKey("rules_sha256");
                });
        RulesAckResult ack0 = writes.ack(PROPOSER, new RulesAckCommand(Scenario.uuid(), s.projectId(), 0L, "   "));
        assertThat(ack0.ackedRev()).isZero();

        // RulesPublishOperation boundaries: null/negative expectedDraftRev
        assertThatThrownBy(() -> writes.publish(PUBLISHER,
                new RulesPublishCommand(Scenario.uuid(), s.projectId(), null, PUBLISH_REASON)))
                .satisfies(refusal("expected_draft_rev", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> writes.publish(PUBLISHER,
                new RulesPublishCommand(Scenario.uuid(), s.projectId(), -1L, PUBLISH_REASON)))
                .satisfies(refusal("expected_draft_rev", ValidationReason.REQUIRED));

        // RuleProposeOperation boundaries: ADD with targetRuleId, unknown set, nonexistent overridesRuleId, null phase element
        assertThatThrownBy(() -> writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                s.code(), "ADD", s.code() + "-R-0001", "T", "B", "MUST", List.of("GENERAL"), "ALL", "PROCESS",
                null, null, null, Scenario.REASON)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR));
        assertThatThrownBy(() -> writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                "NOSUCHSET", "ADD", null, "T", "B", "MUST", List.of("GENERAL"), "ALL", "PROCESS",
                null, null, null, Scenario.REASON)))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "work_rule_set", "NOSUCHSET"));
        assertThatThrownBy(() -> writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                s.code(), "ADD", null, "T", "B", "MUST", List.of("GENERAL"), "ALL", "PROCESS",
                null, null, s.code() + "-R-9999", Scenario.REASON)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.WORK_RULE_OVERRIDE_INVALID));
        assertThatThrownBy(() -> writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                s.code(), "ADD", null, "T", "B", "MUST", Arrays.asList("GENERAL", null), "ALL", "PROCESS",
                null, null, null, Scenario.REASON)))
                .satisfies(refusal("phases[1]", ValidationReason.UNKNOWN_VALUE, "null"));

        // Publish a shared global set + project rules + ADR to test CHANGE proposal field set/clear/keep and global set proposal
        String globalSet = "GLB" + s.code();
        sets.addSharedSet(globalSet, "Global Set", TestOwners.OWNER);
        DraftItemView globalRule = s.stageDraft(globalSet, addInput("Global Rule", "Global Body", 10));
        publish.publishAsOwner(globalSet, PUBLISH_REASON, null, TestOwners.OWNER);
        sets.setAllProjects(globalSet, true, "enable global set for proposal test", TestOwners.OWNER);
        try {
            // Proposing on a global all_projects set is applicable to any project
            RuleProposeResult globalProp = writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                    globalSet, "ADD", null, "Global proposal", "Body", "SHOULD", List.of("GENERAL"), "ALL", "PROCESS",
                    null, null, null, Scenario.REASON));
            assertThat(globalProp.setCode()).isEqualTo(globalSet);

            AdrResult adr = adrs.save(PROPOSER, new AdrSaveCommand(Scenario.uuid(), null, 0L, s.projectId(),
                    "Project ADR", "ctx", "dec", null, null, null, null, null, List.of(), null, List.of(), Scenario.REASON));
            DraftItemView projRule = s.stageDraft(s.code(),
                    new DraftInput(null, WorkRuleDraftAction.ADD, "MUST", List.of("GENERAL"), "ALL", "PROCESS",
                            adr.id(), "Initial quote", globalRule.ruleId(), 10, "Proj Rule", "Proj Body"));
            DraftItemView plainRule = s.stageDraft(s.code(), addInput("Plain Rule", "Plain Body", 20));
            publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER);

            // CHANGE targeting rule in wrong set -> WORK_RULE_WRONG_SET
            assertThatThrownBy(() -> writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                    s.code(), "CHANGE", globalRule.ruleId(), "Wrong set", null, null, null, null, null, null, null, null,
                    Scenario.REASON)))
                    .isInstanceOfSatisfying(ValidationException.class,
                            e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.WORK_RULE_WRONG_SET));

            // CHANGE proposal clearing adrRef/sourceQuote/overridesRuleId with blanks, and setting explicit values
            RuleProposeResult clearProp = writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                    s.code(), "CHANGE", projRule.ruleId(), "Cleared title", "Cleared body", "SHOULD",
                    List.of("BEFORE_COMPLETE"), "AUTHOR", "QUALITY", "   ", "   ", "   ", Scenario.REASON));
            assertThat(read.proposalsOfSet(s.code(), WorkRuleProposalState.PENDING))
                    .anySatisfy(p -> {
                        assertThat(p.proposalId()).isEqualTo(clearProp.proposalId());
                        assertThat(p.adrRef()).isNull();
                        assertThat(p.sourceQuote()).isNull();
                        assertThat(p.overridesRuleId()).isNull();
                    });

            // CHANGE proposal setting valid adrRef, sourceQuote, and rejecting self-override or missing override
            writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(), s.code(), "CHANGE",
                    plainRule.ruleId(), null, null, null, null, null, null, adr.id(), "New quote", globalRule.ruleId(),
                    Scenario.REASON));
            assertThatThrownBy(() -> writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                    s.code(), "CHANGE", plainRule.ruleId(), null, null, null, null, null, null, null, null,
                    plainRule.ruleId(), Scenario.REASON)))
                    .isInstanceOfSatisfying(ValidationException.class,
                            e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.WORK_RULE_OVERRIDE_INVALID));
            assertThatThrownBy(() -> writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                    s.code(), "CHANGE", plainRule.ruleId(), null, null, null, null, null, null, null, null,
                    s.code() + "-R-9999", Scenario.REASON)))
                    .isInstanceOfSatisfying(ValidationException.class,
                            e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.WORK_RULE_OVERRIDE_INVALID));

            // RuleDecideOperation boundaries: invalid decision, null/negative expectedVersion, stale version, REJECT,
            // owner-only external override on target rule -> SESSION_NOT_GRANTED
            assertThatThrownBy(() -> writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                    clearProp.proposalId(), null, Scenario.REASON, 0L)))
                    .satisfies(refusal("decision", ValidationReason.UNKNOWN_VALUE, "null"));
            assertThatThrownBy(() -> writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                    clearProp.proposalId(), "MAYBE", Scenario.REASON, 0L)))
                    .satisfies(refusal("decision", ValidationReason.UNKNOWN_VALUE, "MAYBE"));
            assertThatThrownBy(() -> writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                    clearProp.proposalId(), "ACCEPT", Scenario.REASON, null)))
                    .satisfies(refusal("expected_version", ValidationReason.REQUIRED));
            assertThatThrownBy(() -> writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                    clearProp.proposalId(), "ACCEPT", Scenario.REASON, -1L)))
                    .satisfies(refusal("expected_version", ValidationReason.REQUIRED));
            assertThatThrownBy(() -> writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                    clearProp.proposalId(), "ACCEPT", Scenario.REASON, 99L)))
                    .isInstanceOfSatisfying(ConflictException.class,
                            e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));
            // projRule currently overrides external globalRule -> delegated decide must refuse SESSION_NOT_GRANTED
            assertThatThrownBy(() -> writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                    clearProp.proposalId(), "ACCEPT", Scenario.REASON, 0L)))
                    .isInstanceOfSatisfying(TrustException.class,
                            e -> assertThat(e.code()).isEqualTo(TrustCode.SESSION_NOT_GRANTED));

            // Delegated REJECT on a plain proposal succeeds, and re-deciding decided proposal with current version -> VERSION_CONFLICT
            RuleProposeResult rejectable = writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                    s.code(), "ADD", null, "Rejectable", "Body", "SHOULD", List.of("GENERAL"), "ALL", "PROCESS",
                    null, null, null, Scenario.REASON));
            RuleDecideResult rejected = writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                    rejectable.proposalId(), "REJECT", "Not aligned with project architecture", 0L));
            assertThat(rejected.state()).isEqualTo("REJECTED");
            assertThatThrownBy(() -> writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                    rejectable.proposalId(), "ACCEPT", "Retry after reject", 1L)))
                    .isInstanceOfSatisfying(ConflictException.class,
                            e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));

            // Delegated REJECT on CHANGE proposal + ACCEPT refused while another agent's draft (originAuthor != null) is staged
            RuleProposeResult plainChange1 = writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                    s.code(), "CHANGE", plainRule.ruleId(), "Plain v2a", "Body v2a", null, null, null, null, null,
                    null, null, Scenario.REASON));
            RuleProposeResult plainChange2 = writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                    s.code(), "CHANGE", plainRule.ruleId(), "Plain v2b", "Body v2b", null, null, null, null, null,
                    null, null, Scenario.REASON));
            RuleProposeResult plainChange3 = writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                    s.code(), "CHANGE", plainRule.ruleId(), "Plain v2c", "Body v2c", null, null, null, null, null,
                    null, null, Scenario.REASON));
            assertThat(writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                    plainChange1.proposalId(), "REJECT", "Reject first change proposal", 0L)).state())
                    .isEqualTo("REJECTED");
            assertThat(writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                    plainChange2.proposalId(), "ACCEPT", "Accept second change proposal", 0L)).state())
                    .isEqualTo("ACCEPTED");
            assertThatThrownBy(() -> writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                    plainChange3.proposalId(), "ACCEPT", "Accept over an agent-origin draft", 0L)))
                    .satisfies(failedWith(ConflictCode.DRAFT_EXISTS, plainRule.ruleId()));
            assertThat(read.draftsOfSet(s.code())).extracting(DraftItemView::title).containsExactly("Plain v2b");
            s.discardDraft(s.code(), plainRule.ruleId());
            assertThat(writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                    plainChange3.proposalId(), "ACCEPT", "Accept once the draft is discarded", 0L)).state())
                    .isEqualTo("ACCEPTED");
            s.discardDraft(s.code(), plainRule.ruleId());

            // ADD proposal with same-set overridesRuleId passes RuleDecideOperation external-override check (rejected cleanly)
            RuleProposeResult sameSetOvr = writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                    s.code(), "ADD", null, "Same-set ovr", "Body", "SHOULD", List.of("GENERAL"), "ALL", "PROCESS",
                    null, null, plainRule.ruleId(), Scenario.REASON));
            assertThat(writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                    sameSetOvr.proposalId(), "REJECT", "Same-set override rejected by reviewer", 0L)).state())
                    .isEqualTo("REJECTED");

            // Self-authored draft in project set -> RulesPublishOperation lockless pre-check refuses SAME_SESSION
            RuleProposeResult pubOwnProp = writes.propose(PUBLISHER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                    s.code(), "ADD", null, "Publisher own draft", "Body", "SHOULD", List.of("GENERAL"), "ALL", "PROCESS",
                    null, null, null, Scenario.REASON));
            long draftRevWithSelf = drafts.decideProposalAsOwner(s.code(), pubOwnProp.proposalId(), true, null, 0L,
                    s.shownDraftRev(s.code()), TestOwners.OWNER);
            assertThatThrownBy(() -> writes.publish(PUBLISHER, new RulesPublishCommand(Scenario.uuid(), s.projectId(),
                    draftRevWithSelf, "publisher trying to publish own draft")))
                    .isInstanceOfSatisfying(TransitionException.class,
                            e -> assertThat(e.code()).isEqualTo(TransitionCode.SAME_SESSION));
            // Also verify WorkRulePublishService.publishDelegatedProjectSet enforces SAME_SESSION directly under lock
            assertThatThrownBy(() -> publish.publishDelegatedProjectSet(s.projectId(), s.code(), draftRevWithSelf,
                    PUBLISH_REASON, PUBLISHER, (_, _) -> {
                    }))
                    .isInstanceOfSatisfying(TransitionException.class,
                            e -> assertThat(e.code()).isEqualTo(TransitionCode.SAME_SESSION));

            // Direct publishDelegatedProjectSet boundaries: non-PROJECT set -> SESSION_NOT_GRANTED; NO_CHANGE
            long globalDraftRev = read.findSet(globalSet).draftRev();
            assertThatThrownBy(() -> publish.publishDelegatedProjectSet(s.projectId(), globalSet, globalDraftRev,
                    PUBLISH_REASON, PUBLISHER, (_, _) -> {
                    }))
                    .isInstanceOfSatisfying(TrustException.class,
                            e -> assertThat(e.code()).isEqualTo(TrustCode.SESSION_NOT_GRANTED));
            // Delete self-authored draft -> no drafts left -> NO_CHANGE
            s.discardDraft(s.code(), read.draftsOfSet(s.code()).getFirst().ruleId());
            long cleanDraftRev = read.findProjectSet(s.projectId()).draftRev();
            assertThatThrownBy(() -> publish.publishDelegatedProjectSet(s.projectId(), s.code(), cleanDraftRev,
                    PUBLISH_REASON, PUBLISHER, (_, _) -> {
                    }))
                    .isInstanceOfSatisfying(TransitionException.class,
                            e -> assertThat(e.code()).isEqualTo(TransitionCode.NO_CHANGE));
        } finally {
            // Clean up global set
            sets.setAllProjects(globalSet, false, "disable global set after delegated test", TestOwners.OWNER);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10329")
    @Test
    @DisplayName("the switch for all projects of a page is refused when the set was changed after the page was opened, also when it is switched as before again, and the re-authentication is not spent")
    void theSwitchOfAnOutdatedPageIsRefused(Scenario s) {
        WorkRuleSetService sets = s.bean(WorkRuleSetService.class);
        WorkRuleReadService read = s.bean(WorkRuleReadService.class);
        String code = "OUT" + s.code();
        sets.addSharedSet(code, "Outdated page", TestOwners.OWNER);
        long opened = read.findSet(code).version();
        sets.setAllProjects(code, true, "switched on by somebody else", TestOwners.OWNER);
        sets.setAllProjects(code, false, "and switched off again", TestOwners.OWNER);
        AtomicInteger spent = new AtomicInteger();

        assertThatThrownBy(() -> sets.setAllProjects(code, true, PUBLISH_REASON, opened, TestOwners.OWNER, spent::incrementAndGet))
                .satisfies(failedWith(ConflictCode.CHANGED_SINCE_READ, "work_rule_set", code));

        assertThat(spent).hasValue(0);
        assertThat(read.findSet(code).allProjects()).isFalse();
        sets.setAllProjects(code, true, PUBLISH_REASON, read.findSet(code).version(), TestOwners.OWNER, spent::incrementAndGet);
        try {
            assertThat(spent).hasValue(1);
            assertThat(read.findSet(code).allProjects()).isTrue();
        } finally {
            sets.setAllProjects(code, false, "disable the set after the test", TestOwners.OWNER);
        }
    }
}
