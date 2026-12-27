// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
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
 * oldest first by default. {@code before_data} comes back only when asked for and present.
 *
 * <p>A list always has a period: without a start it holds the last {@link #DEFAULT_PERIOD} up to its end, and the page says so
 * ({@link Period}). Only the rows asked for by their ids or by one {@code entityId} come without one.
 */
@Service
@Transactional(readOnly = true)
@Validated
@RequiredArgsConstructor
public class HistoryService {

    /** The most ids one history call may carry (they become the {@code IN} list of the SQL). */
    public static final int MAX_IDS = 200;

    /** How far a list without a start goes back from its end. */
    public static final Duration DEFAULT_PERIOD = Duration.ofDays(7);
    private static final String START_SEPARATOR = " ";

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

        private HistoryView with(HistoryRedaction.Shown ids) {
            return new HistoryView(id, at, authorId, vendor, login, actorAssurance, entity, ids.entityId(), op, fromState, toState,
                    ids.changes(), ids.before(), reason, evidenceUri, correctsId, operationKey, sourceRef, attachmentId, ownerKey);
        }
    }

    /**
     * The time a page is limited to, both ends included; an end that is open is null.
     *
     * @param defaulted whether the caller gave no start, so that {@code atFrom} is the one of {@link #DEFAULT_PERIOD}
     */
    public record Period(@Nullable Instant atFrom, @Nullable Instant atTo, boolean defaulted) {
    }

    /**
     * Where a cursor goes on.
     *
     * @param start the default start of the first page, null when the list has none. Time passes between two pages, and a start
     *              that moved on with it would leave out rows that no page showed.
     */
    private record Resumed(HistoryQueryRepository.Position position, @Nullable Instant start) {
    }

    /** A page of history rows and the period it is limited to. */
    public record HistoryPage(Page<HistoryView> page, Period period) {

        public List<HistoryView> items() {
            return page.items();
        }

        public boolean truncated() {
            return page.truncated();
        }

        public @Nullable String nextCursor() {
            return page.nextCursor();
        }

        public @Nullable Long matchingCount() {
            return page.matchingCount();
        }
    }

    /**
     * What a page of history rows shows beside the rows: the ID of the project of each row and the milestones it is of, by the
     * names they had when the row was written, both by history id (a row without one is absent).
     */
    public record PageMeta(Map<Long, String> projects, Map<Long, List<String>> milestones) {
    }

    private final HistoryQueryRepository queries;
    private final HistoryRepository rows;
    private final Cursors cursors;
    private final MilestoneRepository milestones;
    private final HistoryRedaction redaction;
    private final Clock clock;

    public HistoryPage history(@Valid HistoryQuery q) {
        return history(q, DateRange.NONE, false, null, null, null);
    }

    /**
     * The history as a session may read it: the rows of {@code allowedProjects}, without the ids of records and projects
     * outside {@code readable}, all the projects that the session may read.
     */
    public HistoryPage history(@Valid HistoryQuery q, Set<ProjectId> allowedProjects, Set<ProjectId> readable) {
        return history(q, DateRange.NONE, false, null, allowedProjects, readable);
    }

    public HistoryPage history(@Valid HistoryQuery q, DateRange range) {
        return history(q, range, false, null, null, null);
    }

    public HistoryPage history(@Valid HistoryQuery q, DateRange range, boolean countMatches,
            @Nullable String milestoneOverride) {
        return history(q, range, countMatches, milestoneOverride, null, null);
    }

    private HistoryPage history(HistoryQuery q, DateRange range, boolean countMatches, @Nullable String milestoneOverride,
            @Nullable Set<ProjectId> allowedProjects, @Nullable Set<ProjectId> readable) {
        DateQuery asked = range.query();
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
        HistoryQueryRepository.Filter given = new HistoryQueryRepository.Filter(filteredIds, q.idFrom(), q.idTo(),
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
        boolean narrowed = MilestoneFilters.narrows(given.project(), q.milestoneId(), name);
        // the cursor is of the criteria as they were given, and holds the start of a default period beside them
        Object criteriaKey = asked.cursorCriteria(!narrowed ? given
                : List.of(given, MilestoneFilters.cursorKey(q.milestoneId(), name)));
        boolean byRecord = given.entityId() != null || (filteredIds != null && !filteredIds.isEmpty());
        // a list of a period is in the order of the time, which is also the index it is read from
        DateQuery dates = byRecord ? asked : asked.defaultOrder(DateQuery.Column.OCCURRED, true);
        var resumed = cursors.decode(q.cursor(), PageCursor.Kind.HISTORY, criteriaKey).map(pos -> resumed(pos, dates));
        var after = resumed.map(Resumed::position);
        Period period = period(given, asked, byRecord, resumed.map(Resumed::start).orElse(null));
        HistoryQueryRepository.Filter filter = period.defaulted() ? given.since(Objects.requireNonNull(period.atFrom())) : given;
        String milestoneId = MilestoneFilters.resolve(milestones, filter.project(), q.milestoneId(), name);
        var positions = after.map(pos -> queries.positions(filter, maxRows, dates, pos, milestoneId))
                .orElseGet(() -> queries.positions(filter, maxRows, dates, null, milestoneId));
        Long matchingCount = null;
        if (countMatches) {
            matchingCount = after.isEmpty() && !positions.truncated() ? positions.rows().size()
                    : queries.count(filter, dates, milestoneId);
        }
        if (positions.rows().isEmpty()) {
            return new HistoryPage(new Page<>(List.of(), false, null, matchingCount), period);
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
        List<HistoryEntry> found = ids.stream().map(entries::get).filter(Objects::nonNull).toList();
        List<HistoryView> views = (readable == null ? found.stream().map(row -> view(row, withBefore))
                : forReaderOf(readable, found, withBefore))
                .filter(view -> exactIds == null || exactIds.contains(view.entityId())).toList();
        if (exactIds != null && views.isEmpty() && found.stream().anyMatch(row -> exactIds.contains(row.entityId()))) {
            // the key that was asked for names a record hidden from the reader: the answer is that of a key nothing has
            return new HistoryPage(new Page<>(List.of(), false, null, countMatches ? 0L : null), period);
        }
        var last = positions.rows().getLast();
        String next = positions.truncated() ? cursors.encode(PageCursor.Kind.HISTORY, criteriaKey,
                dates.sort() == null ? null : sortKey(Objects.requireNonNull(last.at(), "at"), period),
                Long.toString(last.id())) : null;
        return new HistoryPage(new Page<>(views, positions.truncated(), next, matchingCount), period);
    }

    /**
     * The period of the criteria; without a start, the last {@link #DEFAULT_PERIOD} up to the end or to now.
     *
     * @param start the default start of the first page of the same list, null on that page
     */
    private Period period(HistoryQueryRepository.Filter given, DateQuery asked, boolean byRecord, @Nullable Instant start) {
        Instant from = given.atFrom() != null ? given.atFrom() : asked.from();
        Instant to = given.atTo() != null ? given.atTo() : asked.until();
        if (from != null || byRecord) {
            return new Period(from, to, false);
        }
        if (start != null) {
            return new Period(start, to, true);
        }
        return new Period((to != null ? to : clock.instant()).minus(DEFAULT_PERIOD).truncatedTo(ChronoUnit.MICROS), to, true);
    }

    /** The project IDs and the milestone names of a page of history rows. */
    public PageMeta pageMeta(List<HistoryView> page) {
        HistoryQueryRepository.PageMeta meta = queries.pageMeta(page.stream().map(HistoryView::id).toList());
        return new PageMeta(meta.projects(), meta.milestones());
    }

    /** The time of the last row and, when the period has a default start, that start. */
    private static String sortKey(Instant last, Period period) {
        return period.defaulted() ? last + START_SEPARATOR + period.atFrom() : last.toString();
    }

    private static Resumed resumed(Cursors.Position pos, DateQuery dates) {
        if ((dates.sort() == null) != (pos.sortKey() == null)) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED);
        }
        try {
            if (pos.sortKey() == null) {
                return new Resumed(new HistoryQueryRepository.Position(pos.number(), null), null);
            }
            String[] times = pos.sortKey().split(START_SEPARATOR, 2);
            Instant start = times.length == 1 ? null : UtcInstant.parse("cursor", times[1]).value();
            return new Resumed(new HistoryQueryRepository.Position(pos.number(), UtcInstant.parse("cursor", times[0]).value()), start);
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

    private Stream<HistoryView> forReaderOf(Set<ProjectId> projects, List<HistoryEntry> found, boolean withBefore) {
        Map<Long, HistoryRedaction.Shown> shown = redaction.forReaderOf(projects, found, withBefore);
        return found.stream().map(row -> view(row, withBefore)).map(view -> view.with(shown.get(view.id())));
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
