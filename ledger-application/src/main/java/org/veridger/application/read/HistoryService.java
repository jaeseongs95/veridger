// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.database.repository.DateQuery;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.MilestoneIds;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.UtcInstant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/**
 * The history, the receipt of every write: by id list, id range, entity, project, operation, author and time,
 * ascending by id by default. {@code before_data} comes back only when asked for and present.
 */
@Service
@Transactional(readOnly = true)
@Validated
public class HistoryService {

    /** The most ids one history call may carry (they become the {@code IN} list of the SQL). */
    public static final int MAX_IDS = 200;

    /** The criteria, all optional and combined with AND; a blank text is a criterion that is not given. */
    public record HistoryQuery(
            @Size(max = MAX_IDS, message = "{reason.MUST_HOLD_ITEMS}") @Nullable List<@Nullable Long> ids,
            @Nullable Long idFrom, @Nullable Long idTo, @Nullable String entity, @Nullable String entityId,
            @Nullable String project, @Nullable String op, @Nullable String authorId, @Nullable String atFrom,
            @Nullable String atTo, @Nullable Boolean includeBefore, @Nullable Number maxRows, @Nullable String cursor,
            @Nullable String milestone, @Nullable String milestoneId) {

        public HistoryQuery(@Nullable List<@Nullable Long> ids, @Nullable Long idFrom, @Nullable Long idTo,
                @Nullable String entity, @Nullable String entityId, @Nullable String project, @Nullable String op,
                @Nullable String authorId, @Nullable String atFrom, @Nullable String atTo,
                @Nullable Boolean includeBefore, @Nullable Number maxRows, @Nullable String cursor,
                @Nullable String milestone) {
            this(ids, idFrom, idTo, entity, entityId, project, op, authorId, atFrom, atTo, includeBefore, maxRows,
                    cursor, milestone, null);
        }

        public HistoryQuery(@Nullable List<@Nullable Long> ids, @Nullable Long idFrom, @Nullable Long idTo,
                @Nullable String entity, @Nullable String entityId, @Nullable String project, @Nullable String op,
                @Nullable String authorId, @Nullable String atFrom, @Nullable String atTo,
                @Nullable Boolean includeBefore, @Nullable Number maxRows, @Nullable String cursor) {
            this(ids, idFrom, idTo, entity, entityId, project, op, authorId, atFrom, atTo, includeBefore, maxRows,
                    cursor, null);
        }

        public HistoryQuery {
            entity = Texts.nullIfBlank(entity);
            entityId = Texts.nullIfBlank(entityId);
            project = Texts.nullIfBlank(project);
            op = Texts.nullIfBlank(op);
            authorId = Texts.nullIfBlank(authorId);
            atFrom = Texts.nullIfBlank(atFrom);
            atTo = Texts.nullIfBlank(atTo);
            milestone = TextRule.MILESTONE_NAME.optional(milestone);
            milestoneId = MilestoneIds.optional(milestoneId);
        }
    }

    /**
     * One history row as the tools show it. {@code beforeData} is null unless asked for and present; it is the JSON
     * text as the row stores it (written by the ledger mapper, snake_case), which is passed on and not parsed; so is
     * {@code changes}, the stored JSON object of field to [before, after]. {@code attachmentId} is the id of the attachment
     * the row points to, or null. {@code ownerKey} is the {@code owner_key} the row stores (the id its composite
     * {@code entityId} starts with), or null for a row without one; a page reads the owner of a composite row from it
     * ({@code HistoryKey}), not from the key alone.
     */
    public record HistoryView(long id, Instant at, String authorId, @Nullable String vendor, String login,
            String actorAssurance, String entity, String entityId, String op, @Nullable String fromState,
            @Nullable String toState, JsonDocument changes, @Nullable JsonDocument beforeData, String reason,
            @Nullable String evidenceUri, @Nullable Long correctsId, String operationKey, @Nullable String sourceRef,
            @Nullable String attachmentId, @Nullable String ownerKey) {
    }

    /**
     * What a page of history rows shows beside the rows: the ID of the project that owns the target of each row and the
     * current milestones of each target, both by history id (a row without one is absent).
     */
    public record PageMeta(Map<Long, String> projects, Map<Long, List<String>> milestones) {
    }

    private final HistoryQueryRepository queries;
    private final HistoryRepository rows;
    private final Cursors cursors;
    private final MilestoneRepository milestones;

    public HistoryService(HistoryQueryRepository queries, HistoryRepository rows, Cursors cursors,
            MilestoneRepository milestones) {
        this.queries = queries;
        this.rows = rows;
        this.cursors = cursors;
        this.milestones = milestones;
    }

    public Page<HistoryView> history(@Valid HistoryQuery q) {
        return history(q, DateRange.NONE, false, null, null);
    }

    public Page<HistoryView> history(@Valid HistoryQuery q, @Nullable Set<ProjectId> allowedProjects) {
        return history(q, DateRange.NONE, false, null, allowedProjects);
    }

    public Page<HistoryView> history(@Valid HistoryQuery q, DateRange range) {
        return history(q, range, false, null, null);
    }

    public Page<HistoryView> history(@Valid HistoryQuery q, DateRange range, boolean countMatches,
            @Nullable String milestoneOverride) {
        return history(q, range, countMatches, milestoneOverride, null);
    }

    public Page<HistoryView> history(@Valid HistoryQuery q, DateRange range, boolean countMatches,
            @Nullable String milestoneOverride, @Nullable Set<ProjectId> allowedProjects) {
        DateQuery dates = range.query();
        // @Size counts the list and does not look at its items: an item that is null is refused here, as a blank keyword of a
        // search is, and does not reach the filter (whose copy of the list refuses a null with a NullPointerException)
        List<Long> filteredIds = null;
        if (q.ids() != null) {
            filteredIds = new ArrayList<>(q.ids().size());
            for (Long id : q.ids()) {
                if (id == null) {
                    throw ValidationException.invalid("ids", ValidationReason.REQUIRED);
                }
                filteredIds.add(id);
            }
        }
        HistoryQueryRepository.Filter filter = new HistoryQueryRepository.Filter(filteredIds, q.idFrom(), q.idTo(),
                q.entity() == null ? null : Tokens.parse("entity", q.entity(), HistoryEntity.values()),
                q.entityId(),
                q.project() == null ? null : ProjectId.of(q.project()),
                q.op() == null ? null : Tokens.parse("op", q.op(), HistoryOp.values()),
                q.authorId(),
                q.atFrom() == null ? null : UtcInstant.parse("at_from", q.atFrom()).value(),
                q.atTo() == null ? null : UtcInstant.parse("at_to", q.atTo()).value(),
                allowedProjects);
        MaxRows maxRows = cursors.maxRows(q.maxRows());
        String rawMilestone = Texts.nullIfBlank(milestoneOverride) != null ? milestoneOverride : q.milestone();
        String name = TextRule.MILESTONE_NAME.optional(rawMilestone);
        if (MilestoneFilters.named(q.milestoneId(), name) && filter.project() == null) {
            throw ValidationException.invalid("project", ValidationReason.REQUIRED_WHEN_SET,
                    q.milestoneId() != null ? MilestoneIds.FIELD : "milestone");
        }
        Object criteriaKey = dates.cursorCriteria(!MilestoneFilters.named(q.milestoneId(), name) ? filter
                : List.of(filter, MilestoneFilters.cursorKey(q.milestoneId(), name)));
        var after = cursors.decode(q.cursor(), PageCursor.Kind.HISTORY, criteriaKey).map(pos -> historyPosition(pos, dates));
        String milestoneId = MilestoneFilters.resolve(milestones, filter.project(), q.milestoneId(), name);
        var positions = after.map(pos -> queries.positions(filter, maxRows, dates, pos, milestoneId))
                .orElseGet(() -> queries.positions(filter, maxRows, dates, null, milestoneId));
        Long matchingCount = null;
        if (countMatches) {
            matchingCount = after.isEmpty() && !positions.truncated() ? positions.rows().size()
                    : queries.count(filter, dates, milestoneId);
        }
        if (positions.rows().isEmpty()) {
            return new Page<>(List.of(), false, null, matchingCount);
        }
        List<Long> ids = positions.rows().stream().map(HistoryQueryRepository.Position::id).toList();
        Map<Long, HistoryEntry> entries = new HashMap<>();
        for (HistoryEntry entry : rows.findByIdIn(ids)) {
            Long id = Objects.requireNonNull(entry.id(), "id");
            if (entries.put(id, entry) != null) {
                throw new IllegalStateException("Duplicate key " + id);
            }
        }
        boolean withBefore = q.includeBefore() != null && q.includeBefore();
        // the id of an entity is compared exactly (preserving canonical id <-> prior_id equivalence for TEST_CASE)
        Set<String> allowedEntityIds = null;
        if (q.entityId() != null) {
            if (filter.entity() == null || filter.entity() == HistoryEntity.TEST_CASE) {
                Set<String> eq = queries.equivalentTestCaseIds(q.entityId());
                allowedEntityIds = eq.isEmpty() ? Set.of(q.entityId()) : eq;
            } else {
                allowedEntityIds = Set.of(q.entityId());
            }
        }
        Set<String> exactIds = allowedEntityIds;
        List<HistoryView> views = ids.stream().map(entries::get).filter(Objects::nonNull)
                .filter(row -> exactIds == null || exactIds.contains(row.entityId()))
                .map(row -> view(row, withBefore)).toList();
        var last = positions.rows().getLast();
        String next = positions.truncated() ? cursors.encode(PageCursor.Kind.HISTORY, criteriaKey,
                dates.sort() == null ? null : Objects.requireNonNull(last.at(), "at").toString(),
                Long.toString(last.id())) : null;
        return new Page<>(views, positions.truncated(), next, matchingCount);
    }

    public Map<Long, List<String>> milestones(List<HistoryView> page) {
        return queries.milestones(page.stream().map(HistoryView::id).toList());
    }

    /** Resolved owning project IDs and milestone names for a page of history rows. */
    public PageMeta pageMeta(List<HistoryView> page) {
        HistoryQueryRepository.PageMeta meta = queries.pageMeta(page.stream().map(HistoryView::id).toList());
        return new PageMeta(meta.projects(), meta.milestones());
    }

    private static HistoryQueryRepository.Position historyPosition(Cursors.Position pos, DateQuery dates) {
        if ((dates.sort() == null) != (pos.sortKey() == null)) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED);
        }
        try {
            Instant time = pos.sortKey() == null ? null : UtcInstant.parse("cursor", pos.sortKey()).value();
            return new HistoryQueryRepository.Position(pos.number(), time);
        } catch (ValidationException invalid) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED, invalid);
        }
    }

    /** One row as a view, optionally with its {@code before_data}. */
    public HistoryView view(HistoryEntry row, boolean withBefore) {
        JsonDocument before = withBefore ? row.beforeData() : null;
        // the vendor is the one the session key of the author names; a row of an imported actor may have none (the
        // component of the view is nullable on the wire)
        return row.authorId().sessionKey().vendor()
                .map(vendor -> view(row, vendor, before))
                .orElseGet(() -> view(row, null, before));
    }

    private static HistoryView view(HistoryEntry row, @Nullable String vendor, @Nullable JsonDocument before) {
        return new HistoryView(Objects.requireNonNull(row.id(), "id"), row.at(), row.authorId().value(), vendor,
                row.login(), row.actorAssurance().name(), row.entity().token(), row.entityId(), row.op().name(),
                row.fromState(), row.toState(), row.changes(), before, row.reason(),
                row.evidenceUri(), row.correctsId(), Objects.requireNonNull(row.operationKey(), "operationKey").toString(),
                row.sourceRef(),
                row.attachmentId(), row.ownerKey());
    }
}
