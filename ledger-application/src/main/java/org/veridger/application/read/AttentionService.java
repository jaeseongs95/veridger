// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.veridger.database.repository.AttentionQueryRepository;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.MilestoneIds;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.Tokens;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Issues, specifications, tasks, and milestone criteria needing attention, ordered by kind and id in keyset pages. */
@Service
@Transactional(readOnly = true)
public class AttentionService {

    public record AttentionQuery(String project, String kind, String milestone, Number maxRows, String cursor,
            String milestoneId) {

        public AttentionQuery(String project, String kind, String milestone, Number maxRows, String cursor) {
            this(project, kind, milestone, maxRows, cursor, null);
        }

        public AttentionQuery(String project, String kind, Number maxRows, String cursor) {
            this(project, kind, null, maxRows, cursor);
        }

        public AttentionQuery {
            project = Texts.nullIfBlank(project);
            kind = Texts.nullIfBlank(kind);
            milestone = TextRule.MILESTONE_NAME.optional(milestone);
            milestoneId = MilestoneIds.optional(milestoneId);
        }
    }

    /** One attention item; {@code entity} is {@code issue}, {@code spec}, {@code task}, or {@code criterion}. */
    public record Item(String kind, String entity, String id, String projectId) {
    }

    /** One attention item enriched with title, owner, and updated timestamp. */
    public record HydratedItem(String kind, String entity, String id, String projectId, String title, String owner,
            Instant updatedAt) {
    }

    /** Bounded per-kind attention count exposed to web/application callers without leaking repository types. */
    public record BoundedCount(int count, boolean atLeast) {
    }

    private final AttentionQueryRepository attention;
    private final Cursors cursors;
    private final EntityLookupRepository entityLookup;
    private final MilestoneRepository milestones;

    public AttentionService(AttentionQueryRepository attention, Cursors cursors) {
        this(attention, cursors, null, null);
    }

    public AttentionService(AttentionQueryRepository attention, Cursors cursors, EntityLookupRepository entityLookup) {
        this(attention, cursors, entityLookup, null);
    }

    @Autowired
    public AttentionService(AttentionQueryRepository attention, Cursors cursors, EntityLookupRepository entityLookup,
            MilestoneRepository milestones) {
        this.attention = attention;
        this.cursors = cursors;
        this.entityLookup = entityLookup;
        this.milestones = milestones;
    }

    public Page<Item> attention(AttentionQuery q) {
        return attention(q, null);
    }

    public Page<Item> attention(AttentionQuery q, Set<ProjectId> allowedProjects) {
        ProjectId project = q.project() == null ? null : ProjectId.of(q.project());
        boolean narrowed = MilestoneFilters.named(q.milestoneId(), q.milestone());
        if (narrowed && project == null) {
            throw ValidationException.invalid("project", ValidationReason.REQUIRED_WHEN_SET,
                    q.milestoneId() != null ? MilestoneIds.FIELD : "milestone");
        }
        AttentionKind kind = q.kind() == null ? null : Tokens.parseName("kind", q.kind(), AttentionKind.values());
        MaxRows maxRows = cursors.maxRows(q.maxRows());
        Object baseCriteria = List.of(String.valueOf(project), String.valueOf(kind),
                narrowed ? MilestoneFilters.cursorKey(q.milestoneId(), q.milestone()) : "null");
        Object criteria = allowedProjects == null ? baseCriteria
                : List.of(baseCriteria, allowedProjects.stream().map(ProjectId::value).sorted().toList());
        var decoded = cursors.decode(q.cursor(), PageCursor.Kind.ATTENTION, criteria)
                .map(position -> new AttentionQueryRepository.Position(
                        Tokens.parseName("cursor", position.sortKey(), AttentionKind.values()), position.id()));
        String milestoneId = milestones == null ? null
                : MilestoneFilters.resolve(milestones, project, q.milestoneId(), q.milestone());
        var page = decoded.map(after -> attention.page(project, kind, milestoneId, maxRows, after, allowedProjects))
                .orElseGet(() -> attention.page(project, kind, milestoneId, maxRows, null, allowedProjects));
        return cursors.page(page, PageCursor.Kind.ATTENTION, criteria,
                i -> new Item(i.kind().name(), i.kind().entity().token(), i.id(), i.projectId()),
                i -> i.kind().name(), AttentionQueryRepository.Item::id);
    }

    public Page<HydratedItem> attentionWithContext(AttentionQuery query) {
        return attentionWithContext(query, null);
    }

    public Page<HydratedItem> attentionWithContext(AttentionQuery query, Set<ProjectId> allowedProjects) {
        Page<Item> page = attention(query, allowedProjects);
        return new Page<>(hydrate(page.items()), page.truncated(), page.nextCursor());
    }

    /**
     * One page of attention items as the caller asked: with the title, owner, and update time of each item when
     * {@code includeContext} is true, and without them (those three are {@code null}, nothing is looked up) otherwise,
     * also when it is {@code null}.
     */
    public Page<HydratedItem> attentionPage(AttentionQuery query, Boolean includeContext) {
        return attentionPage(query, includeContext, null);
    }

    public Page<HydratedItem> attentionPage(AttentionQuery query, Boolean includeContext,
            Set<ProjectId> allowedProjects) {
        if (Boolean.TRUE.equals(includeContext)) {
            return attentionWithContext(query, allowedProjects);
        }
        Page<Item> page = attention(query, allowedProjects);
        return new Page<>(page.items().stream().map(AttentionService::bare).toList(), page.truncated(),
                page.nextCursor());
    }

    private static HydratedItem bare(Item item) {
        return new HydratedItem(item.kind(), item.entity(), item.id(), item.projectId(), null, null, null);
    }

    /** Bounded per-kind counts without hydrating rows (used by the admin overview). */
    public Map<AttentionKind, BoundedCount> counts(String project, int cap) {
        String scope = Texts.nullIfBlank(project);
        ProjectId projectId = scope == null ? null : ProjectId.of(scope);
        return toBoundedCounts(attention.counts(projectId, cap));
    }

    /** Bounded counts for the requested attention {@code kinds} without hydrating rows. */
    public Map<AttentionKind, BoundedCount> counts(String project, int cap, Set<AttentionKind> kinds) {
        if (kinds == null || kinds.isEmpty()) {
            return Map.of();
        }
        String scope = Texts.nullIfBlank(project);
        ProjectId projectId = scope == null ? null : ProjectId.of(scope);
        return toBoundedCounts(attention.counts(projectId, cap, kinds));
    }

    /** Bounded counts for the requested attention {@code kinds} in a project and optional milestone. */
    public Map<AttentionKind, BoundedCount> counts(String project, String milestone, int cap,
            Set<AttentionKind> kinds) {
        if (kinds == null || kinds.isEmpty()) {
            return Map.of();
        }
        String milestoneName = TextRule.MILESTONE_NAME.optional(milestone);
        if (milestoneName == null) {
            return counts(project, cap, kinds);
        }
        String scope = Texts.nullIfBlank(project);
        if (scope == null) {
            throw ValidationException.invalid("project", ValidationReason.REQUIRED_WHEN_SET, "milestone");
        }
        ProjectId projectId = ProjectId.of(scope);
        String milestoneId = resolveMilestoneId(projectId, milestoneName);
        if (milestoneId == null) {
            Map<AttentionKind, BoundedCount> empty = new EnumMap<>(AttentionKind.class);
            for (AttentionKind kind : kinds) {
                empty.put(kind, new BoundedCount(0, false));
            }
            return empty;
        }
        return toBoundedCounts(attention.counts(projectId, cap, kinds, milestoneId));
    }

    private String resolveMilestoneId(ProjectId project, String milestone) {
        if (milestone == null || project == null || milestones == null) {
            return null;
        }
        var found = milestones.find(project.value(), milestone);
        return found.isEmpty() ? null : found.orElseThrow().id();
    }

    private static Map<AttentionKind, BoundedCount> toBoundedCounts(
            Map<AttentionKind, AttentionQueryRepository.BoundedCount> raw) {
        Map<AttentionKind, BoundedCount> result = new EnumMap<>(AttentionKind.class);
        for (Map.Entry<AttentionKind, AttentionQueryRepository.BoundedCount> entry : raw.entrySet()) {
            AttentionQueryRepository.BoundedCount value = entry.getValue();
            result.put(entry.getKey(), new BoundedCount(value.count(), value.atLeast()));
        }
        return result;
    }

    /**
     * Hydrates a page of attention items with title, effective owner, and updated timestamp using at most one batched
     * primary-key lookup per entity table.
     */
    public List<HydratedItem> hydrate(List<Item> items) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        if (entityLookup == null) {
            return items.stream().map(AttentionService::bare).toList();
        }
        Set<String> issueIds = new LinkedHashSet<>();
        Set<String> specIds = new LinkedHashSet<>();
        Set<String> taskIds = new LinkedHashSet<>();
        Set<String> criterionIds = new LinkedHashSet<>();
        for (Item item : items) {
            if (Objects.equals(HistoryEntity.ISSUE.token(), item.entity())) {
                issueIds.add(item.id());
            } else if (Objects.equals(HistoryEntity.SPEC.token(), item.entity())) {
                specIds.add(item.id());
            } else if (Objects.equals(HistoryEntity.TASK.token(), item.entity())) {
                taskIds.add(item.id());
            } else if (Objects.equals(HistoryEntity.CRITERION.token(), item.entity())) {
                criterionIds.add(item.id());
            }
        }
        Map<String, EntityLookupRepository.AttentionDetailRow> byKey = new HashMap<>();
        for (EntityLookupRepository.AttentionDetailRow row : entityLookup.attentionDetails(issueIds, specIds,
                taskIds, criterionIds)) {
            byKey.put(row.entity().token() + "\0" + row.id(), row);
        }
        List<HydratedItem> out = new ArrayList<>(items.size());
        for (Item item : items) {
            EntityLookupRepository.AttentionDetailRow detail = byKey.get(item.entity() + "\0" + item.id());
            out.add(new HydratedItem(item.kind(), item.entity(), item.id(), item.projectId(),
                    detail == null ? null : detail.title(),
                    detail == null ? null : detail.ownerActorId(),
                    detail == null ? null : detail.updatedAt()));
        }
        return out;
    }
}
