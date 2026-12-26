// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.write.ConsoleMilestoneHistory;
import org.veridger.application.write.FieldsInput;
import org.veridger.application.write.ReopenedMilestones;
import org.veridger.application.write.Rows;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.MilestoneItemView;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.EntityId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.MilestoneIds;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Patch;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.VisibleText;

/**
 * Application service for unified milestones, readiness summaries, item links, and owner lifecycle transitions.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class MilestoneService {

    /**
     * Maximum number of milestones accepted in a single bulk status transition.
     *
     * <p>What the limit guarantees against the request size limit of the admin web (64 KB by default): a milestone
     * identifier is either a UUID (every milestone made by the console or by an author) or a composite that the schema
     * migration of the milestones made from a project ({@code [A-Za-z0-9_-]}, at most 64 characters) and the name of an
     * older milestone record (at most 100 characters), {@code msc:<project>:<name>}. Percent-encoded as a browser sends a
     * form, the widest such identifier, with a name of 100 four-byte characters, is 1,273 bytes, and 50 of them, each
     * with its version, and the other fields of the form take about 65,200 of the 65,536 bytes, so the widest selection fits the
     * default limit. The 200-character check of an identifier is not that budget: an identifier of 200 four-byte characters
     * would take 2,400 bytes encoded, so 50 of them would not fit, but no stored milestone has one (such a request is refused
     * as too large, as any request above the limit is). An owner who sets a smaller request limit narrows this guarantee.
     */
    public static final int MAX_BULK_STATUS = 50;

    /** The length of {@code milestone.id} ({@code VARCHAR(200)}), in characters (code points) as the database counts them. */
    private static final int MAX_BLOCKED_SUMMARY_ITEMS = 5;

    private static final String EXPECTED_VERSION = "expected_version";

    /** A milestone; {@code sortOrder} is its place in the order of its project (a larger value is a later milestone). */
    public record Milestone(String id, String name, @Nullable String description, MilestoneStatus status,
            long sortOrder) {}

    /** One issue, specification, task or criterion of a milestone workspace page. */
    public record Item(String id, String title, String state, @Nullable String severity) {}

    /** The items of one page of a milestone, and how many the milestone has in that view. */
    public record MilestoneItems(List<Item> items, long total) {}

    /** An item that may be linked to a milestone, and whether it is linked to it already. */
    public record LinkCandidate(String id, String title, String state, boolean linked) {}

    /**
     * The readiness of one milestone as the console shows it: the counts of its open and linked items and of its release
     * criteria, the criteria that are neither met, not met nor awaiting verification, and the readiness state they make. The
     * {@code unverified} counts are the items that were rejected, merged or cancelled, which the state takes as done.
     * {@code testsTotal} and {@code testsUnmet} count the linked test cases of a project whose test gate is on, and are zero for
     * any other project, whose tests keep no milestone from being closed. {@code version} is what a change of the milestone that
     * is decided on these values names. The screens and the overview read this, not the row of the repository.
     */
    public record Readiness(String id, String name, @Nullable String description, MilestoneStatus status,
            long openIssues, long totalIssues, long openSpecs, long totalSpecs, long openTasks, long totalTasks,
            long criteriaTotal, long criteriaMet, long criteriaNotMet, long criteriaAwaitingVerification,
            long criteriaRemaining, MilestoneReadinessState readinessState, long sortOrder, long testsUnmet,
            long testsTotal, long unverifiedIssues, long unverifiedSpecs, long unverifiedTasks, long version) {

        public Readiness(String id, String name, @Nullable String description, MilestoneStatus status,
                long openIssues, long totalIssues, long openSpecs, long totalSpecs, long openTasks, long totalTasks,
                long criteriaTotal, long criteriaMet, long criteriaNotMet, long criteriaAwaitingVerification,
                long criteriaRemaining, MilestoneReadinessState readinessState, long sortOrder) {
            this(id, name, description, status, openIssues, totalIssues, openSpecs, totalSpecs, openTasks, totalTasks,
                    criteriaTotal, criteriaMet, criteriaNotMet, criteriaAwaitingVerification, criteriaRemaining,
                    readinessState, sortOrder, 0L, 0L, 0L, 0L, 0L, 0L);
        }

        /** The items that count as done although nobody verified them. */
        public long closedUnverified() {
            return unverifiedIssues + unverifiedSpecs + unverifiedTasks;
        }

        /** The release criteria that are not met yet, whatever their state. */
        public long openCriteria() {
            return criteriaTotal - criteriaMet;
        }

        /** Everything the readiness counts: items, release criteria and, with the test gate, linked test cases. */
        public long total() {
            return totalIssues + totalSpecs + totalTasks + criteriaTotal + testsTotal;
        }

        /** What still has to be done, of {@link #total}. */
        public long remaining() {
            return openIssues + openSpecs + openTasks + openCriteria() + testsUnmet;
        }

        /** What is done, of {@link #total}. */
        public long done() {
            return total() - remaining();
        }

        /** Whether archiving takes release criteria out of the attention list: those that are not met or await verification. */
        public boolean hidesCriteria() {
            return criteriaNotMet > 0 || criteriaAwaitingVerification > 0;
        }

        static Readiness of(MilestoneRepository.Readiness row) {
            return new Readiness(row.id(), row.name(), row.description(), row.status(), row.openIssues(),
                    row.totalIssues(), row.openSpecs(), row.totalSpecs(), row.openTasks(), row.totalTasks(),
                    row.criteriaTotal(), row.criteriaMet(), row.criteriaNotMet(), row.criteriaAwaitingVerification(),
                    row.criteriaRemaining(), row.readinessState(), row.sortOrder(), row.testsUnmet(),
                    row.testsTotal(), row.unverifiedIssues(), row.unverifiedSpecs(), row.unverifiedTasks(), row.version());
        }
    }

    /** A milestone that a caller changes, and the version it had when the caller read it. */
    public record ReadMilestone(@Nullable String milestoneId, @Nullable Long version) {}

    public record BulkStatusResult(MilestoneStatus status, List<String> changed, int unchangedCount) {}

    public record ItemForm(@Nullable String operationKey, @Nullable String id, @Nullable String title,
            @Nullable String category, @Nullable String severity, @Nullable String symptom,
            @Nullable String rootCause, @Nullable String summary, @Nullable String acceptanceCriteria,
            @Nullable String purpose, @Nullable String successCondition, @Nullable String goal,
            @Nullable String code, @Nullable String criterionText, @Nullable String reason) {
        private FieldsInput fields(String project, @Nullable String milestoneName) {
            return new FieldsInput(Patch.set(project), null, FieldsInput.text(title), FieldsInput.text(category),
                    FieldsInput.text(severity), FieldsInput.text(symptom), FieldsInput.text(rootCause),
                    FieldsInput.text(summary), FieldsInput.text(acceptanceCriteria), null, null,
                    FieldsInput.text(purpose), FieldsInput.text(successCondition), null, null,
                    FieldsInput.text(milestoneName), FieldsInput.text(goal), FieldsInput.text(code),
                    FieldsInput.text(criterionText));
        }
    }

    public record ItemRef(HistoryEntity entity, String id) {}

    /**
     * A change of one milestone by an author. {@code milestoneId} names an existing milestone (then {@code name} is its new
     * name, if any); without it {@code name} is the current name, or the name of the milestone to create. {@code move} moves
     * the milestone in the order of its project, or is null. {@code expectedVersion} is the version that the author read: a
     * change that gives a name, a description or a move to an existing milestone needs it, a change of links alone does not.
     */
    public record Change(String projectId, @Nullable String milestoneId, @Nullable String name, boolean create,
            @Nullable String description, @Nullable Move move, Set<ItemRef> linked, Set<ItemRef> unlinked,
            @Nullable Long expectedVersion) {

        /** Whether the change is one of the milestone itself and not only of its links. */
        boolean editsMilestone() {
            return (milestoneId != null && name != null) || description != null || move != null;
        }
    }

    /**
     * A move in the order of a project (ascending: the first milestone has sort order 1): directly before or after another
     * milestone of the project, by its id, or to the first or the last place.
     */
    public record Move(@Nullable String beforeId, @Nullable String afterId, @Nullable String to) {

        public static final String FIRST = "first";
        public static final String LAST = "last";

        /**
         * The move given by at most one of the three fields, or null when none is given.
         *
         * @throws ValidationException when more than one is given, when an id breaks the rule of a milestone id or when
         *         {@code to} is neither {@code first} nor {@code last}
         */
        public static @Nullable Move of(@Nullable String beforeId, @Nullable String afterId, @Nullable String to) {
            int given = (beforeId == null ? 0 : 1) + (afterId == null ? 0 : 1) + (to == null ? 0 : 1);
            if (given == 0) {
                return null;
            }
            if (given > 1) {
                throw ValidationException.invalid("move_to", ValidationReason.MUST_BE_EXACTLY_ONE_OF,
                        "move_before_id, move_after_id", "move_to");
            }
            if (to != null && !FIRST.equals(to) && !LAST.equals(to)) {
                throw ValidationException.invalid("move_to", ValidationReason.UNKNOWN_VALUE, List.of(FIRST, LAST), to);
            }
            return new Move(beforeId == null ? null : MilestoneIds.required("move_before_id", beforeId),
                    afterId == null ? null : MilestoneIds.required("move_after_id", afterId), to);
        }

        /** The field that names the other milestone, or null for a move to the first or the last place. */
        @Nullable String anchorField() {
            return beforeId != null ? "move_before_id" : afterId != null ? "move_after_id" : null;
        }

        @Nullable String anchorId() {
            return beforeId != null ? beforeId : afterId;
        }

        /** The move as the history states it: {@code before <id>}, {@code after <id>}, {@code first} or {@code last}. */
        @Nullable String position() {
            return beforeId != null ? "before " + beforeId : afterId != null ? "after " + afterId : to;
        }
    }

    /**
     * What a change did: the milestone, its place in the order of its project and its version afterwards, the links it changed,
     * and the changes of the milestone itself for its history row (empty when the milestone itself did not change).
     */
    public record Outcome(String id, String name, boolean created, long sortOrder, long version, List<ItemRef> linked,
            List<ItemRef> unlinked, ChangeSet changes) {}

    private final ProjectPinner projectPinner;
    private final MilestoneRepository milestones;
    private final EntityLookupRepository lookup;
    private final SaveService saves;
    private final OwnerAuditWriter audit;
    private final ConsoleMilestoneHistory linkHistory;
    private final TestRunRepository testRuns;
    private final ReopenedMilestones reopened;

    @Transactional(readOnly = true)
    public List<Milestone> list(String project) {
        return list(project, false);
    }

    @Transactional(readOnly = true)
    public List<Milestone> list(String project, boolean includeInactive) {
        return milestones.list(List.of(ProjectId.of(project).value()), includeInactive).stream()
                .map(row -> new Milestone(row.id(), row.name(), row.description(), row.status(), row.sortOrder()))
                .toList();
    }

    /** Milestone names indexed by milestone id across all valid projects in {@code projects} (batch query). */
    @Transactional(readOnly = true)
    public Map<String, String> namesByIdForProjects(@Nullable Collection<String> projects, boolean includeInactive) {
        if (projects == null || projects.isEmpty()) {
            return Map.of();
        }
        Set<String> valid = new LinkedHashSet<>();
        for (String project : projects) {
            if (!VisibleText.token(project).isEmpty()) {
                valid.add(ProjectId.of(project).value());
            }
        }
        if (valid.isEmpty()) {
            return Map.of();
        }
        Map<String, String> names = new LinkedHashMap<>();
        for (MilestoneRepository.Entry row : milestones.list(valid, includeInactive)) {
            names.put(row.id(), row.name());
        }
        return Map.copyOf(names);
    }

    @Transactional(readOnly = true)
    public List<Readiness> readiness(String project, boolean includeInactive) {
        return milestones.readiness(ProjectId.of(project).value(), includeInactive).stream().map(Readiness::of).toList();
    }

    /**
     * The items of {@code kind} of a milestone that {@code view} shows and whose id or title contains {@code contains} (null:
     * every one), after the first {@code skipped}, at most {@code limit}: open ones first, the most severe issues first.
     */
    @Transactional(readOnly = true)
    public MilestoneItems items(String rawProject, String milestoneId, HistoryEntity kind, MilestoneItemView view,
            @Nullable String contains, long skipped, int limit) {
        ProjectId project = ProjectId.of(rawProject);
        var milestone = requireMilestoneId(project, milestoneId);
        var page = milestones.itemPage(project.value(), milestone.id(), kind, view, contains, skipped, limit);
        return new MilestoneItems(page.items().stream()
                .map(row -> new Item(row.id(), row.title(), row.state(), row.severity())).toList(), page.total());
    }

    /** The items of {@code kind} of the project whose id or title contains {@code contains}, to link one to the milestone. */
    @Transactional(readOnly = true)
    public List<LinkCandidate> linkCandidates(String rawProject, String milestoneId, HistoryEntity kind, String contains,
            int limit) {
        requireLinkableKind(kind);
        ProjectId project = ProjectId.of(rawProject);
        var milestone = requireMilestoneId(project, milestoneId);
        return milestones.linkCandidates(project.value(), milestone.id(), kind, contains, limit).stream()
                .map(row -> new LinkCandidate(row.id(), row.title(), row.state(), row.linked())).toList();
    }

    public void changeItemLink(String rawProject, String milestoneId, HistoryEntity kind, @Nullable String id,
            boolean attach) {
        requireLinkableKind(kind);
        ProjectId project = ProjectId.of(rawProject);
        projectPinner.pin(project);
        var milestone = requireMilestoneId(project, milestoneId);
        if (attach) {
            requireActiveForWork(milestone);
        }
        if (id == null || VisibleText.isBlank("id", id)) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED);
        }
        String canonicalId = lookup.findAny(Set.of(id)).stream()
                .filter(row -> row.entity() == kind && Objects.equals(project.value(), row.row().projectId()))
                .map(row -> row.row().id()).findFirst()
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of(kind.token(), id)));
        changeLink(project, kind, canonicalId, milestone, attach);
    }

    /** Attaches or detaches an issue, spec, or task from a milestone by name (used in Admin Web detail panels). */
    public void changeItemMilestone(HistoryEntity kind, String rawItemId, String rawName, boolean attach) {
        requireLinkableKind(kind);
        String validatedId = kind == HistoryEntity.ISSUE ? IssueId.of(rawItemId).value() : EntityId.of(rawItemId).value();
        var item = lookup.findAny(Set.of(validatedId)).stream()
                .filter(row -> row.entity() == kind && Objects.equals(validatedId, row.row().id()))
                .findFirst()
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of(kind.token(), rawItemId)));
        if (item.row().projectId() == null) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of(kind.token(), rawItemId));
        }
        ProjectId project = ProjectId.of(item.row().projectId());
        String name = TextRule.MILESTONE_NAME.required(rawName);
        projectPinner.pin(project);
        requireStillIn(project, kind, validatedId);
        var milestone = requireMilestone(project, name);
        if (attach) {
            requireActiveForWork(milestone);
        }
        changeLink(project, kind, item.row().id(), milestone, attach);
    }

    /** Links or unlinks the item and, when the link changed, records it in the history of the item. */
    private void changeLink(ProjectId project, HistoryEntity kind, String itemId, MilestoneRepository.Stored milestone,
            boolean attach) {
        boolean changed = attach ? milestones.linkItem(project.value(), kind, itemId, milestone.id())
                : milestones.unlinkItem(project.value(), kind, itemId, milestone.id());
        if (changed) {
            linkHistory.record(project.value(), kind, itemId, milestone.id(), milestone.name(), attach);
        }
    }

    /** Creates an item or release gate inside an active milestone from the owner console. */
    public void createItem(OwnerIdentity owner, String project, String milestoneId, HistoryEntity kind, ItemForm form) {
        var milestone = requireMilestoneId(ProjectId.of(project), milestoneId);
        requireActiveForWork(milestone);
        String operationKey = FormOperationKey.required(form.operationKey());
        if (kind == HistoryEntity.CRITERION) {
            saves.createForMilestone(owner, new SaveCommand(operationKey, kind.token(), form.id(), 0L,
                    form.fields(project, milestone.name()), form.reason(), null), milestone.name());
            return;
        }
        saves.createForMilestone(owner, new SaveCommand(operationKey, kind.token(), form.id(), 0L,
                form.fields(project, null), form.reason(), milestone.name()), milestone.name());
    }

    /** Adds a milestone from the owner console, last in the order of the project, with a history row of the milestone. */
    public void add(@Nullable String rawProject, @Nullable String rawName, @Nullable String rawDescription) {
        ProjectId project = ProjectId.of(rawProject);
        String name = TextRule.MILESTONE_NAME.required(rawName);
        String description = TextRule.MILESTONE_DESCRIPTION.optional(rawDescription);
        projectPinner.pin(project);
        requireAvailableName(project, name);
        String id = UUID.randomUUID().toString();
        long sortOrder = milestones.insert(project.value(), id, name, description);
        testRuns.ensureSummary(project.value(), id);
        linkHistory.recordMilestone(project.value(), id, HistoryOp.CREATE, ChangeSet.empty().with("name", null, name)
                .withIfChanged("description", null, description).with("sort_order", null, Long.toString(sortOrder)));
    }

    /**
     * Renames the milestone that the owner read or changes its description from the owner console; a change is a history row
     * of the milestone.
     *
     * @throws ConflictException VERSION_CONFLICT when the milestone changed since it was read
     */
    public void update(@Nullable String rawProject, ReadMilestone read, @Nullable String rawName, @Nullable String rawDescription) {
        ProjectId project = ProjectId.of(rawProject);
        String milestoneId = MilestoneIds.required(read.milestoneId());
        String name = TextRule.MILESTONE_NAME.required(rawName);
        String description = TextRule.MILESTONE_DESCRIPTION.optional(rawDescription);
        projectPinner.pin(project);
        MilestoneRepository.Stored current = requireMilestoneId(project, milestoneId);
        requireVersion("version", read.version(), current);
        if (!Objects.equals(name, current.name())) {
            requireAvailableName(project, name);
        }
        ChangeSet changes = ChangeSet.empty().withIfChanged("name", current.name(), name)
                .withIfChanged("description", current.description(), description);
        if (!changes.isEmpty()) {
            linkHistory.holdNumbers();
            milestones.update(project.value(), milestoneId, name, description);
            linkHistory.recordMilestone(project.value(), milestoneId, HistoryOp.EDIT, changes);
        }
    }

    /**
     * Transitions a single milestone's lifecycle status ({@code ACTIVE}, {@code CLOSED}, {@code ARCHIVED}) as
     * {@link #changeStatuses} does, enforcing the readiness guard unless {@code force} is {@code true} or {@code target} is
     * {@code ACTIVE}.
     */
    public boolean changeStatus(String rawProject, ReadMilestone read, MilestoneStatus target, boolean force,
            OwnerIdentity actor) {
        String canonicalId = MilestoneIds.required("milestone_id", read.milestoneId());
        return !changeStatuses(rawProject, List.of(new ReadMilestone(canonicalId, read.version())), target, force, actor)
                .changed().isEmpty();
    }

    /**
     * Atomically transitions up to {@value #MAX_BULK_STATUS} milestones in one project under a single Tier-1 project
     * pin, recording one {@code owner_audit} row per milestone whose status actually changed. When one of them changed since
     * the owner read it, none is changed.
     *
     * <p>The readiness check under the Tier-1 project lock is an operational guardrail for owner lifecycle transitions;
     * concurrent issue, specification, or task state transitions do not take the Tier-1 project lock.
     *
     * @throws ConflictException VERSION_CONFLICT when one of the milestones changed since it was read, also when it has the
     *         status {@code target} now
     */
    public BulkStatusResult changeStatuses(String rawProject, @Nullable List<ReadMilestone> read, MilestoneStatus target,
            boolean force, OwnerIdentity actor) {
        Objects.requireNonNull(target);
        Objects.requireNonNull(actor);
        ProjectId project = ProjectId.of(rawProject);
        if (read == null || read.isEmpty() || read.size() > MAX_BULK_STATUS) {
            throw ValidationException.invalid("milestone_ids", ValidationReason.MUST_HOLD_ITEMS, "1",
                    String.valueOf(MAX_BULK_STATUS));
        }
        Map<String, Set<@Nullable Long>> versionsById = new TreeMap<>();
        for (ReadMilestone milestone : read) {
            versionsById.computeIfAbsent(MilestoneIds.required("milestone_ids", milestone.milestoneId()), _ -> new HashSet<>())
                    .add(milestone.version());
        }
        projectPinner.pin(project);
        List<MilestoneRepository.Stored> resolved = new ArrayList<>(versionsById.size());
        versionsById.forEach((id, versions) -> {
            MilestoneRepository.Stored current = requireMilestoneId(project, id);
            versions.forEach(version -> requireVersion("version", version, current));
            resolved.add(current);
        });
        List<MilestoneRepository.Stored> toChange = resolved.stream()
                .filter(milestone -> milestone.status() != target).toList();
        int unchangedCount = resolved.size() - toChange.size();
        if (toChange.isEmpty()) {
            return new BulkStatusResult(target, List.of(), unchangedCount);
        }
        if (target != MilestoneStatus.ACTIVE && !force) {
            requireAllReady(project, target, toChange);
        }
        List<String> changedNames = new ArrayList<>(toChange.size());
        for (var milestone : toChange) {
            if (milestones.updateStatus(project.value(), milestone.id(), target)) {
                changedNames.add(milestone.name());
                if (target == MilestoneStatus.ACTIVE) {
                    reopened.refresh(project.value(), milestone.id());
                }
            }
        }
        if (!changedNames.isEmpty()) {
            OwnerAction action = switch (target) {
                case CLOSED -> OwnerAction.MILESTONE_CLOSED;
                case ARCHIVED -> OwnerAction.MILESTONE_ARCHIVED;
                case ACTIVE -> OwnerAction.MILESTONE_RESTORED;
            };
            audit.recordAll(actor, action, project.value(), changedNames);
        }
        return new BulkStatusResult(target, List.copyOf(changedNames), resolved.size() - changedNames.size());
    }

    /** The author batch pins and authorizes this project before invoking the shared milestone mutation. */
    public Outcome applyAuthorizedChange(Change change) {
        ProjectId project = ProjectId.of(change.projectId());
        String name = TextRule.MILESTONE_NAME.optional(change.name());
        String description = TextRule.MILESTONE_DESCRIPTION.optional(change.description());
        String milestoneId = MilestoneIds.optional(change.milestoneId());
        validateSelection(project, change.linked(), change.unlinked());
        MilestoneRepository.Stored current;
        ChangeSet changes = ChangeSet.empty();
        if (change.create()) {
            if (milestoneId != null) {
                throw ValidationException.invalid(MilestoneIds.FIELD, ValidationReason.EXISTS_ONLY_FOR, "edit");
            }
            if (change.move() != null) {
                throw ValidationException.invalid(change.move().anchorField() == null ? "move_to"
                        : change.move().anchorField(), ValidationReason.EXISTS_ONLY_FOR, "edit");
            }
            if (change.expectedVersion() != null) {
                throw ValidationException.invalid(EXPECTED_VERSION, ValidationReason.EXISTS_ONLY_FOR, "edit");
            }
            if (name == null) {
                throw ValidationException.invalid("name", ValidationReason.REQUIRED);
            }
            requireAvailableName(project, name);
            String id = UUID.randomUUID().toString();
            long sortOrder = milestones.insert(project.value(), id, name, description);
            testRuns.ensureSummary(project.value(), id);
            current = new MilestoneRepository.Stored(id, name, description, MilestoneStatus.ACTIVE, sortOrder, 0L);
            changes = changes.with("name", null, name).withIfChanged("description", null, description)
                    .with("sort_order", null, Long.toString(sortOrder));
        } else {
            if (milestoneId == null && name == null) {
                throw ValidationException.invalid("name", ValidationReason.REQUIRED);
            }
            current = milestoneId != null ? requireMilestoneId(project, milestoneId) : requireMilestone(project, name);
            if (change.expectedVersion() != null || change.editsMilestone()) {
                requireVersion(EXPECTED_VERSION, change.expectedVersion(), current);
            }
            String newName = name == null ? current.name() : name;
            boolean metadataChanged = !Objects.equals(current.name(), newName) || change.description() != null;
            if (!change.linked().isEmpty() || metadataChanged) {
                requireActiveForWork(current);
            }
            if (!Objects.equals(current.name(), newName)) {
                requireAvailableName(project, newName);
            }
            if (metadataChanged) {
                String newDescription = change.description() == null ? current.description() : description;
                changes = changes.withIfChanged("name", current.name(), newName)
                        .withIfChanged("description", current.description(), newDescription);
                if (!changes.isEmpty()) {
                    linkHistory.holdNumbers();
                    milestones.update(project.value(), current.id(), newName, newDescription);
                    current = new MilestoneRepository.Stored(current.id(), newName, newDescription, current.status(),
                            current.sortOrder(), current.version() + 1);
                }
            }
            if (change.move() != null) {
                long placed = move(project, current, change.move());
                if (placed != current.sortOrder()) {
                    long version = current.version();
                    if (changes.isEmpty()) {
                        // one change makes the version one higher, also when it gives a new name and a new place
                        milestones.raiseVersion(project.value(), current.id());
                        version++;
                    }
                    changes = changes.with("sort_order", Long.toString(current.sortOrder()), Long.toString(placed))
                            .with("position", null, change.move().position());
                    current = new MilestoneRepository.Stored(current.id(), current.name(), current.description(),
                            current.status(), placed, version);
                }
            }
        }
        String id = current.id();
        return new Outcome(id, current.name(), change.create(), current.sortOrder(), current.version(),
                change.linked().stream()
                        .filter(item -> milestones.linkItem(project.value(), item.entity(), item.id(), id))
                        .toList(),
                change.unlinked().stream()
                        .filter(item -> milestones.unlinkItem(project.value(), item.entity(), item.id(), id))
                        .toList(),
                changes);
    }

    /**
     * Moves {@code milestone} as {@code move} says and numbers the milestones of the project 1..n again (the caller holds the
     * pin of the project). Only the values that change are written. A milestone of any status can be moved: the order is no
     * work on the milestone.
     *
     * @return the place of the milestone afterwards
     * @throws ValidationException when the move names the milestone itself
     * @throws LookupException NOT_FOUND when the other milestone is not a milestone of the project
     */
    private long move(ProjectId project, MilestoneRepository.Stored milestone, Move move) {
        if (Objects.equals(move.anchorId(), milestone.id())) {
            throw ValidationException.invalid(Objects.requireNonNull(move.anchorField(), "anchorField"),
                    ValidationReason.MUST_DIFFER_FROM, MilestoneIds.FIELD);
        }
        List<MilestoneRepository.Placement> placed = milestones.placements(project.value());
        List<String> order = new ArrayList<>(placed.stream().map(MilestoneRepository.Placement::id).toList());
        order.remove(milestone.id());
        int at;
        if (move.anchorId() == null) {
            at = Move.FIRST.equals(move.to()) ? 0 : order.size();
        } else {
            int anchor = order.indexOf(move.anchorId());
            if (anchor < 0) {
                throw new LookupException(LookupCode.NOT_FOUND, List.of("milestone", move.anchorId()));
            }
            at = move.beforeId() != null ? anchor : anchor + 1;
        }
        order.add(at, milestone.id());
        Map<String, Long> current = new HashMap<>();
        placed.forEach(row -> current.put(row.id(), row.sortOrder()));
        Map<String, Long> changed = new LinkedHashMap<>();
        for (int i = 0; i < order.size(); i++) {
            long value = i + 1L;
            if (current.get(order.get(i)) != value) {
                changed.put(order.get(i), value);
            }
        }
        if (!changed.isEmpty()) {
            linkHistory.holdNumbers();
            milestones.renumber(project.value(), changed);
        }
        return at + 1L;
    }

    private void validateSelection(ProjectId project, Set<ItemRef> linked, Set<ItemRef> unlinked) {
        Set<ItemRef> selected = new LinkedHashSet<>(linked);
        selected.addAll(unlinked);
        if (selected.isEmpty()) {
            return;
        }
        Set<ItemRef> sameProject = lookup.findAny(selected.stream().map(ItemRef::id).toList()).stream()
                .filter(row -> Objects.equals(project.value(), row.row().projectId()))
                .map(row -> new ItemRef(row.entity(), row.row().id())).collect(Collectors.toSet());
        selected.stream().filter(item -> !sameProject.contains(item)).findFirst().ifPresent(item -> {
            throw new LookupException(LookupCode.NOT_FOUND, List.of(item.entity().token(), item.id()));
        });
    }

    private void requireAllReady(ProjectId project, MilestoneStatus target,
            List<MilestoneRepository.Stored> candidates) {
        Map<String, MilestoneRepository.Readiness> readinessById = milestones.readiness(project.value(), true).stream()
                .collect(Collectors.toMap(MilestoneRepository.Readiness::id, Function.identity(),
                        (existing, ignored) -> existing));
        List<String> blocked = new ArrayList<>();
        for (var milestone : candidates) {
            var readiness = readinessById.get(milestone.id());
            MilestoneReadinessState state = readiness == null ? MilestoneReadinessState.EMPTY
                    : readiness.readinessState();
            if (state != MilestoneReadinessState.READY_TO_CLOSE) {
                long testsUnmet = readiness == null ? 0L : readiness.testsUnmet();
                blocked.add(milestone.name() + " (" + state.name()
                        + (testsUnmet > 0L ? ", tests_unmet=" + testsUnmet : "") + ")");
            }
        }
        if (!blocked.isEmpty()) {
            throw new TransitionException(TransitionCode.MILESTONE_NOT_READY,
                    List.of(target.name(), String.valueOf(blocked.size()), summarizeBlocked(blocked)));
        }
    }

    private static String summarizeBlocked(List<String> blocked) {
        if (blocked.size() <= MAX_BLOCKED_SUMMARY_ITEMS) {
            return String.join(", ", blocked);
        }
        String head = String.join(", ", blocked.subList(0, MAX_BLOCKED_SUMMARY_ITEMS));
        return head + " +" + (blocked.size() - MAX_BLOCKED_SUMMARY_ITEMS) + " more";
    }

    private void requireAvailableName(ProjectId project, String name) {
        if (milestones.find(project.value(), name).isPresent()) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of(name));
        }
    }

    /**
     * Refuses a change that was decided on another version of the milestone than {@code current}, which is read while the project
     * is pinned, so nobody changes it before this change is written.
     */
    private static void requireVersion(String field, @Nullable Long read, MilestoneRepository.Stored current) {
        if (read == null) {
            throw ValidationException.invalid(field, ValidationReason.REQUIRED_TO_EDIT);
        }
        if (read != current.version()) {
            throw Rows.versionConflict(HistoryEntity.MILESTONE.token(), current.name(), read, current.version());
        }
    }

    private MilestoneRepository.Stored requireMilestone(ProjectId project, String name) {
        return milestones.find(project.value(), name)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("milestone", name)));
    }

    private MilestoneRepository.Stored requireMilestoneId(ProjectId project, String milestoneId) {
        return milestones.findById(project.value(), milestoneId)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("milestone", milestoneId)));
    }

    /**
     * The item was looked up before the project was pinned. A move of a spec or a task pins the project it leaves and the
     * project it enters (Tier 1), so after the pin of {@code project} no move into or out of it runs; one that committed before
     * the pin is seen here. Linking the item in the project it has left would leave a link to a milestone of another project.
     *
     * @throws ConflictException CONCURRENT_MODIFICATION when the item is in another project now
     */
    private void requireStillIn(ProjectId project, HistoryEntity kind, String id) {
        boolean stillIn = lookup.findAny(Set.of(id)).stream().anyMatch(row -> row.entity() == kind
                && Objects.equals(id, row.row().id()) && Objects.equals(project.value(), row.row().projectId()));
        if (!stillIn) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of(kind.token(), id));
        }
    }

    private static void requireActiveForWork(MilestoneRepository.Stored milestone) {
        if (!milestone.status().acceptsWork()) {
            throw new TransitionException(TransitionCode.MILESTONE_NOT_ACTIVE,
                    List.of(milestone.name(), milestone.status().name()));
        }
    }

    private static void requireLinkableKind(HistoryEntity kind) {
        if (kind != HistoryEntity.ISSUE && kind != HistoryEntity.SPEC && kind != HistoryEntity.TASK) {
            throw ValidationException.invalid("entity", ValidationReason.CANNOT_BE_SAVED,
                    List.of(HistoryEntity.ISSUE.token(), HistoryEntity.SPEC.token(), HistoryEntity.TASK.token()),
                    kind.token());
        }
    }
}
