// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.tests.RecordEvidence;
import org.veridger.application.workrule.WorkRuleModels.RuleCheckRow;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.write.VerificationGate;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.VerificationQueryRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.VerificationRowKind;
import org.veridger.domain.rule.VerificationShow;
import org.veridger.domain.rule.VerificationTargetStatus;
import org.veridger.domain.value.FilterValues;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.UtcInstant;
import org.veridger.domain.value.VerificationId;
import org.veridger.domain.value.VisibleText;

/**
 * Reads the verification records for the MCP tools and the admin console: one record with its check items, evidence and
 * retraction; the records and waivers of one issue, specification or task; and the list of records and waived completions.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class VerificationReadService {

    private static final Pattern CURSOR_MICROS = Pattern.compile("-?[0-9]{1,19}");
    private static final Pattern CURSOR_WAIVER_ID = Pattern.compile("[0-9]{1,18}");
    /** Portable SQL TIMESTAMP bounds across supported DBMSs (year 0001..9999 UTC). */
    private static final Instant MIN_CURSOR_INSTANT = Instant.parse("0001-01-01T00:00:00Z");
    private static final Instant MAX_CURSOR_INSTANT = Instant.parse("9999-12-31T23:59:59.999999Z");

    private record TargetKey(HistoryEntity entity, String id) {
    }

    /**
     * A target of a record with the title and state it has now; {@code found} is false when the row is not there.
     * {@code lastResults} are the last results of the test cases of the target published up to the time the record was made.
     */
    public record TargetView(String entity, String id, @Nullable String title, @Nullable String state,
            boolean found, List<RecordEvidence.LastResult> lastResults) {
    }

    /** One record in short. */
    public record Summary(String id, String result, Instant performedAt, Instant recordedAt, String performedBy,
            boolean retracted, int items, int passed, int failed, int notApplicable) {
    }

    /** A completion without a passing record and its waiver reason. */
    public record WaiverView(long historyId, String projectId, String targetEntity, String targetId, String toState,
            String reason, String waivedBy, Instant waivedAt) {
    }

    /**
     * The verification state of an issue, specification or task: whether its project requires records, the status of a
     * completion ({@code PASSED}, {@code NONE}, {@code LATEST_FAILED}, {@code STALE_AFTER_RETURN}; for a specification
     * completion is not checked, the status says only what its records are), the latest standing record, the newest records
     * (retracted ones included), how many it has, and its waivers.
     */
    public record ForTarget(boolean required, boolean enforced, String status, @Nullable Summary latest,
            List<Summary> recent, long total, List<WaiverView> waivers, List<RuleCheckRow> ruleChecks) {

        public ForTarget(boolean required, boolean enforced, String status, @Nullable Summary latest,
                List<Summary> recent, long total, List<WaiverView> waivers,
                @Nullable List<RuleCheckRow> ruleChecks) {
            this.required = required;
            this.enforced = enforced;
            this.status = status;
            this.latest = latest;
            this.recent = recent;
            this.total = total;
            this.waivers = waivers;
            this.ruleChecks = ruleChecks == null ? List.of() : List.copyOf(ruleChecks);
        }

        public ForTarget(boolean required, boolean enforced, String status, @Nullable Summary latest,
                List<Summary> recent, long total, List<WaiverView> waivers) {
            this(required, enforced, status, latest, recent, total, waivers, List.of());
        }

        /** Whether the latest standing record passed and is current. */
        public boolean isPassed() {
            return Objects.equals(VerificationTargetStatus.PASSED.name(), status);
        }

        /** The newest records but the latest standing one (shown on its own), newest first. */
        public List<Summary> earlier() {
            return recent.stream().filter(summary -> latest == null || !Objects.equals(summary.id(), latest.id())).toList();
        }
    }

    public record ItemView(int no, String what, @Nullable String how, @Nullable String expected,
            @Nullable String actual, String outcome, @Nullable String ruleId, @Nullable Long ruleVerNo) {

        public ItemView(int no, String what, @Nullable String how, @Nullable String expected,
                @Nullable String actual, String outcome) {
            this(no, what, how, expected, actual, outcome, null, null);
        }
    }

    public record RetractionView(long historyId, String reason, String retractedBy, Instant retractedAt) {
    }

    /** One record in full. */
    public record Detail(String id, String projectId, String result, String methodSummary,
            @Nullable String environment, Instant performedAt, Instant recordedAt, String performedBy,
            List<TargetView> targets, List<ItemView> items, List<String> attachmentIds,
            @Nullable RetractionView retraction, @Nullable Long historyId, List<RuleCheckRow> ruleChecks) {

        public Detail(String id, String projectId, String result, String methodSummary, @Nullable String environment,
                Instant performedAt, Instant recordedAt, String performedBy, List<TargetView> targets,
                List<ItemView> items, List<String> attachmentIds, @Nullable RetractionView retraction,
                @Nullable Long historyId, @Nullable List<RuleCheckRow> ruleChecks) {
            this.id = id;
            this.projectId = projectId;
            this.result = result;
            this.methodSummary = methodSummary;
            this.environment = environment;
            this.performedAt = performedAt;
            this.recordedAt = recordedAt;
            this.performedBy = performedBy;
            this.targets = targets;
            this.items = items;
            this.attachmentIds = attachmentIds;
            this.retraction = retraction;
            this.historyId = historyId;
            this.ruleChecks = ruleChecks == null ? List.of() : List.copyOf(ruleChecks);
        }

        public Detail(String id, String projectId, String result, String methodSummary, @Nullable String environment,
                Instant performedAt, Instant recordedAt, String performedBy, List<TargetView> targets,
                List<ItemView> items, List<String> attachmentIds, @Nullable RetractionView retraction,
                @Nullable Long historyId) {
            this(id, projectId, result, methodSummary, environment, performedAt, recordedAt, performedBy, targets,
                    items, attachmentIds, retraction, historyId, List.of());
        }

        /** How many check items of the record have the outcome {@code outcome}. */
        public long itemsWithOutcome(String outcome) {
            return items.stream().filter(item -> Objects.equals(outcome, item.outcome())).count();
        }

        /** The targets that had a published test result when the record was made, in the order of the targets. */
        public List<TargetView> targetsWithResults() {
            return targets.stream().filter(target -> !target.lastResults().isEmpty()).toList();
        }

        /** How many of those test results the targets of the record had. */
        public int lastResultCount() {
            return targets.stream().mapToInt(target -> target.lastResults().size()).sum();
        }
    }

    /** One row of the list: a record (with its targets) or a waived completion. */
    public record Row(String kind, Instant at, @Nullable String id, @Nullable Long historyId, String projectId,
            @Nullable String result, boolean retracted, String actor, @Nullable Instant performedAt, int items,
            int passed, int failed, int notApplicable, int evidence, List<TargetView> targets,
            @Nullable String toState, @Nullable String reason) {

        /** Whether this row represents a waived completion rather than a verification record. */
        public boolean isWaiver() {
            return Objects.equals(VerificationRowKind.WAIVER.wireValue(), kind);
        }
    }

    /** A page of the list with the counts of every kind for the same filters. */
    public record ListPage(List<Row> rows, boolean truncated, @Nullable String nextCursor, long passed, long failed,
            long retracted, long waived) {
    }

    /**
     * The values of the filters that a screen lets the reader choose several of, in the place of the one value that a
     * {@link Query} takes. A list without them is not narrowed by that filter.
     */
    public record Choices(@Nullable List<String> targetKind, @Nullable List<String> actor) {

        public Choices {
            targetKind = FilterValues.given(targetKind);
            actor = FilterValues.given(actor);
        }
    }

    /**
     * The filters of the list, as the caller gives them (null: not given). {@code show} is {@code PASS}, {@code FAIL},
     * {@code RETRACTED} or {@code WAIVED}; {@code targetKind} is {@code issue}, {@code spec} or {@code task}; {@code from} and
     * {@code until} are times with a zone.
     */
    public record Query(@Nullable String project, @Nullable String targetId, @Nullable String targetKind,
            @Nullable String show, @Nullable String actor, @Nullable String from, @Nullable String until,
            @Nullable Integer maxRows, @Nullable String cursor, boolean latestOnly) {

        public Query(@Nullable String project, @Nullable String targetId, @Nullable String targetKind,
                @Nullable String show, @Nullable String actor, @Nullable String from, @Nullable String until,
                @Nullable Integer maxRows, @Nullable String cursor) {
            this(project, targetId, targetKind, show, actor, from, until, maxRows, cursor, false);
        }
    }

    private final VerificationRepository verifications;
    private final VerificationQueryRepository queries;
    private final VerificationGate gate;
    private final EntityLookupRepository lookup;
    private final ProjectRepository projects;
    private final Cursors cursors;
    private final WorkRuleReadService workRules;
    private final RecordEvidence evidence;

    /**
     * The verification state of {@code entity} {@code id} of {@code project}, with at most {@code recent} newest records.
     */
    public ForTarget forTarget(HistoryEntity entity, String id, String project, int recent) {
        VerificationGate.Status status = gate.status(entity, id, ProjectId.of(project));
        DeliverableTarget kind = DeliverableTarget.of(entity);
        List<Summary> newest = verifications.recent(kind, id, MaxRows.of(recent)).stream()
                .map(VerificationReadService::summary).toList();
        Summary latest = status.latestId() == null ? null : latestOf(newest, status.latestId());
        boolean enforced = entity != HistoryEntity.SPEC;
        List<RuleCheckRow> ruleChecks = enforced
                ? workRules.ruleCheckTable(project, kind, id, status.latestId()) : List.of();
        return new ForTarget(status.required(), enforced, VerificationTargetStatus.fromGap(status.missing()).name(),
                latest, newest, verifications.countFor(kind, id),
                verifications.waivers(kind, id).stream().map(VerificationReadService::waiver).toList(), ruleChecks);
    }

    /**
     * The summary of the latest standing record {@code latestId}: from the newest records when it is among them, else by
     * direct primary-key lookup so any number of newer retracted records never hides it.
     */
    private Summary latestOf(List<Summary> newest, String latestId) {
        Optional<Summary> shown = newest.stream().filter(s -> Objects.equals(s.id(), latestId)).findFirst();
        if (shown.isPresent()) {
            return shown.orElseThrow();
        }
        return summary(verifications.summaryById(latestId).orElseThrow());
    }

    /** The newest records sharing at least one target with {@code verificationId}, newest first. */
    public List<Summary> recentSharingTargets(String verificationId, int limit) {
        return verifications.recentForTargets(verifications.targets(verificationId), MaxRows.of(limit)).stream()
                .map(VerificationReadService::summary).toList();
    }

    /** How many records share at least one target with {@code verificationId}, that record included. */
    public long countSharingTargets(String verificationId) {
        return verifications.countForTargets(verifications.targets(verificationId));
    }

    /** The method summaries of the records {@code ids}, by record id. */
    public Map<String, String> methodSummaries(List<String> ids) {
        return verifications.methodSummaries(ids);
    }

    /** Who recorded or waived a verification of {@code project}, of every project when it is blank. */
    public List<String> authors(@Nullable String project) {
        return verifications.authors(VisibleText.text("project", project, false, true));
    }

    /** The retraction of a record, or null while it stands. */
    private @Nullable RetractionView retractionOf(String id) {
        Optional<VerificationRepository.Retraction> found = verifications.retraction(id);
        if (found.isEmpty()) {
            return null;
        }
        VerificationRepository.Retraction r = found.orElseThrow();
        return new RetractionView(r.historyId(), r.reason(), r.retractedBy(), r.retractedAt());
    }

    /** One record in full. */
    public Detail detail(String rawId) {
        return detail(rawId, null);
    }

    /** One record in full, refusing records outside {@code allowedProjects} with {@code NOT_FOUND}. */
    public Detail detail(String rawId, @Nullable Set<ProjectId> allowedProjects) {
        VerificationId id = VerificationId.of(rawId);
        VerificationRepository.Stored stored = verifications.find(id.value())
                .filter(row -> allowedProjects == null || allowedProjects.contains(ProjectId.of(row.projectId())))
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("verification", id.value())));
        List<VerificationRepository.Target> recordTargets = verifications.targets(stored.id());
        Map<TargetKey, EntityLookupRepository.TargetSummaryRow> hydrated = hydrateTargets(recordTargets);
        List<TargetView> shown = recordTargets.stream()
                .filter(t -> isTargetAllowed(t, hydrated, allowedProjects))
                .map(t -> targetView(t, hydrated)).toList();
        Map<HistoryEntity, List<String>> found = new EnumMap<>(HistoryEntity.class);
        shown.stream().filter(TargetView::found).forEach(view -> found.computeIfAbsent(
                Tokens.parse("entity", view.entity(), HistoryEntity.values()), _ -> new ArrayList<>()).add(view.id()));
        Map<TestScopeRepository.Owner, List<RecordEvidence.LastResult>> lastResults = evidence.lastResultsUpTo(stored.projectId(),
                found, stored.recordedAt());
        List<TargetView> visibleTargets = shown.stream().map(view -> withResults(view, lastResults)).toList();
        return new Detail(stored.id(), stored.projectId(), stored.verdict().name(), stored.methodSummary(),
                stored.environment(),
                stored.performedAt(), stored.recordedAt(), stored.createdBy(),
                visibleTargets,
                verifications.items(stored.id()).stream().map(i -> new ItemView(i.no(), i.what(), i.how(), i.expected(),
                        i.actual(), i.outcome().name(), i.ruleId(), i.ruleVerNo())).toList(),
                verifications.evidence(stored.id()),
                retractionOf(stored.id()),
                // a record and its CREATE row are written in one transaction
                verifications.creation(stored.id()).orElseThrow(),
                workRules.ruleCheckTable(stored.projectId(), null, null, stored.id()));
    }

    /** The records and waived completions that match, newest first. */
    public ListPage list(Query q) {
        return list(q, null);
    }

    /** The records and waived completions that match within {@code allowedProjects}, newest first. */
    public ListPage list(Query q, @Nullable Set<ProjectId> allowedProjects) {
        return list(q, new Choices(FilterValues.one(q.targetKind()), FilterValues.one(q.actor())), allowedProjects);
    }

    /** The list narrowed by any of the chosen values, in the place of the single ones of {@code q}. */
    public ListPage list(Query q, Choices chosen, @Nullable Set<ProjectId> allowedProjects) {
        VerificationQueryRepository.Filter filter = filter(q, chosen, allowedProjects);
        MaxRows maxRows = cursors.maxRows(q.maxRows());
        Optional<Cursors.Position> position = cursors.decode(q.cursor(), PageCursor.Kind.VERIFICATIONS, filter);
        VerificationQueryRepository.Cursor after = position.isPresent() ? cursor(position.orElseThrow()) : null;
        KeysetPage<VerificationQueryRepository.Row> page = queries.page(filter, maxRows, after);
        List<String> recordIds = new ArrayList<>();
        for (VerificationQueryRepository.Row row : page.rows()) {
            if (!row.waiver()) {
                recordIds.add(Objects.requireNonNull(row.id(), "id"));
            }
        }
        Map<String, List<VerificationRepository.Target>> targets = verifications.targetsOf(recordIds);
        List<VerificationRepository.Target> allTargets = new ArrayList<>();
        for (VerificationQueryRepository.Row row : page.rows()) {
            if (row.waiver()) {
                allTargets.add(new VerificationRepository.Target(
                        Objects.requireNonNull(row.targetEntity(), "targetEntity"),
                        Objects.requireNonNull(row.targetId(), "targetId")));
            } else {
                allTargets.addAll(targets.getOrDefault(row.id(), List.of()));
            }
        }
        Map<TargetKey, EntityLookupRepository.TargetSummaryRow> hydrated = hydrateTargets(allTargets);
        List<Row> rows = page.rows().stream().map(row -> row(row, targets, hydrated, allowedProjects)).toList();
        String next = null;
        if (page.truncated()) {
            VerificationQueryRepository.Cursor last = page.rows().getLast().cursor();
            next = cursors.encode(PageCursor.Kind.VERIFICATIONS, filter,
                    ChronoUnit.MICROS.between(Instant.EPOCH, last.at()) + (last.waiver() ? "W" : "V"), last.key());
        }
        VerificationQueryRepository.Counts counts = queries.counts(filter);
        return new ListPage(rows, page.truncated(), next, counts.passed(), counts.failed(), counts.retracted(),
                counts.waived());
    }

    private VerificationQueryRepository.Filter filter(Query q, Choices chosen, @Nullable Set<ProjectId> allowedProjects) {
        String project = VisibleText.text("project", q.project(), false, true);
        if (project != null) {
            ProjectId id = ProjectId.of(project);
            if (!projects.existsById(id)) {
                throw new LookupException(LookupCode.NOT_FOUND, List.of("project", project));
            }
        }
        List<DeliverableTarget> kinds = chosen.targetKind().stream()
                .filter(raw -> !VisibleText.isBlank("target_kind", raw))
                .map(raw -> Tokens.parse("target_kind", raw, DeliverableTarget.values())).toList();
        VerificationShow show = VisibleText.isBlank("show", q.show()) ? null
                : Tokens.parseName("show", q.show(), VerificationShow.values());
        Instant from = VisibleText.isBlank("from", q.from()) ? null : UtcInstant.parse("from", q.from()).value();
        Instant until = VisibleText.isBlank("until", q.until()) ? null : UtcInstant.parse("until", q.until()).value();
        Set<String> allowedNames = allowedProjects == null ? null
                : allowedProjects.stream().map(ProjectId::value).collect(java.util.stream.Collectors.toUnmodifiableSet());
        List<String> actors = chosen.actor().stream().map(raw -> VisibleText.text("actor", raw, false, true))
                .filter(Objects::nonNull).toList();
        return new VerificationQueryRepository.Filter(project, VisibleText.text("target_id", q.targetId(), false, true), kinds,
                show, actors, from, until, q.latestOnly(), allowedNames);
    }

    private static VerificationQueryRepository.Cursor cursor(Cursors.Position position) {
        String sortKey = position.sortKey();
        if (sortKey == null || sortKey.length() < 2) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED);
        }
        char kind = sortKey.charAt(sortKey.length() - 1);
        String micros = sortKey.substring(0, sortKey.length() - 1);
        if ((kind != 'W' && kind != 'V') || !CURSOR_MICROS.matcher(micros).matches()) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED);
        }
        if (kind == 'W' && !CURSOR_WAIVER_ID.matcher(position.id()).matches()) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED);
        }
        long epochMicros;
        try {
            epochMicros = Long.parseLong(micros);
        } catch (NumberFormatException invalid) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED, invalid);
        }
        Instant at;
        try {
            at = Instant.EPOCH.plus(epochMicros, ChronoUnit.MICROS);
        } catch (ArithmeticException | DateTimeException invalid) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED, invalid);
        }
        if (at.isBefore(MIN_CURSOR_INSTANT) || at.isAfter(MAX_CURSOR_INSTANT)) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED);
        }
        return new VerificationQueryRepository.Cursor(at, kind == 'W', position.id());
    }

    private Row row(VerificationQueryRepository.Row row, Map<String, List<VerificationRepository.Target>> targets,
            Map<TargetKey, EntityLookupRepository.TargetSummaryRow> hydrated,
            @Nullable Set<ProjectId> allowedProjects) {
        if (row.waiver()) {
            VerificationRepository.Target waiverTarget = new VerificationRepository.Target(
                    Objects.requireNonNull(row.targetEntity(), "targetEntity"),
                    Objects.requireNonNull(row.targetId(), "targetId"));
            List<TargetView> waiverViews = isTargetAllowed(waiverTarget, hydrated, allowedProjects)
                    ? List.of(targetView(waiverTarget, hydrated)) : List.of();
            return new Row(VerificationRowKind.WAIVER.wireValue(), row.at(), null, row.historyId(), row.projectId(),
                    null, false, row.actor(), null, 0, 0,
                    0, 0, 0, waiverViews,
                    row.toState(), row.reason());
        }
        return new Row(VerificationRowKind.VERIFICATION.wireValue(), row.at(), row.id(), null, row.projectId(),
                Objects.requireNonNull(row.verdict(), "verdict").name(), row.retracted(), row.actor(),
                row.performedAt(), row.items(), row.passed(), row.failed(), row.notApplicable(), row.evidence(),
                targets.getOrDefault(row.id(), List.of()).stream()
                        .filter(t -> isTargetAllowed(t, hydrated, allowedProjects))
                        .map(t -> targetView(t, hydrated)).toList(), null, null);
    }

    private static boolean isTargetAllowed(VerificationRepository.Target target,
            Map<TargetKey, EntityLookupRepository.TargetSummaryRow> hydrated,
            @Nullable Set<ProjectId> allowedProjects) {
        if (allowedProjects == null) {
            return true;
        }
        EntityLookupRepository.TargetSummaryRow found = hydrated.get(
                new TargetKey(target.entity().historyEntity(), target.id()));
        return found != null && found.projectId() != null && allowedProjects.contains(ProjectId.of(found.projectId()));
    }

    private Map<TargetKey, EntityLookupRepository.TargetSummaryRow> hydrateTargets(
            Collection<VerificationRepository.Target> targets) {
        if (targets.isEmpty()) {
            return Map.of();
        }
        Set<String> issueIds = new LinkedHashSet<>();
        Set<String> specIds = new LinkedHashSet<>();
        Set<String> taskIds = new LinkedHashSet<>();
        for (VerificationRepository.Target target : targets) {
            switch (target.entity()) {
                case ISSUE -> issueIds.add(target.id());
                case SPEC -> specIds.add(target.id());
                case TASK -> taskIds.add(target.id());
            }
        }
        Map<TargetKey, EntityLookupRepository.TargetSummaryRow> byKey = new HashMap<>();
        for (EntityLookupRepository.TargetSummaryRow row : lookup.targetSummaries(issueIds, specIds, taskIds)) {
            byKey.put(new TargetKey(row.entity(), row.id()), row);
        }
        return byKey;
    }

    /** The target with the last results of its cases up to the time the record was made; none for a target that is gone. */
    private static TargetView withResults(TargetView view, Map<TestScopeRepository.Owner, List<RecordEvidence.LastResult>> last) {
        if (!view.found()) {
            return view;
        }
        HistoryEntity entity = Tokens.parse("entity", view.entity(), HistoryEntity.values());
        return new TargetView(view.entity(), view.id(), view.title(), view.state(), true,
                last.getOrDefault(new TestScopeRepository.Owner(entity.name(), view.id()), List.of()));
    }

    private static TargetView targetView(VerificationRepository.Target target,
            Map<TargetKey, EntityLookupRepository.TargetSummaryRow> hydrated) {
        HistoryEntity entity = target.entity().historyEntity();
        EntityLookupRepository.TargetSummaryRow found = hydrated.get(new TargetKey(entity, target.id()));
        if (found != null) {
            return new TargetView(entity.token(), target.id(), found.title(), found.state(), true, List.of());
        }
        return new TargetView(entity.token(), target.id(), null, null, false, List.of());
    }

    private static Summary summary(VerificationRepository.Summary s) {
        return new Summary(s.id(), s.verdict().name(), s.performedAt(), s.recordedAt(), s.createdBy(), s.retracted(),
                s.items(), s.passed(), s.failed(), s.notApplicable());
    }

    private static WaiverView waiver(VerificationRepository.Waiver w) {
        return new WaiverView(w.historyId(), w.projectId(), w.targetEntity().name(), w.targetId(), w.toState(),
                w.reason(), w.waivedBy(), w.waivedAt());
    }
}
