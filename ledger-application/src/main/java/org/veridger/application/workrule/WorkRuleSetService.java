// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.workrule.WorkRuleModels.AffectedProjectRev;
import org.veridger.application.workrule.WorkRuleModels.ProjectLimitStatus;
import org.veridger.application.workrule.WorkRuleModels.RuleSetView;
import org.veridger.application.workrule.WorkRulePlanner.ProjectComposition;
import org.veridger.application.workrule.WorkRulePlanner.SetSnapshot;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.WorkRuleMutationRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.HeadRow;
import org.veridger.database.repository.WorkRuleReadRepository.LinkedSetRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRevRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRow;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.workrule.WorkRuleCanonical;
import org.veridger.domain.workrule.WorkRuleSetCode;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;
import org.veridger.domain.workrule.WorkRuleText;

/**
 * Owner-only management of work-rule sets (shared set lifecycle, project linking/reordering, {@code all_projects}
 * toggling) and new-project work-rule initialization. Every structural change obeys the strict lock order
 * {@code work_rule_lock -> work_rule_set (code asc) -> project_rules_head (project_id asc)} and never pins a
 * {@code project} row after acquiring any work-rule lock.
 */
@Service
@Transactional
public class WorkRuleSetService {

    public record TogglePreview(String setCode, boolean targetAllProjects, int affectedProjectCount,
            boolean limitExceeded, int maxObservedBytes, List<String> exceededProjects,
            List<ProjectLimitStatus> projects) {

        public TogglePreview(String setCode, boolean targetAllProjects, int affectedProjectCount,
                boolean limitExceeded, int maxObservedBytes, @Nullable List<String> exceededProjects,
                @Nullable List<ProjectLimitStatus> projects) {
            this.setCode = setCode;
            this.targetAllProjects = targetAllProjects;
            this.affectedProjectCount = affectedProjectCount;
            this.limitExceeded = limitExceeded;
            this.maxObservedBytes = maxObservedBytes;
            this.exceededProjects = exceededProjects == null ? List.of() : List.copyOf(exceededProjects);
            this.projects = projects == null ? List.of() : List.copyOf(projects);
        }
    }

    private final WorkRuleReadRepository read;
    private final WorkRuleMutationRepository mut;
    private final WorkRulePlanner planner;
    private final ProjectRepository projects;
    private final OwnerAuditWriter audit;
    private final Clock clock;

    WorkRuleSetService(WorkRuleReadRepository read, WorkRuleMutationRepository mut, WorkRulePlanner planner,
            ProjectRepository projects, OwnerAuditWriter audit, Clock clock) {
        this.read = read;
        this.mut = mut;
        this.planner = planner;
        this.projects = projects;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * Initializes the {@code code_namespace} entry, {@code PROJECT} rule set, and initial {@code project_rules_head}
     * inside {@code ProjectService.add}. Must be called AFTER {@code project} has been inserted in the same
     * transaction (never pins {@code project} after acquiring {@code work_rule_lock}).
     */
    public void initializeProjectWorkRules(ProjectId projectId, ProjectCode projectCode) {
        try {
            mut.insertNamespace(projectCode.value(), WorkRuleSetKind.PROJECT);
        } catch (DuplicateKeyException e) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("code " + projectCode.value()), e);
        }
        mut.lockSentinel();
        mut.insertSet(projectCode.value(), WorkRuleSetKind.PROJECT, projectId.value(), projectCode.value(), false);
        ProjectComposition initial = planner.computeProjectComposition(projectId.value());
        if (initial.sets().isEmpty()) {
            mut.insertHead(projectId.value(), 0L, null);
            return;
        }
        planner.requireCompositionWithinLimit(initial);
        Instant now = clock.instant();
        mut.insertProjectRev(projectId.value(), 1L, initial.sha256(), now);
        List<SetSnapshot> sets = initial.sets();
        for (int pos = 0; pos < sets.size(); pos++) {
            SetSnapshot s = sets.get(pos);
            mut.insertProjectRevSet(projectId.value(), 1L, pos, s.setCode(), s.revNo(), s.sha256());
        }
        mut.insertHead(projectId.value(), 1L, initial.sha256());
    }

    /** Creates a new {@code SHARED} rule set. Code shares the namespace with project codes. */
    public RuleSetView addSharedSet(String rawCode, String rawName, OwnerIdentity actor) {
        WorkRuleSetCode code = WorkRuleSetCode.of(rawCode);
        String name = WorkRuleText.requiredSetName(rawName);
        try {
            mut.insertNamespace(code.value(), WorkRuleSetKind.SHARED);
        } catch (DuplicateKeyException e) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("work_rule_set " + code.value()), e);
        }
        mut.insertSet(code.value(), WorkRuleSetKind.SHARED, null, name, false);
        audit.record(actor, OwnerAction.RULE_SET_EDIT, code.value(), "action=add, name=" + name);
        return new RuleSetView(code.value(), WorkRuleSetKind.SHARED, null, name, false, 0L, WorkRuleSetState.ACTIVE,
                0L, null, null, 0);
    }

    /** Renames a {@code SHARED} rule set. */
    public RuleSetView renameSharedSet(String rawCode, String rawName, OwnerIdentity actor) {
        WorkRuleSetCode code = WorkRuleSetCode.of(rawCode);
        String name = WorkRuleText.requiredSetName(rawName);
        if (!mut.lockSet(code.value())) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", code.value()));
        }
        SetRow row = read.findSet(code.value()).orElseThrow();
        if (row.kind() != WorkRuleSetKind.SHARED) {
            throw ValidationException.invalid("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, code.value());
        }
        mut.updateSetName(code.value(), name);
        audit.record(actor, OwnerAction.RULE_SET_EDIT, code.value(), "action=rename, name=" + name);
        return toView(read.findSet(code.value()).orElseThrow());
    }

    /** Retires a {@code SHARED} rule set (refused if PROJECT, linked to any project, or {@code all_projects = 1}). */
    public RuleSetView retireSharedSet(String rawCode, OwnerIdentity actor) {
        WorkRuleSetCode code = WorkRuleSetCode.of(rawCode);
        mut.lockSentinel();
        if (!mut.lockSet(code.value())) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", code.value()));
        }
        SetRow row = read.findSet(code.value()).orElseThrow();
        if (row.kind() != WorkRuleSetKind.SHARED) {
            throw ValidationException.invalid("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, code.value());
        }
        if (row.allProjects() || !read.linkedProjectsOfSet(code.value()).isEmpty()) {
            throw ValidationException.invalid("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, code.value());
        }
        if (row.state() != WorkRuleSetState.RETIRED) {
            mut.updateSetState(code.value(), WorkRuleSetState.RETIRED);
            audit.record(actor, OwnerAction.RULE_SET_EDIT, code.value(), "action=retire");
        }
        return toView(read.findSet(code.value()).orElseThrow());
    }

    /**
     * Links an active, non-global {@code SHARED} set to {@code projectId}. Advances the project head by +1 only when
     * the shared set already has a published revision.
     */
    public Optional<AffectedProjectRev> linkSharedSet(String rawProjectId, String rawSetCode,
            @Nullable Integer sortOrder, OwnerIdentity actor) {
        ProjectId projectId = ProjectId.of(rawProjectId);
        WorkRuleSetCode code = WorkRuleSetCode.of(rawSetCode);
        if (!projects.existsById(projectId)) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", projectId.value()));
        }
        mut.lockSentinel();
        if (!mut.lockSet(code.value())) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", code.value()));
        }
        SetRow set = read.findSet(code.value()).orElseThrow();
        if (set.kind() != WorkRuleSetKind.SHARED || set.allProjects() || set.state() != WorkRuleSetState.ACTIVE) {
            throw ValidationException.invalid("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, code.value());
        }
        if (!mut.lockHead(projectId.value())) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", projectId.value()));
        }
        List<LinkedSetRow> currentLinks = read.linkedSetsOfProject(projectId.value());
        int nextOrder = sortOrder != null ? sortOrder
                : currentLinks.stream().mapToInt(LinkedSetRow::sortOrder).max().orElse(0) + 10;

        boolean inserted = mut.insertSetLink(projectId.value(), code.value(), nextOrder);
        if (!inserted) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY,
                    List.of("work_rule_set_project " + projectId.value() + ":" + code.value()));
        }

        Optional<AffectedProjectRev> bumped = Optional.empty();
        if (read.latestSetRev(code.value()).isPresent()) {
            ProjectComposition after = planner.computeProjectComposition(projectId.value());
            planner.requireCompositionWithinLimit(after);
            bumped = Optional.of(advanceHead(projectId.value(), after, clock.instant()));
        }
        audit.record(actor, OwnerAction.RULE_SET_LINK, projectId.value() + "|" + code.value(),
                "action=link, sort_order=" + nextOrder);
        return bumped;
    }

    /**
     * Unlinks a {@code SHARED} set from {@code projectId}. Advances the project head by +1 whenever the removed set was
     * published (even if the resulting composition becomes empty, recording rev+1 with the empty-composition hash).
     */
    public Optional<AffectedProjectRev> unlinkSharedSet(String rawProjectId, String rawSetCode, OwnerIdentity actor) {
        ProjectId projectId = ProjectId.of(rawProjectId);
        WorkRuleSetCode code = WorkRuleSetCode.of(rawSetCode);
        if (!projects.existsById(projectId)) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", projectId.value()));
        }
        mut.lockSentinel();
        if (!mut.lockSet(code.value())) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", code.value()));
        }
        if (!mut.lockHead(projectId.value())) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", projectId.value()));
        }
        boolean deleted = mut.deleteSetLink(projectId.value(), code.value());
        if (!deleted) {
            throw new LookupException(LookupCode.NOT_FOUND,
                    List.of("work_rule_set_project", projectId.value() + ":" + code.value()));
        }
        Optional<AffectedProjectRev> bumped = Optional.empty();
        if (read.latestSetRev(code.value()).isPresent()) {
            ProjectComposition after = planner.computeProjectComposition(projectId.value());
            bumped = Optional.of(advanceHead(projectId.value(), after, clock.instant()));
        }
        audit.record(actor, OwnerAction.RULE_SET_LINK, projectId.value() + "|" + code.value(), "action=unlink");
        return bumped;
    }

    /**
     * Reorders the linked shared sets of {@code projectId}. Advances the project head by +1 whenever the effective
     * published composition changes.
     */
    public Optional<AffectedProjectRev> reorderLinkedSets(String rawProjectId, @Nullable List<String> orderedSetCodes,
            OwnerIdentity actor) {
        ProjectId projectId = ProjectId.of(rawProjectId);
        if (!projects.existsById(projectId)) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", projectId.value()));
        }
        if (orderedSetCodes == null) {
            throw ValidationException.invalid("set_codes", ValidationReason.REQUIRED);
        }
        Set<String> requested = new LinkedHashSet<>();
        for (String raw : orderedSetCodes) {
            WorkRuleSetCode code = WorkRuleSetCode.of(raw);
            if (!requested.add(code.value())) {
                throw ValidationException.invalid("set_codes", ValidationReason.LISTED_TWICE, code.value());
            }
        }
        mut.lockSentinel();
        TreeSet<String> sortedToLock = new TreeSet<>(WorkRuleCanonical.BYTE_ORDER);
        sortedToLock.addAll(requested);
        for (String code : sortedToLock) {
            if (!mut.lockSet(code)) {
                throw new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", code));
            }
        }
        if (!mut.lockHead(projectId.value())) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", projectId.value()));
        }
        List<LinkedSetRow> existing = read.linkedSetsOfProject(projectId.value());
        Set<String> existingCodes = new LinkedHashSet<>();
        for (LinkedSetRow link : existing) {
            existingCodes.add(link.setCode());
        }
        if (!Objects.equals(existingCodes, requested)) {
            throw ValidationException.invalid("set_codes", ValidationReason.UNKNOWN_VALUE,
                    String.join(",", requested));
        }

        ProjectComposition before = planner.computeProjectComposition(projectId.value());
        int order = 10;
        for (String code : requested) {
            mut.updateSetLinkOrder(projectId.value(), code, order);
            order += 10;
        }
        ProjectComposition after = planner.computeProjectComposition(projectId.value());
        Optional<AffectedProjectRev> bumped = Optional.empty();
        if (!Objects.equals(before.sha256(), after.sha256())) {
            bumped = Optional.of(advanceHead(projectId.value(), after, clock.instant()));
        }
        audit.record(actor, OwnerAction.RULE_SET_LINK, projectId.value(),
                "action=reorder, order=" + String.join(",", requested));
        return bumped;
    }

    /** Previews the affected projects and byte-limit impact of toggling {@code all_projects} on a shared set. */
    @Transactional(readOnly = true)
    public TogglePreview previewAllProjectsToggle(String rawSetCode, boolean targetAllProjects) {
        WorkRuleSetCode code = WorkRuleSetCode.of(rawSetCode);
        SetRow set = read.findSet(code.value())
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", code.value())));
        if (set.kind() != WorkRuleSetKind.SHARED || set.state() != WorkRuleSetState.ACTIVE) {
            throw ValidationException.invalid("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, code.value());
        }
        List<String> allProjects = read.allProjectIds();
        Map<String, @Nullable SetSnapshot> cache = new HashMap<>();
        Set<String> addGlobal = targetAllProjects ? Set.of(code.value()) : Set.of();
        Set<String> removeGlobal = targetAllProjects ? Set.of() : Set.of(code.value());

        int maxBytes = 0;
        List<String> exceeded = new ArrayList<>();
        if (targetAllProjects) {
            int globalBytes = planner.computeGlobalOnlyBytes(cache, addGlobal, removeGlobal);
            maxBytes = Math.max(maxBytes, globalBytes);
            if (globalBytes > WorkRuleText.MAX_CANONICAL_BYTES) {
                exceeded.add("ALL_PROJECTS");
            }
        }
        List<ProjectLimitStatus> statuses = new ArrayList<>(allProjects.size());
        for (String pid : allProjects) {
            ProjectComposition comp = planner.computeProjectComposition(pid, cache, addGlobal, removeGlobal, null);
            boolean over = comp.totalCanonicalBytes() > WorkRuleText.MAX_CANONICAL_BYTES;
            maxBytes = Math.max(maxBytes, comp.totalCanonicalBytes());
            statuses.add(new ProjectLimitStatus(pid, comp.sets().size(), comp.totalCanonicalBytes(), over));
            if (over) {
                exceeded.add(pid);
            }
        }
        return new TogglePreview(code.value(), targetAllProjects, allProjects.size(), !exceeded.isEmpty(), maxBytes,
                exceeded, statuses);
    }

    /**
     * Toggles {@code all_projects} on an active {@code SHARED} set. Switching 0 -> 1 removes explicit project links of
     * that set (so it enters each composition once), checks canonical byte limits across all projects and the
     * global-only set even when 0 projects exist, and bumps every affected project head when the set is published.
     */
    public List<AffectedProjectRev> setAllProjects(String rawSetCode, boolean allProjects, @Nullable String rawReason,
            OwnerIdentity actor) {
        WorkRuleSetCode code = WorkRuleSetCode.of(rawSetCode);
        String reason = WorkRuleText.requiredReason("reason", rawReason);
        mut.lockSentinel();
        if (!mut.lockSet(code.value())) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", code.value()));
        }
        SetRow set = read.findSet(code.value()).orElseThrow();
        if (set.kind() != WorkRuleSetKind.SHARED || set.state() != WorkRuleSetState.ACTIVE) {
            throw ValidationException.invalid("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, code.value());
        }
        if (set.allProjects() == allProjects) {
            return List.of();
        }
        boolean published = read.latestSetRev(code.value()).isPresent();
        List<String> projectIds = read.allProjectIds();
        Map<String, @Nullable SetSnapshot> cache = new HashMap<>();

        if (allProjects) {
            int globalBytes = planner.computeGlobalOnlyBytes(cache, Set.of(code.value()), Set.of());
            if (globalBytes > WorkRuleText.MAX_CANONICAL_BYTES) {
                throw new ConflictException(ConflictCode.RULES_LIMIT,
                        List.of(code.value(), Integer.toString(globalBytes),
                                Integer.toString(WorkRuleText.MAX_CANONICAL_BYTES)));
            }
            for (String pid : projectIds) {
                ProjectComposition candidate = planner.computeProjectComposition(pid, cache, Set.of(code.value()),
                        Set.of(), null);
                planner.requireCompositionWithinLimit(candidate);
            }
            mut.deleteAllLinksOfSet(code.value());
        }

        mut.updateSetAllProjects(code.value(), allProjects);

        List<AffectedProjectRev> bumped = new ArrayList<>();
        if (published) {
            Instant now = clock.instant();
            for (String pid : projectIds) {
                mut.lockHead(pid);
                HeadRow head = read.findHead(pid).orElseThrow();
                ProjectComposition after = planner.computeProjectComposition(pid, cache, Set.of(), Set.of(), null);
                if (head.revNo() == 0 || !Objects.equals(head.sha256(), after.sha256())) {
                    bumped.add(advanceHead(pid, after, now));
                }
            }
        }
        audit.record(actor, OwnerAction.RULE_SET_EDIT, code.value(),
                "action=all_projects, value=" + allProjects + ", reason=" + reason);
        return List.copyOf(bumped);
    }

    AffectedProjectRev advanceHead(String projectId, ProjectComposition after, Instant now) {
        HeadRow head = read.findHead(projectId).orElseThrow();
        long nextRev = head.revNo() + 1;
        mut.insertProjectRev(projectId, nextRev, after.sha256(), now);
        List<SetSnapshot> sets = after.sets();
        for (int pos = 0; pos < sets.size(); pos++) {
            SetSnapshot s = sets.get(pos);
            mut.insertProjectRevSet(projectId, nextRev, pos, s.setCode(), s.revNo(), s.sha256());
        }
        mut.updateHead(projectId, nextRev, after.sha256());
        return new AffectedProjectRev(projectId, nextRev, after.sha256());
    }

    private RuleSetView toView(SetRow s) {
        Optional<SetRevRow> latest = read.latestSetRev(s.setCode());
        int linkedCount = s.kind() == WorkRuleSetKind.SHARED ? read.linkedProjectsOfSet(s.setCode()).size() : 1;
        Long revNo = latest.isPresent() ? latest.orElseThrow().revNo() : null;
        String sha = latest.isPresent() ? latest.orElseThrow().sha256() : null;
        return new RuleSetView(s.setCode(), s.kind(), s.projectId(), s.name(), s.allProjects(), s.draftRev(),
                s.state(), s.version(), revNo, sha, linkedCount);
    }
}
