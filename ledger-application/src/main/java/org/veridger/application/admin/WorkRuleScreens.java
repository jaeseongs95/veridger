// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.read.CatalogService.ProjectView;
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
import org.veridger.application.workrule.WorkRuleModels.RulesSnapshot;
import org.veridger.application.workrule.WorkRuleModels.SetRevView;
import org.veridger.application.workrule.WorkRulePublishService;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.application.workrule.WorkRuleSetService.TogglePreview;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.workrule.RuleProposalDecision;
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
public class WorkRuleScreens {

    public static final List<String> PROJECT_TABS = List.of("rules", "publish", "revisions", "proposals",
            "acknowledgements", "violations");
    public static final List<String> SHARED_TABS = List.of("rules", "publish", "revisions", "proposals");

    /** Filter values carried on the Rules tab query string. */
    public record RuleFilter(@Nullable String level, @Nullable String phase, @Nullable String role,
            @Nullable String kind) {

        public static final RuleFilter EMPTY = new RuleFilter(null, null, null, null);

        public boolean hasAny() {
            return hasText(level) || hasText(phase) || hasText(role) || hasText(kind);
        }
    }

    /** Effective published rules grouped by their originating set in composition order. */
    public record RuleGroup(String setCode, String setName, boolean projectOwned, boolean allProjects,
            List<RuleItemView> rules) {
    }

    /** Draft form fields submitted from the admin web. */
    public record DraftForm(@Nullable String ruleId, String action, @Nullable String level,
            @Nullable List<String> phases, @Nullable String role, @Nullable String kindCode, @Nullable String adrRef,
            @Nullable String sourceQuote, @Nullable String overridesRuleId, @Nullable Integer sortOrder,
            @Nullable String title, @Nullable String body) {

        public DraftInput toInput() {
            WorkRuleDraftAction parsedAction = Tokens.parse("action", action, WorkRuleDraftAction.values());
            List<String> phaseList = phases == null ? List.of() : phases;
            return new DraftInput(ruleId, parsedAction, level, phaseList, role, kindCode, adrRef, sourceQuote,
                    overridesRuleId, sortOrder, title, body);
        }
    }

    /** Form fields for creating a new shared rule set. */
    public record CreateSetForm(String code, String name) {
    }

    private final WorkRuleReadService read;
    private final WorkRuleSetService sets;
    private final WorkRuleDraftService drafts;
    private final WorkRulePublishService publish;
    private final ChoiceLists choices;
    private final PageSessions pageSessions;

    public WorkRuleScreens(WorkRuleReadService read, WorkRuleSetService sets, WorkRuleDraftService drafts,
            WorkRulePublishService publish, ChoiceLists choices, PageSessions pageSessions) {
        this.read = read;
        this.sets = sets;
        this.drafts = drafts;
        this.publish = publish;
        this.choices = choices;
        this.pageSessions = pageSessions;
    }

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

    public void saveProjectDraft(String projectId, DraftForm form, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> buildProjectPage(projectId, "rules", RuleFilter.EMPTY, null, null, "draftForm", form));
        RuleSetView projectSet = read.findProjectSet(projectId);
        drafts.saveDraftAsOwner(projectSet.setCode(), form.toInput(), actor);
    }

    public void deleteProjectDraft(String projectId, String ruleId, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> buildProjectPage(projectId, "rules", RuleFilter.EMPTY, null, null, null, null));
        RuleSetView projectSet = read.findProjectSet(projectId);
        drafts.deleteDraftAsOwner(projectSet.setCode(), ruleId, actor);
    }

    public PublishResult publishProjectSet(String projectId, @Nullable Long expectedDraftRev, @Nullable String reason,
            OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> buildProjectPage(projectId, "publish", RuleFilter.EMPTY, null, null, "publishReason",
                reason));
        RuleSetView projectSet = read.findProjectSet(projectId);
        return publish.publishAsOwner(projectSet.setCode(), reason, expectedDraftRev, actor);
    }

    public RevertResult revertProjectDrafts(String projectId, long revNo, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> buildProjectPage(projectId, "revisions", RuleFilter.EMPTY, null, null, null, null));
        RuleSetView projectSet = read.findProjectSet(projectId);
        return drafts.revertDraftsToRevAsOwner(projectSet.setCode(), revNo, actor);
    }

    public long decideProjectProposal(String projectId, String proposalId, @Nullable String decision,
            @Nullable String reason, long expectedVersion, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> buildProjectPage(projectId, "proposals", RuleFilter.EMPTY, null, null, null, null));
        boolean accept = parseDecision(decision);
        return drafts.decideProposalAsOwner(proposalId, accept, reason, expectedVersion, actor);
    }

    public void linkSetToProject(String projectId, String setCode, @Nullable Integer sortOrder, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> buildProjectPage(projectId, "rules", RuleFilter.EMPTY, null, null, null, null));
        sets.linkSharedSet(projectId, setCode, sortOrder, actor);
    }

    public void unlinkSetFromProject(String projectId, String setCode, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> buildProjectPage(projectId, "rules", RuleFilter.EMPTY, null, null, null, null));
        sets.unlinkSharedSet(projectId, setCode, actor);
    }

    public void reorderProjectSets(String projectId, @Nullable String orderedCsv, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> buildProjectPage(projectId, "rules", RuleFilter.EMPTY, null, null, null, null));
        List<String> codes = orderedCsv == null ? List.of()
                : Arrays.stream(orderedCsv.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        sets.reorderLinkedSets(projectId, codes, actor);
    }

    public RuleSetView createSharedSet(CreateSetForm form, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> buildSharedSetsPage(form));
        return sets.addSharedSet(form.code(), form.name(), actor);
    }

    public void renameSharedSet(String setCode, String name, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> buildSharedSetDetailPage(setCode, "rules", RuleFilter.EMPTY, null, null, null, null));
        sets.renameSharedSet(setCode, name, actor);
    }

    public void retireSharedSet(String setCode, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> buildSharedSetsPage(null));
        sets.retireSharedSet(setCode, actor);
    }

    public List<AffectedProjectRev> toggleAllProjects(String setCode, boolean allProjects, @Nullable String reason,
            OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> buildSharedSetDetailPage(setCode, "rules", RuleFilter.EMPTY, null, null, null, null));
        return sets.setAllProjects(setCode, allProjects, reason, actor);
    }

    public void saveSharedDraft(String setCode, DraftForm form, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> buildSharedSetDetailPage(setCode, "rules", RuleFilter.EMPTY, null, null, "draftForm", form));
        requireSharedSet(setCode);
        drafts.saveDraftAsOwner(setCode, form.toInput(), actor);
    }

    public void deleteSharedDraft(String setCode, String ruleId, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> buildSharedSetDetailPage(setCode, "rules", RuleFilter.EMPTY, null, null, null, null));
        requireSharedSet(setCode);
        drafts.deleteDraftAsOwner(setCode, ruleId, actor);
    }

    public PublishResult publishSharedSet(String setCode, @Nullable Long expectedDraftRev, @Nullable String reason,
            OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> buildSharedSetDetailPage(setCode, "publish", RuleFilter.EMPTY, null, null, "publishReason",
                reason));
        requireSharedSet(setCode);
        return publish.publishAsOwner(setCode, reason, expectedDraftRev, actor);
    }

    /**
     * Publishes a shared rule set and invokes {@code requireGlobalReauth} under the work-rule lock when the locked set
     * currently has {@code all_projects} enabled.
     */
    public PublishResult publishSharedSet(String setCode, @Nullable Long expectedDraftRev, @Nullable String reason,
            OwnerIdentity actor, FailurePage<PageModel> failure, Runnable requireGlobalReauth) {
        failure.show(() -> buildSharedSetDetailPage(setCode, "publish", RuleFilter.EMPTY, null, null, "publishReason",
                reason));
        requireSharedSet(setCode);
        return publish.publishAsOwner(setCode, reason, expectedDraftRev, actor, requireGlobalReauth);
    }

    public RevertResult revertSharedDrafts(String setCode, long revNo, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> buildSharedSetDetailPage(setCode, "revisions", RuleFilter.EMPTY, null, null, null, null));
        requireSharedSet(setCode);
        return drafts.revertDraftsToRevAsOwner(setCode, revNo, actor);
    }

    public long decideSharedProposal(String setCode, String proposalId, @Nullable String decision,
            @Nullable String reason, long expectedVersion, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> buildSharedSetDetailPage(setCode, "proposals", RuleFilter.EMPTY, null, null, null, null));
        requireSharedSet(setCode);
        boolean accept = parseDecision(decision);
        return drafts.decideProposalAsOwner(proposalId, accept, reason, expectedVersion, actor);
    }

    private PageModel buildProjectPage(String projectId, @Nullable String rawTab, RuleFilter filter,
            @Nullable Long fromRev, @Nullable Long toRev, @Nullable String extraKey, @Nullable Object extraValue) {
        List<ProjectView> allProjects = choices.projects();
        ProjectView project = findProject(allProjects, projectId);
        RuleSetView projectSet = read.findProjectSet(project.id());
        RulesSnapshot snapshot = read.readRules(project.id(), null, null, true, null, WorkRuleFormat.JSON.token(),
                "en", null);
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

        List<DraftItemView> draftItems = read.draftsOfSet(projectSet.setCode());
        PublishPreview preview = publish.previewPublish(projectSet.setCode());
        List<SetRevView> revisions = read.revisionsOfSet(projectSet.setCode());
        List<ProposalView> allProposals = read.proposalsOfSet(projectSet.setCode(), null);
        List<ProposalView> pendingProposals = allProposals.stream()
                .filter(p -> p.state() == WorkRuleProposalState.PENDING).toList();
        List<ProposalView> decidedProposals = allProposals.stream()
                .filter(p -> p.state() != WorkRuleProposalState.PENDING).toList();
        List<AckView> acks = read.acknowledgementsOfProject(project.id());
        var violations = read.violationsOfProject(project.id());

        RevDiffSelection diffSelection = computeRevDiff(projectSet.setCode(), revisions, fromRev, toRev);

        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("project", project);
        model.put("projectSet", projectSet);
        model.put("snapshot", snapshot);
        model.put("activeTab", activeTab);
        model.put("filter", filter);
        model.put("ruleGroups", ruleGroups);
        model.put("overriddenIds", overriddenIds);
        model.put("linkedSets", linkedSets);
        model.put("linkedSetOrderCsv", String.join(",", linkedSets.stream().map(LinkedSetView::setCode).toList()));
        model.put("availableSharedSets", availableShared);
        model.put("drafts", draftItems);
        model.put("draftCount", draftItems.size());
        model.put("preview", preview);
        model.put("hasLiveRulePublishGrant", read.hasLiveRulePublishGrant(project.id()));
        model.put("revisions", revisions);
        model.put("fromRev", diffSelection.fromRev());
        model.put("toRev", diffSelection.toRev());
        model.put("revDiff", diffSelection.diff());
        model.put("pendingProposals", pendingProposals);
        model.put("decidedProposals", decidedProposals);
        model.put("acks", acks);
        model.put("violations", violations);
        putRuleFormChoices(model, ChoiceLists.projectNamesById(allProjects));
        if (extraKey != null) {
            model.put(extraKey, extraValue);
        }

        var sessions = pageSessions.of(Stream.of(
                draftItems.stream().map(DraftItemView::originAuthor),
                revisions.stream().map(SetRevView::publishedBy),
                allProposals.stream().map(ProposalView::proposedBy),
                allProposals.stream().map(ProposalView::decidedBy),
                acks.stream().map(AckView::authorId),
                snapshot.rules().stream().map(RuleItemView::createdBy)).flatMap(s -> s));
        return new PageModel(model, sessions);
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

        List<DraftItemView> draftItems = read.draftsOfSet(ruleSet.setCode());
        PublishPreview preview = publish.previewPublish(ruleSet.setCode());
        List<SetRevView> revisions = read.revisionsOfSet(ruleSet.setCode());
        List<ProposalView> allProposals = read.proposalsOfSet(ruleSet.setCode(), null);
        List<ProposalView> pendingProposals = allProposals.stream()
                .filter(p -> p.state() == WorkRuleProposalState.PENDING).toList();
        List<ProposalView> decidedProposals = allProposals.stream()
                .filter(p -> p.state() != WorkRuleProposalState.PENDING).toList();
        RevDiffSelection diffSelection = computeRevDiff(ruleSet.setCode(), revisions, fromRev, toRev);

        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("ruleSet", ruleSet);
        model.put("activeTab", activeTab);
        model.put("filter", filter);
        model.put("rules", filteredRules);
        model.put("allRuleCount", allRules.size());
        model.put("linkedProjects", linkedProjects);
        model.put("projectNames", projectNames);
        if (ruleSet.state() == WorkRuleSetState.ACTIVE) {
            model.put("togglePreview", sets.previewAllProjectsToggle(ruleSet.setCode(), !ruleSet.allProjects()));
        }
        model.put("drafts", draftItems);
        model.put("draftCount", draftItems.size());
        model.put("preview", preview);
        model.put("revisions", revisions);
        model.put("fromRev", diffSelection.fromRev());
        model.put("toRev", diffSelection.toRev());
        model.put("revDiff", diffSelection.diff());
        model.put("pendingProposals", pendingProposals);
        model.put("decidedProposals", decidedProposals);
        putRuleFormChoices(model, projectNames);
        if (extraKey != null) {
            model.put(extraKey, extraValue);
        }

        var sessions = pageSessions.of(Stream.of(
                draftItems.stream().map(DraftItemView::originAuthor),
                revisions.stream().map(SetRevView::publishedBy),
                allProposals.stream().map(ProposalView::proposedBy),
                allProposals.stream().map(ProposalView::decidedBy),
                allRules.stream().map(RuleItemView::createdBy)).flatMap(s -> s));
        return new PageModel(model, sessions);
    }

    private void putRuleFormChoices(Map<String, @Nullable Object> model, Map<String, String> projectNames) {
        model.put("levels", List.of(WorkRuleLevel.values()));
        model.put("phases", List.of(WorkRulePhase.values()));
        model.put("roles", List.of(WorkRuleRole.values()));
        model.put("kinds", choices.codes(CodeGroup.WORK_RULE_KIND));
        model.put("projectNames", projectNames);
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
        var lvl = hasText(filter.level())
                ? Tokens.find(filter.level(), WorkRuleLevel.values()) : java.util.Optional.<WorkRuleLevel>empty();
        var ph = hasText(filter.phase())
                ? Tokens.find(filter.phase(), WorkRulePhase.values()) : java.util.Optional.<WorkRulePhase>empty();
        var rl = hasText(filter.role())
                ? Tokens.find(filter.role(), WorkRuleRole.values()) : java.util.Optional.<WorkRuleRole>empty();
        String kd = hasText(filter.kind()) ? filter.kind().trim() : null;
        List<RuleItemView> out = new ArrayList<>();
        for (RuleItemView r : rules) {
            if (lvl.isPresent() && r.level() != lvl.orElseThrow()) {
                continue;
            }
            if (ph.isPresent() && !r.phases().contains(ph.orElseThrow())) {
                continue;
            }
            if (rl.isPresent() && r.role() != rl.orElseThrow()) {
                continue;
            }
            if (kd != null && !Objects.equals(r.kindCode(), kd)) {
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
        if (raw == null || raw.isBlank()) {
            return allowed.getFirst();
        }
        String candidate = raw.trim().toLowerCase(java.util.Locale.ROOT);
        return allowed.contains(candidate) ? candidate : allowed.getFirst();
    }

    private static boolean parseDecision(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            throw ValidationException.invalid("decision", ValidationReason.REQUIRED);
        }
        return RuleProposalDecision.parse("decision", raw) == RuleProposalDecision.ACCEPT;
    }

    private static boolean hasText(@Nullable String value) {
        return value != null && !value.isBlank();
    }
}
