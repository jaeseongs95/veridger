// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.workrule.WorkRuleApplyService.AppliedRule;
import org.veridger.application.workrule.WorkRuleApplyService;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.application.workrule.WorkRuleModels.AckView;
import org.veridger.application.workrule.WorkRuleModels.AffectedProjectRev;
import org.veridger.application.workrule.WorkRuleModels.CompositionEntry;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.LinkedSetView;
import org.veridger.application.workrule.WorkRuleModels.ProposalView;
import org.veridger.application.workrule.WorkRuleModels.PublishPreview;
import org.veridger.application.workrule.WorkRuleModels.PublishResult;
import org.veridger.application.workrule.WorkRuleModels.RevertResult;
import org.veridger.application.workrule.WorkRuleModels.RuleChanges;
import org.veridger.application.workrule.WorkRuleModels.RuleItemView;
import org.veridger.application.workrule.WorkRuleModels.RuleSetView;
import org.veridger.application.workrule.WorkRuleModels.RuleViolationView;
import org.veridger.application.workrule.WorkRuleModels.RulesSnapshot;
import org.veridger.application.workrule.WorkRuleModels.SetRevView;
import org.veridger.application.workrule.WorkRulePublishService;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.application.workrule.WorkRuleSetService.TogglePreview;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.InLists;
import org.veridger.database.repository.IssueRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.FilterValues;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Token;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleFormat;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;

/**
 * Screen application service for project work rules ({@code /projects/{id}/rules}) and shared rule sets
 * ({@code /rule-sets}, {@code /rule-sets/{code}}). Keeps all view-model assembly and validation recovery inside the
 * application layer so console controllers remain single-call, branchless handlers ({@code ARC-021}).
 */
@Service
@Transactional
@RequiredArgsConstructor
public class WorkRuleScreens {

    public static final List<String> PROJECT_TABS = List.of("rules", "publish", "revisions", "proposals",
            "acknowledgements", "violations");
    public static final List<String> SHARED_TABS = List.of("rules", "publish", "revisions", "proposals");

    /** The {@code draft_rev} of the drafts that the page shows, or that a refused form of it sent. */
    private static final String DRAFT_REV = "draftRev";

    /** Filter values carried on the Rules tab query string. */
    public record RuleFilter(List<String> level, List<String> phase, List<String> role, List<String> kind) {

        public static final RuleFilter EMPTY = new RuleFilter(List.of(), List.of(), List.of(), List.of());

        public RuleFilter {
            level = FilterValues.given(level);
            phase = FilterValues.given(phase);
            role = FilterValues.given(role);
            kind = FilterValues.given(kind);
        }

        public boolean hasAny() {
            return !level.isEmpty() || !phase.isEmpty() || !role.isEmpty() || !kind.isEmpty();
        }
    }

    /** Effective published rules grouped by their originating set in composition order. */
    public record RuleGroup(String setCode, String setName, boolean projectOwned, boolean allProjects,
            List<RuleItemView> rules) {
    }

    /**
     * Draft form fields submitted from the admin web, with the operation key that the page issued for the form and the
     * {@code draft_rev} of the drafts that the page showed.
     */
    public record DraftForm(@Nullable String ruleId, String action, @Nullable String level,
            @Nullable List<String> phases, @Nullable String role, @Nullable String kindCode, @Nullable String adrRef,
            @Nullable String sourceQuote, @Nullable String overridesRuleId, @Nullable Integer sortOrder,
            @Nullable String title, @Nullable String body, @Nullable String operationKey,
            @Nullable Long expectedDraftRev, @Nullable Boolean collect, @Nullable String reason) {

        /** Whether the owner gathers the rule with others in the drafts, instead of putting it into effect at once. */
        public boolean collects() {
            return Boolean.TRUE.equals(collect);
        }

        /** What the form asks for on the set, without its key: the receipt tells the same form sent again by it. */
        CanonicalPayload.Fields payload(String setCode, long shownDraftRev) {
            return CanonicalPayload.Fields.empty().text("set_code", setCode).text("rule_id", ruleId).text("action", action)
                    .text("level", level).text("phases", phases == null ? null : String.join(",", phases))
                    .text("role", role).text("kind_code", kindCode).text("adr_ref", adrRef)
                    .text("source_quote", sourceQuote).text("overrides_rule_id", overridesRuleId)
                    .text("sort_order", sortOrder == null ? null : sortOrder.toString())
                    .text("title", title).text("body", body).text("expected_draft_rev", Long.toString(shownDraftRev))
                    .text("collect", Boolean.toString(collects())).text("reason", reason);
        }

        public DraftInput toInput() {
            WorkRuleDraftAction parsedAction = Tokens.parse("action", action, WorkRuleDraftAction.values());
            List<String> phaseList = phases == null ? List.of() : phases;
            return new DraftInput(ruleId, parsedAction, level, phaseList, role, kindCode, adrRef, sourceQuote,
                    overridesRuleId, sortOrder, title, body);
        }
    }

    /** A decision on a proposal that was refused: its note comes back with the proposal, and the drafts that its page showed. */
    public record RefusedDecision(String proposalId, @Nullable String decision, @Nullable String reason, long expectedDraftRev) {
    }

    /** A publication that was refused: its reason comes back, and the drafts that its page showed. */
    public record RefusedPublication(@Nullable String reason, long expectedDraftRev) {
    }

    /** An issue about breaking a rule, as the violations of a project show it. */
    public record ViolationIssue(String title, IssueStatus status) {
    }

    /** A decision record that a rule can name. */
    public record AdrRef(String id, String title) {
    }

    /** What the owner does with a proposal: puts it into effect, takes it into the drafts, or rejects it. */
    enum OwnerDecision implements Token {
        APPLY, ACCEPT, REJECT;

        @Override
        public String token() {
            return name();
        }

        static OwnerDecision parse(@Nullable String raw) {
            if (VisibleText.token(raw).isEmpty()) {
                throw ValidationException.invalid("decision", ValidationReason.REQUIRED);
            }
            return Tokens.parse("decision", VisibleText.token(raw).toUpperCase(Locale.ROOT), values());
        }
    }

    /** What the receipt of a rule form stores: its rule, and the publication when the rule took effect at once. */
    public record SavedRule(String ruleId, @Nullable PublishResult published) {
    }

    /** What the receipt of a link form stores: the set that the form linked. */
    record LinkedSet(String setCode) {
    }

    /** Form fields for creating a new shared rule set. */
    public record CreateSetForm(String code, String name) {
    }

    /** The name of a shared set as typed; {@code shown} is the {@link Shown} of the name that the page showed. */
    public record RenameSetForm(String name, @Nullable String shown) {
    }

    /** The codes of the linked sets in the order typed; {@code shown} is the {@link Shown} of the order that the page showed. */
    public record SetOrderForm(@Nullable String orderedCodes, @Nullable String shown) {
    }

    private final WorkRuleReadService read;
    private final WorkRuleSetService sets;
    private final WorkRuleDraftService drafts;
    private final WorkRulePublishService publish;
    private final WorkRuleApplyService apply;
    private final ChoiceLists choices;
    private final ReceiptService receipts;
    private final IssueRepository issues;
    private final AdrRepository adrs;

    @Transactional(readOnly = true)
    public PageModel projectRulesPage(String projectId, @Nullable String tab, @Nullable RuleFilter filter,
            @Nullable Long fromRev, @Nullable Long toRev) {
        return buildProjectPage(projectId, tab, filter == null ? RuleFilter.EMPTY : filter, fromRev, toRev, null, null);
    }

    @Transactional(readOnly = true)
    public PageModel sharedSetsPage() {
        return buildSharedSetsPage(null);
    }

    @Transactional(readOnly = true)
    public PageModel sharedSetDetailPage(String setCode, @Nullable String tab, @Nullable RuleFilter filter,
            @Nullable Long fromRev, @Nullable Long toRev) {
        return buildSharedSetDetailPage(setCode, tab, filter == null ? RuleFilter.EMPTY : filter, fromRev, toRev, null,
                null);
    }

    @Transactional(readOnly = true)
    public boolean isGlobalSet(String setCode) {
        return read.findSet(setCode).allProjects();
    }

    /** Saves a rule of the project: into effect at once, or into the drafts when the owner gathers several. */
    public SavedRule saveProjectDraft(String projectId, DraftForm form, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> buildProjectPage(projectId,
                formTab(read.findProjectSet(projectId).setCode(), form), RuleFilter.EMPTY, null, null, null, form));
        RuleSetView projectSet = read.findProjectSet(projectId);
        return saveDraft(projectSet.setCode(), form, actor, () -> { });
    }

    /** Saves the rule of a form once: the same form sent again adds no second rule and undoes no edit made since. */
    private SavedRule saveDraft(String setCode, DraftForm form, OwnerIdentity actor, Runnable requireGlobalReauth) {
        Long shownDraftRev = form.expectedDraftRev();
        if (shownDraftRev == null) {
            throw ValidationException.invalid("expected_draft_rev", ValidationReason.REQUIRED);
        }
        return receipts.once(OperationKey.parse(form.operationKey()), ReceiptOperation.SAVE,
                CanonicalPayload.digest("RULE_DRAFT", form.payload(setCode, shownDraftRev)), AuthorId.OWNER, Channel.ADMIN,
                SavedRule.class, () -> {
                    if (form.collects()) {
                        return new SavedRule(drafts.saveDraftAsOwner(setCode, form.toInput(), shownDraftRev, actor).ruleId(), null);
                    }
                    AppliedRule applied = apply.applyRule(setCode, form.toInput(), shownDraftRev, form.reason(), actor,
                            requireGlobalReauth);
                    return new SavedRule(applied.ruleId(), applied.published());
                });
    }

    public void deleteProjectDraft(String projectId, String ruleId, long expectedDraftRev, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> buildProjectPage(projectId, "rules", RuleFilter.EMPTY, null, null, DRAFT_REV, expectedDraftRev));
        RuleSetView projectSet = read.findProjectSet(projectId);
        drafts.deleteDraftAsOwner(projectSet.setCode(), ruleId, expectedDraftRev, actor);
    }

    public PublishResult publishProjectSet(String projectId, long expectedDraftRev, @Nullable String reason,
            OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> buildProjectPage(projectId, "publish", RuleFilter.EMPTY, null, null, "refusedPublication",
                new RefusedPublication(reason, expectedDraftRev)));
        RuleSetView projectSet = read.findProjectSet(projectId);
        return publish.publishAsOwner(projectSet.setCode(), reason, expectedDraftRev, actor);
    }

    public RevertResult revertProjectDrafts(String projectId, long revNo, long expectedDraftRev, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> buildProjectPage(projectId, "revisions", RuleFilter.EMPTY, null, null, DRAFT_REV, expectedDraftRev));
        RuleSetView projectSet = read.findProjectSet(projectId);
        return drafts.revertDraftsToRevAsOwner(projectSet.setCode(), revNo, expectedDraftRev, actor);
    }

    /** The page of a shared set with a rule form that was refused before it reached the set: it comes back as it was sent. */
    @Transactional(readOnly = true)
    public PageModel refusedSharedRule(String setCode, DraftForm form) {
        return buildSharedSetDetailPage(setCode, formTab(setCode, form), RuleFilter.EMPTY, null, null, null, form);
    }

    /** The tab that a refused rule form comes back on: the drafts for an edit of one of them. */
    private String formTab(String setCode, DraftForm form) {
        return editsDraft(form, read.draftsOfSet(setCode)) ? "publish" : "rules";
    }

    private static boolean editsDraft(DraftForm form, List<DraftItemView> drafts) {
        return form.collects() && !Objects.equals(WorkRuleDraftAction.RETIRE.token(), form.action())
                && drafts.stream().anyMatch(draft -> Objects.equals(draft.ruleId(), form.ruleId()));
    }

    /** As {@link #refusedSharedRule}, for the decision on a proposal. */
    @Transactional(readOnly = true)
    public PageModel refusedSharedDecision(String setCode, RefusedDecision refused) {
        return buildSharedSetDetailPage(setCode, "proposals", RuleFilter.EMPTY, null, null, "refusedDecision", refused);
    }

    /** Decides a proposal; the publication when it was put into effect, else null. */
    public @Nullable PublishResult decideProjectProposal(String projectId, String proposalId, @Nullable String decision,
            @Nullable String reason, long expectedVersion, long expectedDraftRev, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> buildProjectPage(projectId, "proposals", RuleFilter.EMPTY, null, null, "refusedDecision",
                new RefusedDecision(proposalId, decision, reason, expectedDraftRev)));
        RuleSetView projectSet = read.findProjectSet(projectId);
        return decide(projectSet.setCode(), proposalId, decision, reason, expectedVersion, expectedDraftRev, actor, () -> { });
    }

    private @Nullable PublishResult decide(String setCode, String proposalId, @Nullable String decision, @Nullable String reason,
            long expectedVersion, long expectedDraftRev, OwnerIdentity actor, Runnable requireGlobalReauth) {
        OwnerDecision asked = OwnerDecision.parse(decision);
        if (asked == OwnerDecision.APPLY) {
            return apply.applyProposal(setCode, proposalId, reason, expectedVersion, expectedDraftRev, actor, requireGlobalReauth)
                    .published();
        }
        drafts.decideProposalAsOwner(setCode, proposalId, asked == OwnerDecision.ACCEPT, reason, expectedVersion, expectedDraftRev,
                actor);
        return null;
    }

    /** Links the set once: the same form sent again does not link a set that was unlinked since. */
    public void linkSetToProject(String projectId, String setCode, @Nullable Integer sortOrder, @Nullable String operationKey,
            OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> buildProjectPage(projectId, "rules", RuleFilter.EMPTY, null, null, null, null));
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("project_id", projectId)
                .text("set_code", setCode).text("sort_order", sortOrder == null ? null : sortOrder.toString());
        receipts.once(OperationKey.parse(operationKey), ReceiptOperation.LINK, CanonicalPayload.digest("RULE_SET_LINK", payload),
                AuthorId.OWNER, Channel.ADMIN, LinkedSet.class, () -> {
                    sets.linkSharedSet(projectId, setCode, sortOrder, actor);
                    return new LinkedSet(setCode);
                });
    }

    public void unlinkSetFromProject(String projectId, String setCode, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> buildProjectPage(projectId, "rules", RuleFilter.EMPTY, null, null, null, null));
        sets.unlinkSharedSet(projectId, setCode, actor);
    }

    public void reorderProjectSets(String projectId, SetOrderForm form, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> buildProjectPage(projectId, "rules", RuleFilter.EMPTY, null, null, "setOrderForm", form));
        String orderedCsv = form.orderedCodes();
        List<String> codes = orderedCsv == null ? List.of()
                : Arrays.stream(orderedCsv.split(",")).map(VisibleText::token).filter(s -> !s.isEmpty()).toList();
        sets.reorderLinkedSets(projectId, codes, form.shown(), actor);
    }

    public void createSharedSet(CreateSetForm form, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> buildSharedSetsPage(form));
        sets.addSharedSet(form.code(), form.name(), actor);
    }

    public void renameSharedSet(String setCode, RenameSetForm form, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> buildSharedSetDetailPage(setCode, "rules", RuleFilter.EMPTY, null, null, "renameSetForm", form));
        sets.renameSharedSet(setCode, form.name(), form.shown(), actor);
    }

    public void retireSharedSet(String setCode, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> buildSharedSetsPage(null));
        sets.retireSharedSet(setCode, actor);
    }

    public List<AffectedProjectRev> toggleAllProjects(String setCode, boolean allProjects, long readVersion,
            @Nullable String reason, OwnerIdentity actor, FailurePage<PageModel> failure, Runnable reauthentication) {
        failure.show(() -> buildSharedSetDetailPage(setCode, "rules", RuleFilter.EMPTY, null, null, null, null));
        return sets.setAllProjects(setCode, allProjects, reason, readVersion, actor, reauthentication);
    }

    /** Saves a rule of a shared set; {@code requireGlobalReauth} is asked when it takes effect in every project. */
    public SavedRule saveSharedDraft(String setCode, DraftForm form, OwnerIdentity actor, FailurePage<PageModel> failure,
            Runnable requireGlobalReauth) {
        failure.show(() -> refusedSharedRule(setCode, form));
        requireSharedSet(setCode);
        return saveDraft(setCode, form, actor, requireGlobalReauth);
    }

    public void deleteSharedDraft(String setCode, String ruleId, long expectedDraftRev, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> buildSharedSetDetailPage(setCode, "rules", RuleFilter.EMPTY, null, null, DRAFT_REV,
                expectedDraftRev));
        requireSharedSet(setCode);
        drafts.deleteDraftAsOwner(setCode, ruleId, expectedDraftRev, actor);
    }

    /**
     * Publishes a shared rule set and invokes {@code requireGlobalReauth} under the work-rule lock when the locked set
     * currently has {@code all_projects} enabled.
     */
    public PublishResult publishSharedSet(String setCode, long expectedDraftRev, @Nullable String reason,
            OwnerIdentity actor, FailurePage<PageModel> failure, Runnable requireGlobalReauth) {
        failure.show(() -> buildSharedSetDetailPage(setCode, "publish", RuleFilter.EMPTY, null, null, "refusedPublication",
                new RefusedPublication(reason, expectedDraftRev)));
        requireSharedSet(setCode);
        return publish.publishAsOwner(setCode, reason, expectedDraftRev, actor, requireGlobalReauth);
    }

    public RevertResult revertSharedDrafts(String setCode, long revNo, long expectedDraftRev, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> buildSharedSetDetailPage(setCode, "revisions", RuleFilter.EMPTY, null, null, DRAFT_REV,
                expectedDraftRev));
        requireSharedSet(setCode);
        return drafts.revertDraftsToRevAsOwner(setCode, revNo, expectedDraftRev, actor);
    }

    /** As {@link #decideProjectProposal}; {@code requireGlobalReauth} is asked when it takes effect in every project. */
    public @Nullable PublishResult decideSharedProposal(String setCode, String proposalId, @Nullable String decision,
            @Nullable String reason, long expectedVersion, long expectedDraftRev, OwnerIdentity actor,
            FailurePage<PageModel> failure, Runnable requireGlobalReauth) {
        failure.show(() -> refusedSharedDecision(setCode, new RefusedDecision(proposalId, decision, reason, expectedDraftRev)));
        requireSharedSet(setCode);
        return decide(setCode, proposalId, decision, reason, expectedVersion, expectedDraftRev, actor, requireGlobalReauth);
    }

    private PageModel buildProjectPage(String projectId, @Nullable String rawTab, RuleFilter filter,
            @Nullable Long fromRev, @Nullable Long toRev, @Nullable String extraKey, @Nullable Object extraValue) {
        List<ProjectView> allProjects = choices.projects();
        ProjectView project = findProject(allProjects, projectId);
        RuleSetView projectSet = read.findProjectSet(project.id());
        RulesSnapshot snapshot = read.readRules(project.id(), null, null, true, null, WorkRuleFormat.JSON.token(),
                "en");
        String activeTab = normalizeTab(rawTab, PROJECT_TABS);

        List<LinkedSetView> linkedSets = read.linkedSetsOfProject(project.id());
        List<RuleSetView> allShared = read.listSharedSets();
        Map<String, RuleSetView> setsByCode = new LinkedHashMap<>();
        setsByCode.put(projectSet.setCode(), projectSet);
        for (RuleSetView shared : allShared) {
            setsByCode.put(shared.setCode(), shared);
        }
        Set<String> linkedCodes = new LinkedHashSet<>();
        linkedSets.forEach(l -> linkedCodes.add(l.setCode()));
        List<RuleSetView> availableShared = allShared.stream()
                .filter(s -> s.state() == WorkRuleSetState.ACTIVE && !s.allProjects()
                        && !linkedCodes.contains(s.setCode()))
                .toList();

        List<RuleItemView> filteredRules = filterRules(snapshot.rules(), filter);
        List<RuleGroup> ruleGroups = groupEffectiveRules(snapshot.composition(), filteredRules, setsByCode,
                projectSet.setCode());
        Set<String> overriddenIds = computeOverridden(snapshot.rules());

        SetWork work = workOfSet(projectSet.setCode(), fromRev, toRev, null, List.of());
        List<AckView> acks = read.acknowledgementsOfProject(project.id());
        var violations = read.violationsOfProject(project.id());

        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("project", project);
        model.put("projectSet", projectSet);
        model.put("snapshot", snapshot);
        model.put("activeTab", activeTab);
        model.put("filter", filter);
        model.put("ruleGroups", ruleGroups);
        model.put("overriddenIds", overriddenIds);
        model.put("linkedSets", linkedSets);
        List<String> orderedCodes = linkedSets.stream().map(LinkedSetView::setCode).toList();
        model.put("setOrderForm", new SetOrderForm(String.join(",", orderedCodes),
                Shown.of(orderedCodes, linkedSets.stream().map(LinkedSetView::sortOrder).toList())));
        model.put("availableSharedSets", availableShared);
        work.putInto(model);
        model.put("hasLiveRulePublishGrant", read.hasLiveRulePublishGrant(project.id()));
        model.put("acks", acks);
        model.put("violations", violations);
        model.put("violationIssues", violationIssues(violations));
        putRuleFormChoices(model, ChoiceLists.projectNamesById(allProjects));
        putDraftKeys(model, projectSet, snapshot.rules(), work.drafts(), extraValue);
        model.put("adrRefs", adrs.namesOfProject(ProjectId.of(project.id())).stream()
                .map(adr -> new AdrRef(adr.id(), adr.title())).toList());
        model.put("linkSetKey", FormOperationKey.fresh());
        if (extraKey != null) {
            model.put(extraKey, extraValue);
        }

        return PageModel.of(model);
    }

    /** The title and the state of every issue that names a broken rule, so that the page tells what each violation is. */
    private Map<String, ViolationIssue> violationIssues(List<RuleViolationView> violations) {
        List<IssueId> ids = violations.stream().flatMap(violation -> violation.issueIds().stream()).distinct()
                .map(IssueId::of).toList();
        return InLists.read(ids, issues::findByIdIn).stream().collect(Collectors.toMap(issue -> issue.id().value(),
                issue -> new ViolationIssue(issue.title(), issue.status())));
    }

    private PageModel buildSharedSetsPage(@Nullable CreateSetForm createForm) {
        List<RuleSetView> sharedSets = read.listSharedSets();
        Map<String, TogglePreview> previews = new LinkedHashMap<>();
        for (RuleSetView set : sharedSets) {
            if (set.state() == WorkRuleSetState.ACTIVE) {
                previews.put(set.setCode(), sets.previewAllProjectsToggle(set.setCode(), !set.allProjects()));
            }
        }
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("sharedSets", sharedSets);
        model.put("togglePreviews", previews);
        if (createForm != null) {
            model.put("createSetForm", createForm);
        }
        return PageModel.of(model);
    }

    private PageModel buildSharedSetDetailPage(String setCode, @Nullable String rawTab, RuleFilter filter,
            @Nullable Long fromRev, @Nullable Long toRev, @Nullable String extraKey, @Nullable Object extraValue) {
        RuleSetView ruleSet = requireSharedSet(setCode);
        String activeTab = normalizeTab(rawTab, SHARED_TABS);

        List<RuleItemView> allRules = ruleSet.latestRevNo() == null ? List.of()
                : read.rulesOfSetRev(ruleSet.setCode(), ruleSet.latestRevNo());
        List<RuleItemView> filteredRules = filterRules(allRules, filter);
        List<String> linkedProjects = read.linkedProjectsOfSet(ruleSet.setCode());
        Map<String, String> projectNames = choices.projectNamesById();

        SetWork work = workOfSet(ruleSet.setCode(), fromRev, toRev, ruleSet.latestRevNo(), allRules);

        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("ruleSet", ruleSet);
        model.put("renameSetForm", new RenameSetForm(ruleSet.name(), Shown.of(ruleSet.name())));
        model.put("activeTab", activeTab);
        model.put("filter", filter);
        model.put("rules", filteredRules);
        model.put("linkedProjects", linkedProjects);
        model.put("projectNames", projectNames);
        if (ruleSet.state() == WorkRuleSetState.ACTIVE) {
            model.put("togglePreview", sets.previewAllProjectsToggle(ruleSet.setCode(), !ruleSet.allProjects()));
        }
        work.putInto(model);
        putRuleFormChoices(model, projectNames);
        putDraftKeys(model, ruleSet, allRules, work.drafts(), extraValue);
        if (extraKey != null) {
            model.put(extraKey, extraValue);
        }

        return PageModel.of(model);
    }

    private void putRuleFormChoices(Map<String, @Nullable Object> model, Map<String, String> projectNames) {
        model.put("levels", List.of(WorkRuleLevel.values()));
        model.put("phases", List.of(WorkRulePhase.values()));
        model.put("roles", List.of(WorkRuleRole.values()));
        model.put("kinds", choices.codes(CodeGroup.WORK_RULE_KIND));
        model.put("projectNames", projectNames);
    }

    /**
     * A key for each form that stages a draft, and the {@code draft_rev} that the forms on the drafts send with it. A refused
     * form comes back with the key and the {@code draft_rev} it sent: with the current one, sending it again would replace what
     * somebody else staged since. It comes back in the form that sent it: {@code addDraft} in the form of a new rule,
     * {@code changeDraft} in the one of its rule, {@code retireDraft} in the one that retires it, {@code editDraft} in the one
     * that edits a draft.
     */
    private static void putDraftKeys(Map<String, @Nullable Object> model, RuleSetView set, List<RuleItemView> rules,
            List<DraftItemView> drafts, @Nullable Object shown) {
        String addKey = FormOperationKey.fresh();
        Map<String, String> changeKeys = new LinkedHashMap<>(freshKeys(rules));
        Map<String, String> retireKeys = new LinkedHashMap<>(freshKeys(rules));
        Map<String, String> editKeys = new LinkedHashMap<>(drafts.stream()
                .collect(Collectors.toMap(DraftItemView::ruleId, _ -> FormOperationKey.fresh())));
        Long draftRev = set.draftRev();
        if (shown instanceof RefusedDecision refused) {
            draftRev = refused.expectedDraftRev();
        } else if (shown instanceof RefusedPublication refused) {
            draftRev = refused.expectedDraftRev();
        } else if (shown instanceof DraftForm refused) {
            draftRev = refused.expectedDraftRev();
            String sentKey = FormOperationKey.forForm(refused.operationKey());
            if (editsDraft(refused, drafts) && set.state() == WorkRuleSetState.ACTIVE) {
                editKeys.put(Objects.requireNonNull(refused.ruleId()), sentKey);
                model.put("editDraft", refused);
            } else if (Objects.equals(WorkRuleDraftAction.ADD.token(), refused.action()) && set.state() == WorkRuleSetState.ACTIVE) {
                addKey = sentKey;
                model.put("addDraft", refused);
            } else if (set.state() == WorkRuleSetState.ACTIVE) {
                rules.stream().filter(rule -> Objects.equals(rule.setCode(), set.setCode())
                                && Objects.equals(rule.ruleId(), refused.ruleId())).findFirst().ifPresent(rule -> {
                            if (Objects.equals(WorkRuleDraftAction.CHANGE.token(), refused.action())) {
                                changeKeys.put(rule.ruleId(), sentKey);
                                model.put("changeDraft", refused);
                            } else if (Objects.equals(WorkRuleDraftAction.RETIRE.token(), refused.action())) {
                                retireKeys.put(rule.ruleId(), sentKey);
                                model.put("retireDraft", refused);
                            }
                        });
            }
        }
        model.put(DRAFT_REV, draftRev);
        model.put("addDraftKey", addKey);
        model.put("changeDraftKeys", changeKeys);
        model.put("retireDraftKeys", retireKeys);
        model.put("editDraftKeys", editKeys);
    }

    private static Map<String, String> freshKeys(List<RuleItemView> rules) {
        return rules.stream().collect(Collectors.toMap(RuleItemView::ruleId, _ -> FormOperationKey.fresh()));
    }

    private ProjectView findProject(List<ProjectView> allProjects, String projectId) {
        return allProjects.stream()
                .filter(p -> Objects.equals(p.id(), projectId))
                .findFirst()
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("project", projectId)));
    }

    private RuleSetView requireSharedSet(String setCode) {
        RuleSetView set = read.findSet(setCode);
        if (set.kind() != WorkRuleSetKind.SHARED) {
            throw ValidationException.invalid("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, setCode);
        }
        return set;
    }

    private record RevDiffSelection(@Nullable Long fromRev, @Nullable Long toRev, @Nullable RuleChanges diff) {
    }

    /** What both pages of a set show of the work on it: its drafts with what publishing them does, its revisions and proposals. */
    private record SetWork(List<DraftItemView> drafts, PublishPreview preview, List<SetRevView> revisions,
            RevDiffSelection diff, List<ProposalView> proposals, Map<String, RuleItemView> publishedRules) {

        void putInto(Map<String, @Nullable Object> model) {
            model.put("drafts", drafts);
            model.put("draftCount", drafts.size());
            model.put("preview", preview);
            model.put("revisions", revisions);
            model.put("fromRev", diff.fromRev());
            model.put("toRev", diff.toRev());
            model.put("revDiff", diff.diff());
            Map<Boolean, List<ProposalView>> byPending = proposals.stream()
                    .collect(Collectors.partitioningBy(p -> p.state() == WorkRuleProposalState.PENDING));
            model.put("pendingProposals", byPending.get(true));
            model.put("decidedProposals", byPending.get(false));
            model.put("publishedRules", publishedRules);
        }
    }

    /** {@code loadedRules} are the rules of the set in the revision {@code loadedRev} when the page read them already. */
    private SetWork workOfSet(String setCode, @Nullable Long fromRev, @Nullable Long toRev, @Nullable Long loadedRev,
            List<RuleItemView> loadedRules) {
        List<SetRevView> revisions = read.revisionsOfSet(setCode);
        List<ProposalView> proposals = read.proposalsOfSet(setCode, null);
        // the rule that a proposal changes or retires, as it is in effect: a pending one is compared with it, a decided one is named by it
        boolean compared = !revisions.isEmpty() && proposals.stream()
                .anyMatch(p -> p.targetRuleId() != null);
        Map<String, RuleItemView> publishedRules = !compared ? Map.of()
                : (Objects.equals(loadedRev, revisions.getFirst().revNo()) ? loadedRules
                        : read.rulesOfSetRev(setCode, revisions.getFirst().revNo())).stream()
                        .collect(Collectors.toMap(RuleItemView::ruleId, rule -> rule));
        return new SetWork(read.draftsOfSet(setCode), publish.previewPublish(setCode), revisions,
                computeRevDiff(setCode, revisions, fromRev, toRev), proposals, publishedRules);
    }

    private RevDiffSelection computeRevDiff(String setCode, List<SetRevView> revisions, @Nullable Long fromRev,
            @Nullable Long toRev) {
        if (revisions.isEmpty()) {
            return new RevDiffSelection(null, null, null);
        }
        long latest = revisions.getFirst().revNo();
        long resolvedTo = toRev != null && toRev >= 1 && toRev <= latest ? toRev : latest;
        long resolvedFrom = fromRev != null && fromRev >= 0 && fromRev <= latest ? fromRev
                : Math.max(0L, resolvedTo - 1L);
        return new RevDiffSelection(resolvedFrom, resolvedTo, read.diffSetRevs(setCode, resolvedFrom, resolvedTo));
    }

    private static List<RuleItemView> filterRules(List<RuleItemView> rules, @Nullable RuleFilter filter) {
        if (filter == null || !filter.hasAny()) {
            return rules;
        }
        // a value that names no level, phase or role narrows nothing
        List<WorkRuleLevel> levels = found(filter.level(), WorkRuleLevel.values());
        List<WorkRulePhase> phases = found(filter.phase(), WorkRulePhase.values());
        List<WorkRuleRole> roles = found(filter.role(), WorkRuleRole.values());
        List<String> kinds = filter.kind().stream().map(VisibleText::token).toList();
        List<RuleItemView> out = new ArrayList<>();
        for (RuleItemView r : rules) {
            if (!levels.isEmpty() && !levels.contains(r.level())) {
                continue;
            }
            if (!phases.isEmpty() && phases.stream().noneMatch(r.phases()::contains)) {
                continue;
            }
            if (!roles.isEmpty() && !roles.contains(r.role())) {
                continue;
            }
            if (!kinds.isEmpty() && !kinds.contains(r.kindCode())) {
                continue;
            }
            out.add(r);
        }
        return List.copyOf(out);
    }

    private static List<RuleGroup> groupEffectiveRules(List<CompositionEntry> composition, List<RuleItemView> rules,
            Map<String, RuleSetView> setsByCode, String projectSetCode) {
        Map<String, List<RuleItemView>> bySet = new LinkedHashMap<>();
        for (CompositionEntry entry : composition) {
            bySet.put(entry.setCode(), new ArrayList<>());
        }
        for (RuleItemView rule : rules) {
            bySet.computeIfAbsent(rule.setCode(), ignored -> new ArrayList<>()).add(rule);
        }
        List<RuleGroup> groups = new ArrayList<>();
        for (Map.Entry<String, List<RuleItemView>> e : bySet.entrySet()) {
            if (e.getValue().isEmpty()) {
                continue;
            }
            RuleSetView set = setsByCode.get(e.getKey());
            String name = set != null ? set.name() : e.getKey();
            boolean projectOwned = Objects.equals(e.getKey(), projectSetCode);
            boolean allProjects = set != null && set.allProjects();
            groups.add(new RuleGroup(e.getKey(), name, projectOwned, allProjects, List.copyOf(e.getValue())));
        }
        return List.copyOf(groups);
    }

    private static Set<String> computeOverridden(List<RuleItemView> rules) {
        Set<String> present = new LinkedHashSet<>();
        rules.forEach(r -> present.add(r.ruleId()));
        Set<String> overridden = new LinkedHashSet<>();
        for (RuleItemView r : rules) {
            if (r.overridesRuleId() != null && present.contains(r.overridesRuleId())) {
                overridden.add(r.overridesRuleId());
            }
        }
        return Set.copyOf(overridden);
    }

    private static String normalizeTab(@Nullable String raw, List<String> allowed) {
        if (VisibleText.token(raw).isEmpty()) {
            return allowed.getFirst();
        }
        String candidate = VisibleText.token(raw).toLowerCase(java.util.Locale.ROOT);
        return allowed.contains(candidate) ? candidate : allowed.getFirst();
    }

    /** The constants that the values name; a value that names none is left out. */
    private static <T extends Enum<T> & Token> List<T> found(List<String> raw, T[] values) {
        return raw.stream().flatMap(one -> Tokens.find(one, values).stream()).toList();
    }
}
