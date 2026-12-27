// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.workrule.WorkRuleModels.DraftDiff;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.ProjectLimitStatus;
import org.veridger.application.workrule.WorkRuleModels.PublishPreview;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.DraftRow;
import org.veridger.database.repository.WorkRuleReadRepository.LinkedSetRow;
import org.veridger.database.repository.WorkRuleReadRepository.RuleRow;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRevRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRow;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.workrule.WorkRuleCanonical;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;
import org.veridger.domain.workrule.WorkRuleText;

/**
 * Pure read-only composition, canonical serialization, diff, override validation, and limit evaluator for work-rule
 * sets and projects.
 */
@Component
@RequiredArgsConstructor
class WorkRulePlanner {

    /** Names the sets of every project among the {@link Limits#exceeded()} projects. */
    static final String ALL_PROJECTS = "ALL_PROJECTS";

    static final Comparator<RuleEntry> RULE_ORDER = Comparator.comparingInt(RuleEntry::sortOrder)
            .thenComparing(RuleEntry::ruleId, WorkRuleCanonical.BYTE_ORDER);

    record RuleEntry(String ruleId, long verNo, WorkRuleLevel level, WorkRuleRole role, String kindCode,
            @Nullable String adrRef, @Nullable String sourceQuote, @Nullable String overridesRuleId, int sortOrder,
            List<WorkRulePhase> phases, String title, String body, boolean newVersion, boolean insertRuleRow) {

        WorkRuleCanonical.RuleEntry canonical() {
            return new WorkRuleCanonical.RuleEntry(ruleId, verNo, level, role, kindCode, adrRef, sourceQuote,
                    overridesRuleId, sortOrder, phases, title, body);
        }
    }

    /** One published revision of a set, or the one that a publication would make, as far as a composition needs it. */
    record SetSnapshot(String setCode, long revNo, String sha256, int canonicalBytes, int ruleCount) {

        WorkRuleCanonical.SetEntry entry() {
            return new WorkRuleCanonical.SetEntry(setCode, revNo, sha256);
        }
    }

    record ProjectComposition(String projectId, List<SetSnapshot> sets, String sha256, int totalCanonicalBytes) {

        int totalRules() {
            return sets.stream().mapToInt(SetSnapshot::ruleCount).sum();
        }
    }

    /**
     * What a change makes of the projects that it affects. {@code exceeded} names those over the limit, and {@link #ALL_PROJECTS}
     * when the sets of every project are over it by themselves.
     */
    record Limits(List<ProjectComposition> compositions, List<ProjectLimitStatus> statuses, List<String> exceeded,
            int maxObservedBytes) {
    }

    record PublishPlan(SetRow set, long nextRevNo, String setSha256, int setCanonicalBytes, boolean noChange,
            List<RuleEntry> activeRules, List<String> retiredRuleIds, DraftDiff diff,
            Limits limits) {

        boolean limitExceeded() {
            return activeRules.size() > WorkRuleText.MAX_ACTIVE_RULES_PER_SET
                    || !limits.exceeded().isEmpty();
        }

        PublishPreview preview() {
            return new PublishPreview(set.setCode(), set.draftRev(), noChange, activeRules.size(),
                    WorkRuleText.MAX_ACTIVE_RULES_PER_SET, WorkRuleText.MAX_CANONICAL_BYTES,
                    limits.maxObservedBytes(), limitExceeded(), diff, limits.statuses(), limits.exceeded());
        }
    }

    private final WorkRuleReadRepository read;

    /** Evaluates a full publish plan for {@code set} given its already-loaded {@code drafts}. */
    PublishPlan planPublish(SetRow set, List<DraftRow> drafts, boolean validateOverrides) {
        String setCode = set.setCode();
        Optional<SetRevRow> latestRev = read.latestSetRev(setCode);
        long nextRevNo = latestRev.map(r -> r.revNo() + 1).orElse(1L);
        List<RuleVerRow> currentActive = latestRev.map(r -> read.rulesOfSetRev(setCode, r.revNo())).orElse(List.of());

        Map<String, RuleRow> allRulesById = new HashMap<>();
        for (RuleRow row : read.rulesOfSet(setCode)) {
            allRulesById.put(row.ruleId(), row);
        }
        Map<String, RuleVerRow> activeById = new LinkedHashMap<>();
        for (RuleVerRow ver : currentActive) {
            activeById.put(ver.ruleId(), ver);
        }

        Map<String, RuleEntry> candidate = new LinkedHashMap<>();
        for (RuleVerRow ver : currentActive) {
            candidate.put(ver.ruleId(), new RuleEntry(ver.ruleId(), ver.verNo(), ver.level(), ver.role(),
                    ver.kindCode(), ver.adrRef(), ver.sourceQuote(), ver.overridesRuleId(), ver.sortOrder(),
                    ver.phases(), ver.title(), ver.body(), false, false));
        }

        List<String> retiredIds = new ArrayList<>();
        List<DraftItemView> diffAdded = new ArrayList<>();
        List<DraftItemView> diffChanged = new ArrayList<>();
        List<String> diffRetired = new ArrayList<>();

        for (DraftRow draft : drafts) {
            DraftItemView view = toDraftView(draft);
            switch (draft.action()) {
                case ADD -> {
                    candidate.put(draft.ruleId(), new RuleEntry(draft.ruleId(), 1L, draft.level(), draft.role(),
                            draft.kindCode(), draft.adrRef(), draft.sourceQuote(), draft.overridesRuleId(),
                            draft.sortOrder(), draft.phases(), draft.title(), draft.body(), true, true));
                    diffAdded.add(view);
                }
                case CHANGE -> {
                    RuleRow existingRule = allRulesById.get(draft.ruleId());
                    if (existingRule == null) {
                        throw ValidationException.invalid("rule_id", ValidationReason.WORK_RULE_WRONG_SET,
                                draft.ruleId());
                    }
                    RuleVerRow latestVer = activeById.get(draft.ruleId());
                    if (latestVer == null) {
                        latestVer = read.findRuleVer(draft.ruleId(), existingRule.verNo()).orElseThrow();
                    }
                    boolean reviving = existingRule.state() == WorkRuleSetState.RETIRED;
                    boolean changed = reviving || !sameCanonicalContent(latestVer, draft);
                    long targetVerNo = changed ? existingRule.verNo() + 1 : existingRule.verNo();
                    candidate.put(draft.ruleId(), new RuleEntry(draft.ruleId(), targetVerNo, draft.level(),
                            draft.role(), draft.kindCode(), draft.adrRef(), draft.sourceQuote(),
                            draft.overridesRuleId(), draft.sortOrder(), draft.phases(), draft.title(), draft.body(),
                            changed, false));
                    if (reviving) {
                        diffAdded.add(view);
                    } else if (changed) {
                        diffChanged.add(view);
                    }
                }
                case RETIRE -> {
                    RuleRow existingRule = allRulesById.get(draft.ruleId());
                    if (existingRule == null) {
                        throw ValidationException.invalid("rule_id", ValidationReason.WORK_RULE_WRONG_SET,
                                draft.ruleId());
                    }
                    if (candidate.remove(draft.ruleId()) != null) {
                        retiredIds.add(draft.ruleId());
                        diffRetired.add(draft.ruleId());
                    }
                }
            }
        }

        List<RuleEntry> sortedActive = new ArrayList<>(candidate.values());
        sortedActive.sort(RULE_ORDER);

        if (validateOverrides) {
            validateOverrides(setCode, sortedActive);
        }

        byte[] setBytes = WorkRuleCanonical.setBytes(setCode, sortedActive.stream().map(RuleEntry::canonical).toList());
        String setSha = Sha256.ofBytes(setBytes).hex();
        boolean noChange = latestRev.isPresent() && Objects.equals(latestRev.orElseThrow().sha256(), setSha);

        Map<String, Optional<SetSnapshot>> snapshots = new HashMap<>();
        snapshots.put(setCode,
                Optional.of(new SetSnapshot(setCode, nextRevNo, setSha, setBytes.length, sortedActive.size())));
        Limits limits = limitsOf(affectedProjectsOf(set), globalSets(), set.allProjects(), snapshots);

        return new PublishPlan(set, nextRevNo, setSha, setBytes.length, noChange, List.copyOf(sortedActive),
                List.copyOf(retiredIds), new DraftDiff(diffAdded, diffChanged, diffRetired), limits);
    }

    /** The codes of the sets that every project has, in the order of a composition. */
    SortedSet<String> globalSets() {
        SortedSet<String> codes = new TreeSet<>(WorkRuleCanonical.BYTE_ORDER);
        read.listAllProjectsSets().forEach(set -> codes.add(set.setCode()));
        return codes;
    }

    /** The {@link #globalSets()} once {@code setCode} is made a set of every project, or is one no more. */
    SortedSet<String> globalSetsAfter(String setCode, boolean allProjects) {
        SortedSet<String> codes = globalSets();
        if (allProjects) {
            codes.add(setCode);
        } else {
            codes.remove(setCode);
        }
        return codes;
    }

    /**
     * The compositions of {@code projectIds} with the sets of every project {@code globalSets}, held against the limit of the bytes.
     *
     * @param everyProject whether the change is of every project: the global sets are then held against the limit by themselves too,
     *                     for a project that is added later
     * @param snapshots    the sets that are read already; the others are added to it, so each is read once however many projects
     *                     have it
     */
    Limits limitsOf(List<String> projectIds, SortedSet<String> globalSets, boolean everyProject,
            Map<String, Optional<SetSnapshot>> snapshots) {
        List<String> exceeded = new ArrayList<>();
        int maxBytes = 0;
        if (everyProject) {
            maxBytes = globalBytes(globalSets, snapshots);
            if (maxBytes > WorkRuleText.MAX_CANONICAL_BYTES) {
                exceeded.add(ALL_PROJECTS);
            }
        }
        List<ProjectComposition> compositions = compositionsOf(projectIds, globalSets, snapshots);
        List<ProjectLimitStatus> statuses = new ArrayList<>(compositions.size());
        for (ProjectComposition comp : compositions) {
            boolean over = comp.totalCanonicalBytes() > WorkRuleText.MAX_CANONICAL_BYTES;
            maxBytes = Math.max(maxBytes, comp.totalCanonicalBytes());
            statuses.add(new ProjectLimitStatus(comp.projectId(), comp.totalRules(), comp.totalCanonicalBytes(), over));
            if (over) {
                exceeded.add(comp.projectId());
            }
        }
        return new Limits(compositions, List.copyOf(statuses), List.copyOf(exceeded), maxBytes);
    }

    /** Computes the current published composition for {@code projectId} using current DB state. */
    ProjectComposition computeProjectComposition(String projectId) {
        return compositionsOf(List.of(projectId), globalSets(), new HashMap<>()).getFirst();
    }

    /**
     * The effective published compositions of {@code projectIds} with the sets of every project {@code globalSets}. The links and
     * the sets of all of the projects are read together.
     */
    List<ProjectComposition> compositionsOf(List<String> projectIds, SortedSet<String> globalSets,
            Map<String, Optional<SetSnapshot>> snapshots) {
        Map<String, List<LinkedSetRow>> links = read.linkedSetsOfProjects(projectIds).stream()
                .filter(link -> !globalSets.contains(link.setCode()))
                .sorted(Comparator.comparingInt(LinkedSetRow::sortOrder)
                        .thenComparing(LinkedSetRow::setCode, WorkRuleCanonical.BYTE_ORDER))
                .collect(Collectors.groupingBy(LinkedSetRow::projectId));
        SortedSet<String> linked = new TreeSet<>(WorkRuleCanonical.BYTE_ORDER);
        links.values().forEach(ofProject -> ofProject.forEach(link -> linked.add(link.setCode())));
        Map<String, SetRow> linkedSets = read.findSets(linked);
        Map<String, SetRow> projectSets = read.projectSets(projectIds);

        List<ProjectComposition> compositions = new ArrayList<>(projectIds.size());
        for (String projectId : projectIds) {
            Set<String> codes = new LinkedHashSet<>(globalSets);
            for (LinkedSetRow link : links.getOrDefault(projectId, List.of())) {
                SetRow set = linkedSets.get(link.setCode());
                if (set != null && set.state() == WorkRuleSetState.ACTIVE) {
                    codes.add(link.setCode());
                }
            }
            Optional.ofNullable(projectSets.get(projectId)).ifPresent(set -> codes.add(set.setCode()));
            compositions.add(composition(projectId, codes, snapshots));
        }
        return List.copyOf(compositions);
    }

    private ProjectComposition composition(String projectId, Set<String> setCodes,
            Map<String, Optional<SetSnapshot>> snapshots) {
        List<SetSnapshot> sets = setCodes.stream().flatMap(code -> snapshotOf(code, snapshots).stream()).toList();
        byte[] projBytes = WorkRuleCanonical.projectBytes(projectId, sets.stream().map(SetSnapshot::entry).toList());
        int totalBytes = projBytes.length + sets.stream().mapToInt(SetSnapshot::canonicalBytes).sum();
        return new ProjectComposition(projectId, sets, Sha256.ofBytes(projBytes).hex(), totalBytes);
    }

    /** The canonical bytes of the published sets of every project alone (for a ledger without a project). */
    int globalBytes(SortedSet<String> globalSets, Map<String, Optional<SetSnapshot>> snapshots) {
        return globalSets.stream().flatMap(code -> snapshotOf(code, snapshots).stream())
                .mapToInt(SetSnapshot::canonicalBytes).sum();
    }

    /** Throws {@link ConflictException} {@code RULES_LIMIT} if any count or byte limit is exceeded. */
    void requireWithinLimits(PublishPlan plan) {
        if (plan.activeRules().size() > WorkRuleText.MAX_ACTIVE_RULES_PER_SET) {
            throw new ConflictException(ConflictCode.RULES_LIMIT,
                    List.of(plan.set().setCode(), Integer.toString(plan.activeRules().size()),
                            Integer.toString(WorkRuleText.MAX_ACTIVE_RULES_PER_SET)));
        }
        Limits limits = plan.limits();
        if (!limits.exceeded().isEmpty()) {
            throw new ConflictException(ConflictCode.RULES_LIMIT,
                    List.of(String.join(", ", limits.exceeded()), Integer.toString(limits.maxObservedBytes()),
                            Integer.toString(WorkRuleText.MAX_CANONICAL_BYTES)));
        }
    }

    /** Throws {@link ConflictException} {@code RULES_LIMIT} when a composition exceeds {@code MAX_CANONICAL_BYTES}. */
    void requireCompositionWithinLimit(ProjectComposition comp) {
        if (comp.totalCanonicalBytes() > WorkRuleText.MAX_CANONICAL_BYTES) {
            throw new ConflictException(ConflictCode.RULES_LIMIT,
                    List.of(comp.projectId(), Integer.toString(comp.totalCanonicalBytes()),
                            Integer.toString(WorkRuleText.MAX_CANONICAL_BYTES)));
        }
    }

    /** Validates {@code overrides_rule_id} targets exist, reside in another set, and form no cycle. */
    void validateOverrides(String setCode, List<RuleEntry> candidateRules) {
        Map<String, String> candidateOverrides = new HashMap<>();
        for (RuleEntry rule : candidateRules) {
            if (rule.overridesRuleId() != null) {
                candidateOverrides.put(rule.ruleId(), rule.overridesRuleId());
            }
        }
        for (RuleEntry rule : candidateRules) {
            String targetId = rule.overridesRuleId();
            if (targetId == null) {
                continue;
            }
            Optional<RuleRow> targetRule = read.findRule(targetId);
            if (targetRule.isEmpty()) {
                throw ValidationException.invalid("overrides_rule_id", ValidationReason.WORK_RULE_OVERRIDE_INVALID,
                        targetId);
            }
            if (Objects.equals(targetRule.orElseThrow().setCode(), setCode)) {
                throw ValidationException.invalid("overrides_rule_id", ValidationReason.WORK_RULE_OVERRIDE_INVALID,
                        targetId);
            }
            Set<String> visited = new HashSet<>();
            visited.add(rule.ruleId());
            String cursor = targetId;
            while (cursor != null) {
                if (!visited.add(cursor)) {
                    throw ValidationException.invalid("overrides_rule_id", ValidationReason.WORK_RULE_OVERRIDE_INVALID,
                            rule.ruleId());
                }
                if (candidateOverrides.containsKey(cursor)) {
                    cursor = candidateOverrides.get(cursor);
                } else {
                    Optional<RuleVerRow> nextVer = read.findLatestRuleVer(cursor);
                    cursor = nextVer.map(RuleVerRow::overridesRuleId).orElse("");
                    if (cursor.isEmpty()) {
                        cursor = null;
                    }
                }
            }
        }
    }

    List<String> affectedProjectsOf(SetRow set) {
        if (set.kind() == WorkRuleSetKind.PROJECT) {
            return List.of(Objects.requireNonNull(set.projectId(), "project_id"));
        }
        if (set.allProjects()) {
            return read.allProjectIds();
        }
        return read.linkedProjectsOfSet(set.setCode()).stream().map(LinkedSetRow::projectId).toList();
    }

    private Optional<SetSnapshot> snapshotOf(String setCode, Map<String, Optional<SetSnapshot>> snapshots) {
        return snapshots.computeIfAbsent(setCode, code -> read.latestSetRev(code).map(rev -> {
            List<RuleVerRow> rules = read.rulesOfSetRev(code, rev.revNo());
            byte[] bytes = WorkRuleCanonical.setBytes(code, rules.stream().map(WorkRulePlanner::toCanonical).toList());
            return new SetSnapshot(code, rev.revNo(), rev.sha256(), bytes.length, rules.size());
        }));
    }

    static WorkRuleCanonical.RuleEntry toCanonical(RuleVerRow r) {
        return new WorkRuleCanonical.RuleEntry(r.ruleId(), r.verNo(), r.level(), r.role(), r.kindCode(), r.adrRef(),
                r.sourceQuote(), r.overridesRuleId(), r.sortOrder(), r.phases(), r.title(), r.body());
    }

    static boolean sameCanonicalContent(RuleVerRow ver, DraftRow draft) {
        return ver.level() == draft.level()
                && ver.role() == draft.role()
                && Objects.equals(ver.kindCode(), draft.kindCode())
                && Objects.equals(ver.adrRef(), draft.adrRef())
                && Objects.equals(ver.sourceQuote(), draft.sourceQuote())
                && Objects.equals(ver.overridesRuleId(), draft.overridesRuleId())
                && ver.sortOrder() == draft.sortOrder()
                && Objects.equals(ver.phases(), draft.phases())
                && Objects.equals(ver.title(), draft.title())
                && Objects.equals(ver.body(), draft.body());
    }

    static DraftItemView toDraftView(DraftRow d) {
        return new DraftItemView(d.ruleId(), d.setCode(), d.action(), d.level(), d.phases(), d.role(), d.kindCode(),
                d.adrRef(), d.sourceQuote(), d.overridesRuleId(), d.sortOrder(), d.title(), d.body(),
                d.originAuthor(), d.originProposalId(), d.version());
    }
}
