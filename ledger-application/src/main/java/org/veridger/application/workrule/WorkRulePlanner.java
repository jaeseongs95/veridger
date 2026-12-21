// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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
class WorkRulePlanner {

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

    record SetSnapshot(String setCode, long revNo, String sha256, int canonicalBytes) {

        WorkRuleCanonical.SetEntry entry() {
            return new WorkRuleCanonical.SetEntry(setCode, revNo, sha256);
        }
    }

    record ProjectComposition(String projectId, List<SetSnapshot> sets, String sha256, int totalCanonicalBytes) {
    }

    record PublishPlan(SetRow set, long nextRevNo, String setSha256, int setCanonicalBytes, boolean noChange,
            List<RuleEntry> activeRules, List<String> retiredRuleIds, DraftDiff diff,
            List<ProjectComposition> affectedCompositions, List<ProjectLimitStatus> limitStatuses,
            List<String> exceededProjects, boolean globalLimitExceeded, int maxObservedBytes) {

        boolean limitExceeded() {
            return activeRules.size() > WorkRuleText.MAX_ACTIVE_RULES_PER_SET
                    || globalLimitExceeded
                    || !exceededProjects.isEmpty();
        }

        PublishPreview preview() {
            return new PublishPreview(set.setCode(), set.draftRev(), noChange, activeRules.size(),
                    WorkRuleText.MAX_ACTIVE_RULES_PER_SET, WorkRuleText.MAX_CANONICAL_BYTES, maxObservedBytes,
                    limitExceeded(), diff, limitStatuses, exceededProjects);
        }
    }

    private final WorkRuleReadRepository read;

    WorkRulePlanner(WorkRuleReadRepository read) {
        this.read = read;
    }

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

        Map<String, SetSnapshot> overrideSnapshots = Map.of(setCode,
                new SetSnapshot(setCode, nextRevNo, setSha, setBytes.length));
        List<String> affectedProjectIds = affectedProjectsOf(set);

        Map<String, @Nullable SetSnapshot> snapshotCache = new HashMap<>();
        snapshotCache.put(setCode, overrideSnapshots.get(setCode));

        List<ProjectComposition> compositions = new ArrayList<>(affectedProjectIds.size());
        List<ProjectLimitStatus> statuses = new ArrayList<>(affectedProjectIds.size());
        List<String> exceeded = new ArrayList<>();
        int maxBytes = 0;

        if (set.allProjects()) {
            int globalBytes = computeGlobalOnlyBytes(snapshotCache, Set.of(), Set.of());
            maxBytes = Math.max(maxBytes, globalBytes);
            if (globalBytes > WorkRuleText.MAX_CANONICAL_BYTES) {
                exceeded.add("ALL_PROJECTS");
            }
        }
        boolean globalExceeded = set.allProjects() && maxBytes > WorkRuleText.MAX_CANONICAL_BYTES;

        for (String projectId : affectedProjectIds) {
            ProjectComposition comp = computeProjectComposition(projectId, snapshotCache, Set.of(), Set.of(), null);
            compositions.add(comp);
            int totalRules = countRulesInComposition(comp, setCode, sortedActive.size());
            boolean over = comp.totalCanonicalBytes() > WorkRuleText.MAX_CANONICAL_BYTES;
            maxBytes = Math.max(maxBytes, comp.totalCanonicalBytes());
            statuses.add(new ProjectLimitStatus(projectId, totalRules, comp.totalCanonicalBytes(), over));
            if (over) {
                exceeded.add(projectId);
            }
        }

        return new PublishPlan(set, nextRevNo, setSha, setBytes.length, noChange, List.copyOf(sortedActive),
                List.copyOf(retiredIds), new DraftDiff(diffAdded, diffChanged, diffRetired), List.copyOf(compositions),
                List.copyOf(statuses), List.copyOf(exceeded), globalExceeded, maxBytes);
    }

    /** Computes the current published composition for {@code projectId} using current DB state. */
    ProjectComposition computeProjectComposition(String projectId) {
        return computeProjectComposition(projectId, new HashMap<>(), Set.of(), Set.of(), null);
    }

    /**
     * Computes a project's effective published composition with optional structural overrides (for previewing or
     * applying link/unlink/reorder/all-projects changes).
     */
    ProjectComposition computeProjectComposition(String projectId, Map<String, @Nullable SetSnapshot> snapshotCache,
            Set<String> addGlobalSets, Set<String> removeGlobalSets, @Nullable List<LinkedSetRow> overrideLinks) {
        List<SetRow> allGlobal = read.listAllProjectsSets();
        List<String> globalCodes = new ArrayList<>();
        for (SetRow row : allGlobal) {
            if (!removeGlobalSets.contains(row.setCode())) {
                globalCodes.add(row.setCode());
            }
        }
        for (String added : addGlobalSets) {
            if (!globalCodes.contains(added)) {
                globalCodes.add(added);
            }
        }
        globalCodes.sort(WorkRuleCanonical.BYTE_ORDER);

        Set<String> seen = new HashSet<>();
        List<SetSnapshot> ordered = new ArrayList<>();
        for (String code : globalCodes) {
            if (seen.add(code)) {
                snapshotOf(code, snapshotCache).ifPresent(ordered::add);
            }
        }

        List<LinkedSetRow> linked = overrideLinks != null ? overrideLinks : read.linkedSetsOfProject(projectId);
        List<LinkedSetRow> sortedLinked = new ArrayList<>(linked);
        sortedLinked.sort(Comparator.comparingInt(LinkedSetRow::sortOrder)
                .thenComparing(LinkedSetRow::setCode, WorkRuleCanonical.BYTE_ORDER));
        for (LinkedSetRow link : sortedLinked) {
            if (!seen.contains(link.setCode())) {
                Optional<SetRow> set = read.findSet(link.setCode());
                if (set.isPresent() && set.orElseThrow().state() == WorkRuleSetState.ACTIVE
                        && seen.add(link.setCode())) {
                    snapshotOf(link.setCode(), snapshotCache).ifPresent(ordered::add);
                }
            }
        }

        Optional<SetRow> projectSet = read.findProjectSet(projectId);
        if (projectSet.isPresent() && seen.add(projectSet.orElseThrow().setCode())) {
            snapshotOf(projectSet.orElseThrow().setCode(), snapshotCache).ifPresent(ordered::add);
        }

        byte[] projBytes = WorkRuleCanonical.projectBytes(projectId,
                ordered.stream().map(SetSnapshot::entry).toList());
        String projSha = Sha256.ofBytes(projBytes).hex();
        int totalBytes = projBytes.length + ordered.stream().mapToInt(SetSnapshot::canonicalBytes).sum();
        return new ProjectComposition(projectId, List.copyOf(ordered), projSha, totalBytes);
    }

    /** Computes canonical byte sum of published {@code all_projects = 1} sets alone (for 0-project limit check). */
    int computeGlobalOnlyBytes(Map<String, @Nullable SetSnapshot> snapshotCache, Set<String> addGlobalSets,
            Set<String> removeGlobalSets) {
        List<String> globalCodes = new ArrayList<>();
        for (SetRow row : read.listAllProjectsSets()) {
            if (!removeGlobalSets.contains(row.setCode())) {
                globalCodes.add(row.setCode());
            }
        }
        for (String added : addGlobalSets) {
            if (!globalCodes.contains(added)) {
                globalCodes.add(added);
            }
        }
        globalCodes.sort(WorkRuleCanonical.BYTE_ORDER);
        int sum = 0;
        for (String code : globalCodes) {
            sum += snapshotOf(code, snapshotCache).map(SetSnapshot::canonicalBytes).orElse(0);
        }
        return sum;
    }

    /** Throws {@link ConflictException} {@code RULES_LIMIT} if any count or byte limit is exceeded. */
    void requireWithinLimits(PublishPlan plan) {
        if (plan.activeRules().size() > WorkRuleText.MAX_ACTIVE_RULES_PER_SET) {
            throw new ConflictException(ConflictCode.RULES_LIMIT,
                    List.of(plan.set().setCode(), Integer.toString(plan.activeRules().size()),
                            Integer.toString(WorkRuleText.MAX_ACTIVE_RULES_PER_SET)));
        }
        if (plan.globalLimitExceeded() || !plan.exceededProjects().isEmpty()) {
            String target = plan.exceededProjects().isEmpty() ? plan.set().setCode()
                    : String.join(", ", plan.exceededProjects());
            throw new ConflictException(ConflictCode.RULES_LIMIT,
                    List.of(target, Integer.toString(plan.maxObservedBytes()),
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

    Optional<SetSnapshot> snapshotOf(String setCode, Map<String, @Nullable SetSnapshot> cache) {
        if (cache.containsKey(setCode)) {
            return Optional.ofNullable(cache.get(setCode));
        }
        Optional<SetRevRow> latest = read.latestSetRev(setCode);
        if (latest.isEmpty()) {
            cache.put(setCode, null);
            return Optional.empty();
        }
        SetRevRow rev = latest.orElseThrow();
        List<RuleVerRow> rules = read.rulesOfSetRev(setCode, rev.revNo());
        byte[] bytes = WorkRuleCanonical.setBytes(setCode, rules.stream().map(WorkRulePlanner::toCanonical).toList());
        SetSnapshot snap = new SetSnapshot(setCode, rev.revNo(), rev.sha256(), bytes.length);
        cache.put(setCode, snap);
        return Optional.of(snap);
    }

    private int countRulesInComposition(ProjectComposition comp, String overrideSetCode, int overrideCount) {
        int total = 0;
        for (SetSnapshot snap : comp.sets()) {
            if (Objects.equals(snap.setCode(), overrideSetCode)) {
                total += overrideCount;
            } else {
                total += read.rulesOfSetRev(snap.setCode(), snap.revNo()).size();
            }
        }
        return total;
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
