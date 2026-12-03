// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.write.FieldsInput;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.EntityId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Patch;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;

/**
 * Application service for unified milestones, readiness summaries, item links, and owner lifecycle transitions.
 */
@Service
@Transactional
public class MilestoneService {

    public record Milestone(String id, String name, String description, MilestoneStatus status) {}

    public record MilestoneItems(Milestone milestone, List<MilestoneRepository.Item> items, String next) {}

    public record ItemForm(String operationKey, String id, String title, String category, String severity,
            String symptom, String rootCause, String summary, String acceptanceCriteria, String purpose,
            String successCondition, String goal, String code, String criterionText, String reason) {
        private FieldsInput fields(String project, String milestoneName) {
            return new FieldsInput(Patch.set(project), null, FieldsInput.text(title), FieldsInput.text(category),
                    FieldsInput.text(severity), FieldsInput.text(symptom), FieldsInput.text(rootCause),
                    FieldsInput.text(summary), FieldsInput.text(acceptanceCriteria), null, null,
                    FieldsInput.text(purpose), FieldsInput.text(successCondition), null, null,
                    FieldsInput.text(milestoneName), FieldsInput.text(goal), FieldsInput.text(code),
                    FieldsInput.text(criterionText));
        }
    }

    public record ItemRef(HistoryEntity entity, String id) {}

    public record Change(String projectId, String name, boolean create, String originalName, String description,
            Set<ItemRef> linked, Set<ItemRef> unlinked) {}

    public record Outcome(String id, String name, boolean created, List<ItemRef> linked, List<ItemRef> unlinked) {}

    private final ProjectRepository projects;
    private final MilestoneRepository milestones;
    private final EntityLookupRepository lookup;
    private final SaveService saves;
    private final OwnerAuditWriter audit;

    public MilestoneService(ProjectRepository projects, MilestoneRepository milestones,
            EntityLookupRepository lookup, SaveService saves, OwnerAuditWriter audit) {
        this.projects = projects;
        this.milestones = milestones;
        this.lookup = lookup;
        this.saves = saves;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<Milestone> list(String project) {
        return list(project, false);
    }

    @Transactional(readOnly = true)
    public List<Milestone> list(String project, boolean includeInactive) {
        return milestones.list(List.of(ProjectId.of(project).value()), includeInactive).stream()
                .map(row -> new Milestone(row.id(), row.name(), row.description(), row.status())).toList();
    }

    @Transactional(readOnly = true)
    public Map<String, List<String>> namesForItems(String project, HistoryEntity kind, List<String> ids) {
        if (kind != HistoryEntity.ISSUE && kind != HistoryEntity.SPEC && kind != HistoryEntity.TASK) {
            return Map.of();
        }
        return milestones.namesForItems(ProjectId.of(project).value(), kind, ids);
    }

    @Transactional(readOnly = true)
    public List<MilestoneRepository.Readiness> readiness(String project, boolean includeInactive) {
        return milestones.readiness(ProjectId.of(project).value(), includeInactive);
    }

    @Transactional(readOnly = true)
    public MilestoneItems items(String rawProject, String milestoneId, HistoryEntity kind, String after, int limit) {
        ProjectId project = ProjectId.of(rawProject);
        var milestone = requireMilestoneId(project, milestoneId);
        var found = milestones.items(project.value(), milestone.id(), kind, after, limit + 1);
        var page = found.size() > limit ? found.subList(0, limit) : found;
        return new MilestoneItems(
                new Milestone(milestone.id(), milestone.name(), milestone.description(), milestone.status()),
                page, found.size() > limit ? page.getLast().id() : null);
    }

    public void changeItemLink(String rawProject, String milestoneId, HistoryEntity kind, String id, boolean attach) {
        requireLinkableKind(kind);
        ProjectId project = ProjectId.of(rawProject);
        lockProject(project);
        var milestone = requireMilestoneId(project, milestoneId);
        if (attach) {
            requireActiveForWork(milestone);
        }
        if (id == null || id.isBlank()) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED);
        }
        String canonicalId = lookup.findAny(Set.of(id)).stream()
                .filter(row -> row.entity() == kind && Objects.equals(project.value(), row.row().projectId()))
                .map(row -> row.row().id()).findFirst()
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of(kind.token(), id)));
        if (attach) {
            milestones.linkItem(project.value(), kind, canonicalId, milestone.id());
        } else {
            milestones.unlinkItem(project.value(), kind, canonicalId, milestone.id());
        }
    }

    /** Attaches or detaches an issue, spec, or task from a milestone by name (used in Admin Web detail panels). */
    public void changeItemMilestone(HistoryEntity kind, String rawItemId, String rawName, boolean attach) {
        requireLinkableKind(kind);
        String validatedId = kind == HistoryEntity.ISSUE ? IssueId.of(rawItemId).value() : EntityId.of(rawItemId).value();
        var item = lookup.findAny(Set.of(validatedId)).stream()
                .filter(row -> row.entity() == kind && Objects.equals(validatedId, row.row().id()))
                .findFirst()
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of(kind.token(), rawItemId)));
        ProjectId project = ProjectId.of(item.row().projectId());
        String name = TextRule.MILESTONE_NAME.required(rawName);
        lockProject(project);
        var milestone = requireMilestone(project, name);
        if (attach) {
            requireActiveForWork(milestone);
            milestones.linkItem(project.value(), kind, item.row().id(), milestone.id());
        } else {
            milestones.unlinkItem(project.value(), kind, item.row().id(), milestone.id());
        }
    }

    /** Creates an item or release gate inside an active milestone from the owner console. */
    public void createItem(OwnerIdentity owner, String project, String milestoneId, HistoryEntity kind, ItemForm form) {
        var milestone = requireMilestoneId(ProjectId.of(project), milestoneId);
        requireActiveForWork(milestone);
        if (kind == HistoryEntity.CRITERION) {
            saves.createForMilestone(owner, new SaveCommand(form.operationKey(), kind.token(), form.id(), 0L,
                    form.fields(project, milestone.name()), form.reason(), null), milestone.name());
            return;
        }
        saves.createForMilestone(owner, new SaveCommand(form.operationKey(), kind.token(), form.id(), 0L,
                form.fields(project, null), form.reason(), milestone.name()), milestone.name());
    }

    public void add(String rawProject, String rawName, String rawDescription) {
        ProjectId project = ProjectId.of(rawProject);
        String name = TextRule.MILESTONE_NAME.required(rawName);
        String description = TextRule.MILESTONE_DESCRIPTION.optional(rawDescription);
        lockProject(project);
        requireAvailableName(project, name);
        milestones.insert(project.value(), UUID.randomUUID().toString(), name, description);
    }

    public void update(String rawProject, String rawOriginalName, String rawName, String rawDescription) {
        ProjectId project = ProjectId.of(rawProject);
        String originalName = TextRule.MILESTONE_NAME.required(rawOriginalName);
        String name = TextRule.MILESTONE_NAME.required(rawName);
        String description = TextRule.MILESTONE_DESCRIPTION.optional(rawDescription);
        lockProject(project);
        String milestoneId = requireMilestone(project, originalName).id();
        if (!Objects.equals(name, originalName)) {
            requireAvailableName(project, name);
        }
        milestones.update(project.value(), milestoneId, name, description);
    }

    /** Transitions milestone lifecycle status ({@code ACTIVE}, {@code CLOSED}, {@code ARCHIVED}) with owner audit. */
    public boolean changeStatus(String rawProject, String idOrName, MilestoneStatus target, OwnerIdentity actor) {
        Objects.requireNonNull(target);
        Objects.requireNonNull(actor);
        ProjectId project = ProjectId.of(rawProject);
        lockProject(project);
        var current = milestones.findById(project.value(), idOrName)
                .or(() -> milestones.find(project.value(), TextRule.MILESTONE_NAME.required(idOrName)))
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("milestone", idOrName)));
        if (!milestones.updateStatus(project.value(), current.id(), target)) {
            return false;
        }
        OwnerAction action = switch (target) {
            case CLOSED -> OwnerAction.MILESTONE_CLOSED;
            case ARCHIVED -> OwnerAction.MILESTONE_ARCHIVED;
            case ACTIVE -> OwnerAction.MILESTONE_RESTORED;
        };
        audit.record(actor, action, project.value(), current.name());
        return true;
    }

    /** The author batch pins and authorizes this project before invoking the shared milestone mutation. */
    public Outcome applyAuthorizedChange(Change change) {
        ProjectId project = ProjectId.of(change.projectId());
        String name = TextRule.MILESTONE_NAME.required(change.name());
        String description = TextRule.MILESTONE_DESCRIPTION.optional(change.description());
        validateSelection(project, change.linked(), change.unlinked());
        String milestoneId;
        if (change.create()) {
            if (change.originalName() != null) {
                throw ValidationException.invalid("original_name", ValidationReason.EXISTS_ONLY_FOR, "edit");
            }
            requireAvailableName(project, name);
            milestoneId = UUID.randomUUID().toString();
            milestones.insert(project.value(), milestoneId, name, description);
        } else {
            var current = requireMilestone(project, change.originalName() == null ? name
                    : TextRule.MILESTONE_NAME.required(change.originalName()));
            boolean metadataChanged = !Objects.equals(current.name(), name) || change.description() != null;
            if (!change.linked().isEmpty() || metadataChanged) {
                requireActiveForWork(current);
            }
            milestoneId = current.id();
            if (!Objects.equals(current.name(), name)) {
                requireAvailableName(project, name);
            }
            if (metadataChanged) {
                milestones.update(project.value(), milestoneId, name,
                        change.description() == null ? current.description() : description);
            }
        }
        return new Outcome(milestoneId, name, change.create(),
                change.linked().stream()
                        .filter(item -> milestones.linkItem(project.value(), item.entity(), item.id(), milestoneId))
                        .toList(),
                change.unlinked().stream()
                        .filter(item -> milestones.unlinkItem(project.value(), item.entity(), item.id(), milestoneId))
                        .toList());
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

    private void lockProject(ProjectId id) {
        var project = projects.findById(id).filter(row -> Objects.equals(row.id(), id))
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("project", id.value())));
        if (!projects.pinVersion(id, project.version())) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("project", id.value()));
        }
    }

    private void requireAvailableName(ProjectId project, String name) {
        if (milestones.find(project.value(), name).isPresent()) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of(name));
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
