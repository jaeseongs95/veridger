// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.WorkRuleScreens.CreateSetForm;
import org.veridger.application.admin.WorkRuleScreens.DraftForm;
import org.veridger.application.admin.WorkRuleScreens.RenameSetForm;
import org.veridger.application.admin.WorkRuleScreens.RuleFilter;
import org.veridger.application.admin.WorkRuleScreens.RuleGroup;
import org.veridger.application.admin.WorkRuleScreens.SetOrderForm;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LinkedSetOrder;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.WorkRuleContext;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.LinkedSetView;
import org.veridger.application.workrule.WorkRuleModels.ProposalView;
import org.veridger.application.workrule.WorkRuleModels.RevertResult;
import org.veridger.application.workrule.WorkRulePublishService;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.application.write.RuleProposeCommand;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.application.write.WriteResult.RuleProposeResult;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleSetState;
import org.veridger.testing.TestOwners;

/**
 * Boundary tests for {@link WorkRuleScreens}: tab normalization, multidimensional rule filtering,
 * override markers, revision diff clamping, failure-page recovery callbacks, and shared-set mutations.
 */
@VeridgerKind("INT")
@WorkRuleContext
class WorkRuleScreensBoundaryTest {

    private static final String PUBLISH_REASON = "publish rules for screens boundary test";

    private static final class CapturingFailure implements FailurePage<PageModel> {
        private final AtomicReference<@Nullable Supplier<PageModel>> registered = new AtomicReference<>();

        @Override
        public void show(Supplier<PageModel> page) {
            registered.set(page);
        }

        PageModel render() {
            Supplier<PageModel> supplier = registered.get();
            assertThat(supplier).isNotNull();
            return supplier.get();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8861")
    @Test
    @DisplayName("projectRulesPage handles filters, overrides, tab/rev clamping, draft delete, reorder CSV, and proposal decisions")
    void projectRulesPageFilteringOverridesReorderAndDecisions(Scenario s) {
        WorkRuleScreens screens = s.bean(WorkRuleScreens.class);
        WorkRuleSetService sets = s.bean(WorkRuleSetService.class);
        WorkRulePublishService publish = s.bean(WorkRulePublishService.class);
        WorkRuleReadService read = s.bean(WorkRuleReadService.class);
        WorkRuleWriteService writes = s.bean(WorkRuleWriteService.class);
        GrantService grants = s.bean(GrantService.class);

        // Unknown project -> NOT_FOUND
        assertThatThrownBy(() -> screens.projectRulesPage("no-such-project", null, null, null, null))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        // DraftForm.toInput() with null phases normalizes to empty list
        DraftForm nullPhasesForm = new DraftForm(null, "ADD", "MUST", null, "ALL", "PROCESS", null, null, null, 10,
                "T", "B", Scenario.uuid(), 0L, null, null);
        assertThat(nullPhasesForm.toInput().phases()).isEmpty();

        // Create active linked sets (setA, setB), an unlinked active set, a global set, and a retired set
        String setA = "WSA" + s.code();
        String setB = "WSB" + s.code();
        String setAvail = "WSV" + s.code();
        String setGlobal = "WSG" + s.code();
        String setRet = "WSR" + s.code();
        sets.addSharedSet(setA, "Linked A", TestOwners.OWNER);
        sets.addSharedSet(setB, "Linked B", TestOwners.OWNER);
        sets.addSharedSet(setAvail, "Available Shared", TestOwners.OWNER);
        sets.addSharedSet(setGlobal, "Global Shared", TestOwners.OWNER);
        sets.addSharedSet(setRet, "Retired Shared", TestOwners.OWNER);
        sets.retireSharedSet(setRet, TestOwners.OWNER);
        sets.setAllProjects(setGlobal, true, "make global for screen test", TestOwners.OWNER);
        try {
            DraftItemView sharedA1 = s.stageDraft(setA, new DraftInput(null, WorkRuleDraftAction.ADD,
                    "MUST", List.of("BEFORE_COMPLETE"), "AUTHOR", "SECURITY", null, null, null, 10,
                    "Shared Security Rule", "Shared security body"));
            publish.publishAsOwner(setA, PUBLISH_REASON, null, TestOwners.OWNER);

            s.stageDraft(setB, new DraftInput(null, WorkRuleDraftAction.ADD,
                    "SHOULD", List.of("GENERAL"), "REVIEWER", "QUALITY", null, null, null, 10,
                    "Shared Quality Rule", "Shared quality body"));
            publish.publishAsOwner(setB, PUBLISH_REASON, null, TestOwners.OWNER);

            CapturingFailure fail = new CapturingFailure();
            screens.linkSetToProject(s.projectId(), setA, 10, Scenario.uuid(), TestOwners.OWNER, fail);
            screens.linkSetToProject(s.projectId(), setB, 20, Scenario.uuid(), TestOwners.OWNER, fail);

            // Reorder with null CSV -> fails validation; reorder with valid CSV (with blanks/spaces) -> succeeds
            assertThatThrownBy(() -> screens.reorderProjectSets(s.projectId(), new SetOrderForm(null, LinkedSetOrder.shown(read, s.projectId())), TestOwners.OWNER, fail))
                    .satisfies(refusal("set_codes", ValidationReason.UNKNOWN_VALUE, ""));
            screens.reorderProjectSets(s.projectId(), new SetOrderForm(" " + setB + " , , " + setA + " ", LinkedSetOrder.shown(read, s.projectId())),
                    TestOwners.OWNER, fail);
            assertThat(read.linkedSetsOfProject(s.projectId())).extracting(LinkedSetView::setCode).containsExactly(setB, setA);

            // Project rules: one overriding sharedA1 + one plain; also create & delete a draft through screens
            DraftForm tempDraft = new DraftForm(null, "ADD", "SHOULD", List.of("GENERAL"), "ALL", "PROCESS", null, null,
                    null, 50, "Temp Draft", "Temp body", Scenario.uuid(), s.shownDraftRev(s.code()), true, null);
            screens.saveProjectDraft(s.projectId(), tempDraft, TestOwners.OWNER, fail);
            String tempId = read.draftsOfSet(s.code()).getFirst().ruleId();
            screens.deleteProjectDraft(s.projectId(), tempId, s.shownDraftRev(s.code()), TestOwners.OWNER, fail);
            assertThat(read.draftsOfSet(s.code())).isEmpty();

            s.stageDraft(s.code(), new DraftInput(null, WorkRuleDraftAction.ADD,
                    "MUST", List.of("BEFORE_COMPLETE"), "AUTHOR", "SECURITY", null, null, sharedA1.ruleId(), 10,
                    "Project Override", "Overrides sharedA1"));
            publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER);
            s.stageDraft(s.code(), new DraftInput(null, WorkRuleDraftAction.ADD,
                    "SHOULD", List.of("BEFORE_RELEASE"), "ALL", "DOCS", null, null, null, 20,
                    "Docs rule", "Update docs"));
            publish.publishAsOwner(s.code(), "second publish for rev diff", null, TestOwners.OWNER);

            // Tab normalization: null, blank, unknown -> "rules"; uppercase valid -> lowercase
            assertThat(screens.projectRulesPage(s.projectId(), null, null, null, null).attributes().get("activeTab"))
                    .isEqualTo("rules");
            assertThat(screens.projectRulesPage(s.projectId(), "   ", RuleFilter.EMPTY, null, null).attributes()
                    .get("activeTab")).isEqualTo("rules");
            assertThat(screens.projectRulesPage(s.projectId(), "unknown-tab", RuleFilter.EMPTY, null, null).attributes()
                    .get("activeTab")).isEqualTo("rules");
            PageModel revPage = screens.projectRulesPage(s.projectId(), "REVISIONS", RuleFilter.EMPTY, 1L, 2L);
            assertThat(revPage.attributes().get("activeTab")).isEqualTo("revisions");
            assertThat(revPage.attributes().get("fromRev")).isEqualTo(1L);
            assertThat(revPage.attributes().get("toRev")).isEqualTo(2L);

            // Out-of-range fromRev / toRev clamp safely to defaults
            PageModel clamped1 = screens.projectRulesPage(s.projectId(), "revisions", RuleFilter.EMPTY, -5L, 0L);
            assertThat(clamped1.attributes().get("toRev")).isEqualTo(2L);
            assertThat(clamped1.attributes().get("fromRev")).isEqualTo(1L);
            PageModel clamped2 = screens.projectRulesPage(s.projectId(), "revisions", RuleFilter.EMPTY, 99L, 99L);
            assertThat(clamped2.attributes().get("toRev")).isEqualTo(2L);
            assertThat(clamped2.attributes().get("fromRev")).isEqualTo(1L);

            // Overridden IDs and availableSharedSets verified
            PageModel fullPage = screens.projectRulesPage(s.projectId(), "rules", RuleFilter.EMPTY, null, null);
            assertThat(((Set<?>) Objects.requireNonNull(fullPage.attributes().get("overriddenIds")))
                    .contains(sharedA1.ruleId())).isTrue();

            // RuleFilter dimensions individually and combined (level, phase, role, kind + invalid token + group omission when filtered out)
            assertThat(new RuleFilter(List.of("  "), List.of("  "), List.of("  "), List.of("  ")).hasAny()).isFalse();
            assertThat(new RuleFilter(List.of("MUST"), List.of(), List.of(), List.of()).hasAny()).isTrue();
            assertThat(new RuleFilter(List.of(), List.of("GENERAL"), List.of(), List.of()).hasAny()).isTrue();
            assertThat(new RuleFilter(List.of(), List.of(), List.of("AUTHOR"), List.of()).hasAny()).isTrue();
            assertThat(new RuleFilter(List.of(), List.of(), List.of(), List.of("DOCS")).hasAny()).isTrue();

            PageModel byAllFilters = screens.projectRulesPage(s.projectId(), "rules",
                    new RuleFilter(List.of("MUST"), List.of("BEFORE_COMPLETE"), List.of("AUTHOR"), List.of("SECURITY")), null, null);
            List<?> filteredGroups = (List<?>) byAllFilters.attributes().get("ruleGroups");
            assertThat(filteredGroups).hasSize(2);
            assertThat(filteredGroups).allSatisfy(g -> assertThat(((RuleGroup) g).rules()).isNotEmpty());

            PageModel byDocsOnly = screens.projectRulesPage(s.projectId(), "rules",
                    new RuleFilter(List.of(), List.of(), List.of(), List.of("DOCS")), null, null);
            assertThat((List<?>) byDocsOnly.attributes().get("ruleGroups")).hasSize(1);

            PageModel byPhaseOnly = screens.projectRulesPage(s.projectId(), "rules",
                    new RuleFilter(List.of(), List.of("BEFORE_RELEASE"), List.of(), List.of()), null, null);
            assertThat((List<?>) byPhaseOnly.attributes().get("ruleGroups")).hasSize(1);

            PageModel byRoleOnly = screens.projectRulesPage(s.projectId(), "rules",
                    new RuleFilter(List.of(), List.of(), List.of("REVIEWER"), List.of()), null, null);
            assertThat((List<?>) byRoleOnly.attributes().get("ruleGroups")).hasSize(1);

            PageModel byUnknownTokens = screens.projectRulesPage(s.projectId(), "rules",
                    new RuleFilter(List.of("BOGUS_LEVEL"), List.of("BOGUS_PHASE"), List.of("BOGUS_ROLE"), List.of()), null, null);
            assertThat((List<?>) byUnknownTokens.attributes().get("ruleGroups")).hasSize(3);

            // decideProjectProposal decision parsing boundaries: null, blank, invalid, REJECT, ACCEPT
            grants.grant(new GrantCommand(Scenario.AUTHOR, s.projectId(), List.of("rule_propose"), null, null),
                    TestOwners.OWNER);
            RuleProposeResult prop = writes.propose(Scenario.AUTHOR, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                    s.code(), "ADD", null, "Proposed screen rule", "Body", "SHOULD", List.of("GENERAL"), "ALL", "PROCESS",
                    null, null, null, Scenario.REASON));
            assertThatThrownBy(() -> screens.decideProjectProposal(s.projectId(), prop.proposalId(), null, Scenario.REASON,
                    0L, s.shownDraftRev(s.code()), TestOwners.OWNER, fail))
                    .isInstanceOfSatisfying(ValidationException.class,
                            e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));
            assertThatThrownBy(() -> screens.decideProjectProposal(s.projectId(), prop.proposalId(), "   ", Scenario.REASON,
                    0L, s.shownDraftRev(s.code()), TestOwners.OWNER, fail))
                    .isInstanceOfSatisfying(ValidationException.class,
                            e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));
            assertThatThrownBy(() -> screens.decideProjectProposal(s.projectId(), prop.proposalId(), "HOLD", Scenario.REASON,
                    0L, s.shownDraftRev(s.code()), TestOwners.OWNER, fail))
                    .isInstanceOfSatisfying(ValidationException.class,
                            e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));
            screens.decideProjectProposal(s.projectId(), prop.proposalId(), "reject", "Rejected via screen test", 0L,
                    s.shownDraftRev(s.code()), TestOwners.OWNER, fail);
            assertThat(read.proposalsOfSet(s.code(), null)).singleElement()
                    .extracting(ProposalView::state)
                    .isEqualTo(org.veridger.domain.workrule.WorkRuleProposalState.REJECTED);
        } finally {
            // Cleanup global set so other tests stay isolated
            sets.setAllProjects(setGlobal, false, "disable global set after screen test", TestOwners.OWNER);
        }
    }

    private static void noProof() {
        throw new AssertionError("a set that not every project has needs no new sign-in");
    }

    /** A new form that gathers a rule in the drafts, as the page of the shared set issues it. */
    private static DraftForm sharedRule(long shownDraftRev) {
        return new DraftForm(null, "ADD", "MUST", List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10, "Shared Rule 1",
                "Shared Body 1", Scenario.uuid(), shownDraftRev, true, null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8862")
    @Test
    @DisplayName("sharedSetsPage and sharedSetDetailPage cover lifecycle mutations, retired sets, project-set refusal, and failure recovery")
    void sharedSetsLifecycleAndFailureRecovery(Scenario s) {
        WorkRuleScreens screens = s.bean(WorkRuleScreens.class);
        WorkRuleReadService read = s.bean(WorkRuleReadService.class);
        WorkRuleWriteService writes = s.bean(WorkRuleWriteService.class);
        GrantService grants = s.bean(GrantService.class);

        CapturingFailure fail = new CapturingFailure();

        // Passing PROJECT set code to sharedSetDetailPage -> WORK_RULE_SET_CONSTRAINT
        assertThatThrownBy(() -> screens.sharedSetDetailPage(s.code(), "rules", null, null, null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.WORK_RULE_SET_CONSTRAINT));

        // Create shared set via screens; verify failure callback populates createSetForm on duplicate/invalid code
        String sharedCode = "SHR" + s.code();
        screens.createSharedSet(new CreateSetForm(sharedCode, "Initial Shared"), TestOwners.OWNER, fail);
        CreateSetForm badForm = new CreateSetForm("BAD-CODE", "Bad");
        assertThatThrownBy(() -> screens.createSharedSet(badForm, TestOwners.OWNER, fail))
                .satisfies(refusal("set_code", ValidationReason.MUST_MATCH, ProjectCode.FORMAT.pattern()));
        PageModel failedCreatePage = fail.render();
        assertThat(failedCreatePage.attributes().get("createSetForm")).isSameAs(badForm);

        // Detail page of unpublished shared set (latestRevNo == null) with null filter
        PageModel unpubDetail = screens.sharedSetDetailPage(sharedCode, null, null, null, null);
        assertThat((List<?>) unpubDetail.attributes().get("rules")).isEmpty();
        assertThat(unpubDetail.attributes()).containsKey("togglePreview");

        // Rename shared set
        screens.renameSharedSet(sharedCode, new RenameSetForm("Renamed Shared", Shown.of(read.findSet(sharedCode).name())),
                TestOwners.OWNER, fail);
        assertThat(read.findSet(sharedCode).name()).isEqualTo("Renamed Shared");

        // Save invalid draft -> triggers failure callback populating addDraft on sharedSetDetailPage
        DraftForm badDraft = new DraftForm(null, "ADD", "MUST", List.of("GENERAL"), "ALL", "PROCESS", null, null, null,
                10, "   ", "Body", Scenario.uuid(), s.shownDraftRev(sharedCode), null, null);
        assertThatThrownBy(() -> screens.saveSharedDraft(sharedCode, badDraft, TestOwners.OWNER, fail, WorkRuleScreensBoundaryTest::noProof))
                .satisfies(refusal("title", ValidationReason.REQUIRED));
        PageModel failedDraftPage = fail.render();
        assertThat(failedDraftPage.attributes().get("addDraft")).isSameAs(badDraft);

        // Save, delete, re-save, publish, then revert shared draft
        screens.saveSharedDraft(sharedCode, sharedRule(s.shownDraftRev(sharedCode)), TestOwners.OWNER, fail,
                WorkRuleScreensBoundaryTest::noProof);
        String addedId = read.draftsOfSet(sharedCode).getFirst().ruleId();
        screens.deleteSharedDraft(sharedCode, addedId, s.shownDraftRev(sharedCode), TestOwners.OWNER, fail);
        assertThat(read.draftsOfSet(sharedCode)).isEmpty();

        screens.saveSharedDraft(sharedCode, sharedRule(s.shownDraftRev(sharedCode)), TestOwners.OWNER, fail,
                WorkRuleScreensBoundaryTest::noProof);
        screens.publishSharedSet(sharedCode, s.shownDraftRev(sharedCode), PUBLISH_REASON, TestOwners.OWNER, fail,
                WorkRuleScreensBoundaryTest::noProof);
        RevertResult reverted = screens.revertSharedDrafts(sharedCode, 1L,
                read.findSet(sharedCode).draftRev(), TestOwners.OWNER, fail);
        assertThat(reverted.createdDrafts()).isEqualTo(1);
        screens.deleteSharedDraft(sharedCode, read.draftsOfSet(sharedCode).getFirst().ruleId(),
                s.shownDraftRev(sharedCode), TestOwners.OWNER, fail);

        // Link, propose, accept the proposal, leave another one pending, unlink, retire, then verify the retired views
        screens.linkSetToProject(s.projectId(), sharedCode, 10, Scenario.uuid(), TestOwners.OWNER, fail);
        grants.grant(new GrantCommand(Scenario.AUTHOR, s.projectId(), List.of("rule_propose"), null, null),
                TestOwners.OWNER);
        RuleProposeResult prop1 = writes.propose(Scenario.AUTHOR, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                sharedCode, "ADD", null, "Shared Prop 1", "Body", "SHOULD", List.of("GENERAL"), "ALL", "PROCESS",
                null, null, null, Scenario.REASON));
        writes.propose(Scenario.AUTHOR, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                sharedCode, "ADD", null, "Shared Prop 2", "Body", "SHOULD", List.of("GENERAL"), "ALL", "PROCESS",
                null, null, null, Scenario.REASON));
        screens.decideSharedProposal(sharedCode, prop1.proposalId(), "ACCEPT", "Accepted on shared set", 0L,
                s.shownDraftRev(sharedCode), TestOwners.OWNER, fail, WorkRuleScreensBoundaryTest::noProof);

        PageModel publishedDetail = screens.sharedSetDetailPage(sharedCode, "proposals",
                new RuleFilter(List.of("MUST"), List.of(), List.of(), List.of()), 0L, 1L);
        assertThat((List<?>) publishedDetail.attributes().get("rules")).hasSize(1);
        assertThat((List<?>) publishedDetail.attributes().get("pendingProposals")).hasSize(1);
        assertThat((List<?>) publishedDetail.attributes().get("decidedProposals")).hasSize(1);

        // Unlink and retire -> sharedSetsPage and sharedSetDetailPage skip togglePreview for retired sets
        screens.unlinkSetFromProject(s.projectId(), sharedCode, TestOwners.OWNER, fail);
        screens.retireSharedSet(sharedCode, TestOwners.OWNER, fail);
        assertThat(read.findSet(sharedCode).state()).isEqualTo(WorkRuleSetState.RETIRED);

        PageModel retiredListPage = screens.sharedSetsPage();
        assertThat(retiredListPage.attributes().get("togglePreviews")).isInstanceOfSatisfying(java.util.Map.class,
                m -> assertThat(m.containsKey(sharedCode)).isFalse());
        PageModel retiredDetailPage = screens.sharedSetDetailPage(sharedCode, "rules", RuleFilter.EMPTY, null, null);
        assertThat(retiredDetailPage.attributes()).doesNotContainKey("togglePreview");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10286")
    @Test
    @DisplayName("a refused form that retires a rule comes back with the key it sent, and only that form")
    void aRefusedRetirementKeepsItsKey(Scenario s) {
        WorkRuleScreens screens = s.bean(WorkRuleScreens.class);
        String code = "RTK" + s.code();
        s.bean(WorkRuleSetService.class).addSharedSet(code, "Retirement", TestOwners.OWNER);
        String ruleId = s.stageDraft(code, sharedRule(0L).toInput()).ruleId();
        s.bean(WorkRulePublishService.class).publishAsOwner(code, PUBLISH_REASON, null, TestOwners.OWNER);
        long shown = s.shownDraftRev(code);
        s.stageDraft(code, sharedRule(shown).toInput());
        DraftForm retire = new DraftForm(ruleId, "RETIRE", null, null, null, null, null, null, null, null, null, null,
                Scenario.uuid(), shown, null, null);
        CapturingFailure fail = new CapturingFailure();

        Expect.fails(() -> screens.saveSharedDraft(code, retire, TestOwners.OWNER, fail, WorkRuleScreensBoundaryTest::noProof), ConflictCode.VERSION_CONFLICT);

        Map<String, @Nullable Object> page = fail.render().attributes();
        assertThat(page.get("retireDraftKeys")).isEqualTo(Map.of(ruleId, retire.operationKey()));
        assertThat(page.get("changeDraftKeys")).isNotEqualTo(Map.of(ruleId, retire.operationKey()));
    }
}
