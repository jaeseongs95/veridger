// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.veridger.application.write.VerificationGate;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.database.repository.VerificationQueryRepository;
import org.veridger.domain.rule.VerificationShow;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.VerificationGap;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.UtcInstant;
import org.veridger.domain.value.VerificationId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads the verification records (S-0023) for the MCP tools and the admin console: one record with its check items, evidence and
 * retraction; the records and waivers of one issue, specification or task; and the list of records and waived completions.
 */
@Service
@Transactional(readOnly = true)
public class VerificationReadService {

    /** The kinds a record can be about. */
    private static final HistoryEntity[] TARGET_KINDS = {HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK};

    /** A target of a record with the title and state it has now; {@code found} is false when the row is not there. */
    public record TargetView(String entity, String id, String title, String state, boolean found) {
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
    public record ForTarget(boolean required, boolean enforced, String status, Summary latest, List<Summary> recent,
            long total, List<WaiverView> waivers) {

        /** The newest records but the latest standing one (shown on its own), newest first. */
        public List<Summary> earlier() {
            return recent.stream().filter(summary -> latest == null || !Objects.equals(summary.id(), latest.id())).toList();
        }
    }

    public record ItemView(int no, String what, String how, String expected, String actual, String outcome) {
    }

    public record RetractionView(long historyId, String reason, String retractedBy, Instant retractedAt) {
    }

    /** One record in full. */
    public record Detail(String id, String projectId, String result, String methodSummary, String environment,
            Instant performedAt, Instant recordedAt, String performedBy, List<TargetView> targets, List<ItemView> items,
            List<String> attachmentIds, RetractionView retraction, Long historyId) {
    }

    /** One row of the list: a record (with its targets) or a waived completion. */
    public record Row(String kind, Instant at, String id, Long historyId, String projectId, String result, boolean retracted,
            String actor, Instant performedAt, int items, int passed, int failed, int notApplicable, int evidence,
            List<TargetView> targets, String toState, String reason) {
    }

    /** A page of the list with the counts of every kind for the same filters. */
    public record ListPage(List<Row> rows, boolean truncated, String nextCursor, long passed, long failed, long retracted,
            long waived) {
    }

    /**
     * The filters of the list, as the caller gives them (null: not given). {@code show} is {@code PASS}, {@code FAIL},
     * {@code RETRACTED} or {@code WAIVED}; {@code targetKind} is {@code issue}, {@code spec} or {@code task}; {@code from} and
     * {@code until} are times with a zone.
     */
    public record Query(String project, String targetId, String targetKind, String show, String actor, String from,
            String until, Integer maxRows, String cursor, boolean latestOnly) {

        public Query(String project, String targetId, String targetKind, String show, String actor, String from,
                String until, Integer maxRows, String cursor) {
            this(project, targetId, targetKind, show, actor, from, until, maxRows, cursor, false);
        }
    }

    private final VerificationRepository verifications;
    private final VerificationQueryRepository queries;
    private final VerificationGate gate;
    private final IssueRepository issues;
    private final SpecRepository specs;
    private final TaskRepository tasks;
    private final ProjectRepository projects;
    private final Cursors cursors;

    public VerificationReadService(VerificationRepository verifications, VerificationQueryRepository queries,
            VerificationGate gate, IssueRepository issues, SpecRepository specs, TaskRepository tasks,
            ProjectRepository projects, Cursors cursors) {
        this.verifications = verifications;
        this.queries = queries;
        this.gate = gate;
        this.issues = issues;
        this.specs = specs;
        this.tasks = tasks;
        this.projects = projects;
        this.cursors = cursors;
    }

    /**
     * The verification state of {@code entity} {@code id} of {@code project}, with at most {@code recent} newest records.
     */
    public ForTarget forTarget(HistoryEntity entity, String id, String project, int recent) {
        VerificationGate.Status status = gate.status(entity, id, ProjectId.of(project));
        String kind = entity.name();
        List<Summary> newest = verifications.recent(kind, id, MaxRows.of(recent)).stream()
                .map(VerificationReadService::summary).toList();
        Summary latest = status.latestId() == null ? null : latestOf(newest, status.latestId(), kind, id);
        boolean enforced = entity != HistoryEntity.SPEC;
        return new ForTarget(status.required(), enforced, status.gap().map(VerificationGap::name).orElse("PASSED"), latest,
                newest, verifications.countFor(kind, id),
                verifications.waivers(kind, id).stream().map(VerificationReadService::waiver).toList());
    }

    /**
     * The summary of the latest standing record {@code latestId}: from the newest records when it is among them, else from all
     * records of the target (the newer ones were retracted).
     */
    private Summary latestOf(List<Summary> newest, String latestId, String kind, String id) {
        Optional<Summary> shown = newest.stream().filter(s -> Objects.equals(s.id(), latestId)).findFirst();
        if (shown.isPresent()) {
            return shown.orElseThrow();
        }
        // the latest standing record is a record of the target, so it is among all of them
        return summary(verifications.recent(kind, id, MaxRows.of(MaxRows.MAX)).stream()
                .filter(s -> Objects.equals(s.id(), latestId)).findFirst().orElseThrow());
    }

    /** The retraction of a record, or null while it stands. */
    private RetractionView retractionOf(String id) {
        Optional<VerificationRepository.Retraction> found = verifications.retraction(id);
        if (found.isEmpty()) {
            return null;
        }
        VerificationRepository.Retraction r = found.orElseThrow();
        return new RetractionView(r.historyId(), r.reason(), r.retractedBy(), r.retractedAt());
    }

    /** One record in full. */
    public Detail detail(String rawId) {
        VerificationId id = VerificationId.of(rawId);
        VerificationRepository.Stored stored = verifications.find(id.value())
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("verification", id.value())));
        return new Detail(stored.id(), stored.projectId(), stored.verdict(), stored.methodSummary(), stored.environment(),
                stored.performedAt(), stored.recordedAt(), stored.createdBy(),
                verifications.targets(stored.id()).stream().map(this::targetView).toList(),
                verifications.items(stored.id()).stream().map(i -> new ItemView(i.no(), i.what(), i.how(), i.expected(),
                        i.actual(), i.outcome())).toList(),
                verifications.evidence(stored.id()),
                retractionOf(stored.id()),
                // a record and its CREATE row are written in one transaction
                verifications.creation(stored.id()).orElseThrow());
    }

    /** The records and waived completions that match, newest first. */
    public ListPage list(Query q) {
        VerificationQueryRepository.Filter filter = filter(q);
        MaxRows maxRows = cursors.maxRows(q.maxRows());
        Optional<Cursors.Position> position = cursors.decode(q.cursor(), PageCursor.Kind.VERIFICATIONS, filter);
        VerificationQueryRepository.Cursor after = position.isPresent() ? cursor(position.orElseThrow()) : null;
        KeysetPage<VerificationQueryRepository.Row> page = queries.page(filter, maxRows, after);
        Map<String, List<VerificationRepository.Target>> targets = verifications.targetsOf(page.rows().stream()
                .filter(row -> !row.waiver()).map(VerificationQueryRepository.Row::id).toList());
        List<Row> rows = page.rows().stream().map(row -> row(row, targets)).toList();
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

    private VerificationQueryRepository.Filter filter(Query q) {
        String project = blankToNull(q.project());
        if (project != null) {
            ProjectId id = ProjectId.of(project);
            if (!projects.existsById(id)) {
                throw new LookupException(LookupCode.NOT_FOUND, List.of("project", project));
            }
        }
        String kind = blankToNull(q.targetKind()) == null ? null
                : Tokens.parse("target_kind", q.targetKind(), TARGET_KINDS).name();
        VerificationShow show = blankToNull(q.show()) == null ? null
                : Tokens.parseName("show", q.show(), VerificationShow.values());
        Instant from = blankToNull(q.from()) == null ? null : UtcInstant.parse("from", q.from()).value();
        Instant until = blankToNull(q.until()) == null ? null : UtcInstant.parse("until", q.until()).value();
        return new VerificationQueryRepository.Filter(project, blankToNull(q.targetId()), kind, show, blankToNull(q.actor()),
                from, until, q.latestOnly());
    }

    private static VerificationQueryRepository.Cursor cursor(Cursors.Position position) {
        String sortKey = position.sortKey();
        if (sortKey == null || sortKey.length() < 2) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED);
        }
        char kind = sortKey.charAt(sortKey.length() - 1);
        String micros = sortKey.substring(0, sortKey.length() - 1);
        if ((kind != 'W' && kind != 'V') || !micros.matches("-?[0-9]{1,19}")) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED);
        }
        if (kind == 'W' && !position.id().matches("[0-9]{1,18}")) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED);
        }
        return new VerificationQueryRepository.Cursor(Instant.EPOCH.plus(Long.parseLong(micros), ChronoUnit.MICROS),
                kind == 'W', position.id());
    }

    private Row row(VerificationQueryRepository.Row row, Map<String, List<VerificationRepository.Target>> targets) {
        if (row.waiver()) {
            return new Row("waiver", row.at(), null, row.historyId(), row.projectId(), null, false, row.actor(), null, 0, 0,
                    0, 0, 0, List.of(targetView(new VerificationRepository.Target(row.targetEntity(), row.targetId()))),
                    row.toState(), row.reason());
        }
        return new Row("verification", row.at(), row.id(), null, row.projectId(), row.verdict(), row.retracted(), row.actor(),
                row.performedAt(), row.items(), row.passed(), row.failed(), row.notApplicable(), row.evidence(),
                targets.getOrDefault(row.id(), List.of()).stream().map(this::targetView).toList(), null, null);
    }

    private TargetView targetView(VerificationRepository.Target target) {
        String token = HistoryEntity.valueOf(target.entity()).token();
        Optional<TargetView> found = switch (HistoryEntity.valueOf(target.entity())) {
            case ISSUE -> IssueId.parse(target.id()).flatMap(issues::findById)
                    .map(i -> new TargetView(token, target.id(), i.title(), i.status().name(), true));
            case SPEC -> SpecId.parse(target.id()).flatMap(specs::findById)
                    .map(s -> new TargetView(token, target.id(), s.title(), s.status().name(), true));
            default -> TaskId.parse(target.id()).flatMap(tasks::findById)
                    .map(t -> new TargetView(token, target.id(), t.title(), t.state().name(), true));
        };
        return found.orElseGet(() -> new TargetView(token, target.id(), null, null, false));
    }

    private static Summary summary(VerificationRepository.Summary s) {
        return new Summary(s.id(), s.verdict(), s.performedAt(), s.recordedAt(), s.createdBy(), s.retracted(), s.items(),
                s.passed(), s.failed(), s.notApplicable());
    }

    private static WaiverView waiver(VerificationRepository.Waiver w) {
        return new WaiverView(w.historyId(), w.projectId(), w.targetEntity(), w.targetId(), w.toState(), w.reason(),
                w.waivedBy(), w.waivedAt());
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }
}
