// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.EntryMilestones;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.history.Snapshot;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.write.WriteResult.AdrResult;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.AdrRepository.LinkKind;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Adr;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.MilestoneIds;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;
import org.springframework.stereotype.Component;
import org.veridger.database.validation.ViolationTranslator;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;

/**
 * Creates or changes an architecture decision record ({@code ledger_adr_save}).
 *
 * <p>The rules of the record: its title and text change only while it is {@code PROPOSED}; a decided record is kept as it
 * was decided ({@code ADR_DECIDED}). The status moves {@code PROPOSED} to {@code ACCEPTED} or {@code REJECTED}, and
 * {@code ACCEPTED} to {@code SUPERSEDED} or {@code DEPRECATED} (see {@link AdrStatus}); a decision records the server time.
 * A record is superseded only by an accepted record of the same project, and the record that supersedes is stored once,
 * on the superseded row ({@code superseded_by}): the call that accepts B and names A in {@code supersedes}, or the call that
 * moves A to {@code SUPERSEDED} with {@code superseded_by = B}, writes both rows and the history of both in its one
 * transaction. The links to issues, specifications, tasks and milestones may change in any status.
 *
 * <p>Locks: every write of a record pins its project first (Tier 1, the first lock of {@code LockOrder}); records never move
 * to another project and a record supersedes only records of its own project, so all the writes that could supersede the
 * same record, or the two ends of one chain, run one after the other. The second sees what the first committed: a record
 * that is superseded already is no longer {@code ACCEPTED} and is refused, so a record is never superseded twice and no
 * chain closes on itself. The grants are stamped after the pin; the number of a new record, the rows of the records (each
 * write conditional on the version that was read) and the history rows follow.
 */
@Component
public class AdrSaveOperation extends WriteOperation<AdrSaveCommand, AdrResult> {

    private static final String CLEARED = "\u0000";

    private final WriteGate gate;
    private final Rows rows;
    private final AdrRepository adrs;
    private final IdAllocator ids;
    private final HistoryWriter history;
    private final MilestoneRepository milestones;
    private final Validator validator;
    private final ViolationTranslator translator;
    private final Clock clock;

    public AdrSaveOperation(WriteGate gate, ReceiptService receipts, Rows rows, AdrRepository adrs, IdAllocator ids,
            HistoryWriter history, MilestoneRepository milestones, Validator validator,
            ViolationTranslator translator, Clock clock) {
        super(gate, receipts, ReceiptOperation.ADR_SAVE, AdrResult.class);
        this.gate = gate;
        this.rows = rows;
        this.adrs = adrs;
        this.ids = ids;
        this.history = history;
        this.milestones = milestones;
        this.validator = validator;
        this.translator = translator;
        this.clock = clock;
    }

    /** A text field of the command: whether it was given, and its value ({@code null} clears it). */
    private record Text(boolean given, @Nullable String value) {

        static final Text ABSENT = new Text(false, null);

        @Nullable String or(@Nullable String current) {
            return given ? value : current;
        }
    }

    /** A link of the command after validation. */
    private record LinkChange(String kind, String id, boolean remove) {

        String key() {
            return kind + ":" + id;
        }
    }

    /** The validated input of a call. */
    private record Input(@Nullable AdrId id, @Nullable Long expectedVersion, @Nullable ProjectId project,
            @Nullable String title, Text context, Text decision, Text alternatives, Text consequences, Text owner,
            Text originRef, @Nullable AdrStatus status, List<AdrId> supersedes, @Nullable AdrId supersededBy,
            List<LinkChange> links) implements SelfConsistent {

        /** What the call asks for: a call that names another record but no status would else be ignored. */
        @Override
        public List<ValidationIssue> inconsistencies() {
            return new Inconsistencies()
                    .when((supersededBy == null) == (status == AdrStatus.SUPERSEDED), "superseded_by",
                            ValidationReason.SET_EXACTLY_WHEN_STATUS_IS, AdrStatus.SUPERSEDED.name())
                    .when(supersededBy != null && Objects.equals(supersededBy, id), "superseded_by",
                            ValidationReason.MUST_DIFFER_FROM, "id")
                    .list();
        }

        boolean create() {
            return id == null;
        }

        boolean changesText() {
            return title != null || context.given() || decision.given() || alternatives.given() || consequences.given();
        }

        boolean changesDetails() {
            return changesText() || owner.given() || originRef.given();
        }
    }

    @Override
    protected Resolution resolve(AdrSaveCommand c) {
        if (c.isCreate()) {
            ProjectId project = requiredProject(c.projectId());
            Target create = new Target(project, Scope.ADR_CREATE);
            return needsUpdateOnCreate(c) ? Resolution.of(create, new Target(project, Scope.ADR_UPDATE)) : Resolution.of(create);
        }
        AdrId id = AdrId.of(c.id());
        return adrs.findById(id)
                .map(row -> Resolution.found(row.projectId(), HistoryEntity.ADR.token(), id.value(), Scope.ADR_UPDATE))
                .orElseGet(() -> Resolution.failed(Rows.notFound(HistoryEntity.ADR.token(), id.value())));
    }

    /**
     * A new record that is decided at once, supersedes records or gets links needs the update grant as well: deciding a
     * record (approving it) is an update of the record.
     */
    private static boolean needsUpdateOnCreate(AdrSaveCommand c) {
        return (c.status() != null && !Objects.equals(AdrStatus.PROPOSED.name(), c.status()))
                || !c.supersedes().isEmpty() || !c.links().isEmpty();
    }

    private static ProjectId requiredProject(@Nullable String raw) {
        if (VisibleText.isBlank("project_id", raw)) {
            throw ValidationException.invalid("project_id", ValidationReason.REQUIRED);
        }
        return ProjectId.of(raw);
    }

    @Override
    protected Prepared<AdrResult> prepare(AdrSaveCommand c) {
        Input input = parse(c);
        Set<ConstraintViolation<Input>> violations = validator.validate(input);
        if (!violations.isEmpty()) {
            throw translator.translate(violations);
        }
        CanonicalPayload.Fields fields = CanonicalPayload.Fields.empty()
                .text("title", input.title())
                .text("context", payload(input.context()))
                .text("decision", payload(input.decision()))
                .text("alternatives", payload(input.alternatives()))
                .text("consequences", payload(input.consequences()))
                .text("owner_actor_id", payload(input.owner()))
                .text("origin_ref", payload(input.originRef()));
        List<CanonicalPayload> supersedes = input.supersedes().stream()
                .<CanonicalPayload>map(id -> new CanonicalPayload.Text(id.value())).toList();
        List<CanonicalPayload> links = input.links().stream().<CanonicalPayload>map(link -> CanonicalPayload.Fields
                .empty().text("kind", link.kind()).text("id", link.id()).text("remove", Boolean.toString(link.remove())))
                .toList();
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty()
                .text("id", input.id() == null ? null : input.id().value())
                .text("v", input.expectedVersion() == null ? null : Long.toString(input.expectedVersion()))
                .text("project_id", input.project() == null ? null : input.project().value())
                .with("fields", fields)
                .text("status", input.status() == null ? null : input.status().name())
                .with("supersedes", supersedes.isEmpty() ? null : new CanonicalPayload.Items(supersedes))
                .text("superseded_by", input.supersededBy() == null ? null : input.supersededBy().value())
                .with("links", links.isEmpty() ? null : new CanonicalPayload.Items(links));
        return new Prepared<>(payload, ctx -> input.create() ? create(ctx, input) : change(ctx, input));
    }

    private static @Nullable String payload(Text text) {
        if (!text.given()) {
            return null;
        }
        return text.value() == null ? CLEARED : text.value();
    }

    private static Input parse(AdrSaveCommand c) {
        boolean create = c.isCreate();
        AdrId id = create ? null : AdrId.of(c.id());
        Long expected = c.expectedVersion();
        if (create && expected != null && expected != 0) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED_TO_EDIT);
        }
        if (!create && expected == null) {
            throw ValidationException.invalid("expected_version", ValidationReason.REQUIRED_TO_EDIT);
        }
        if (!create && expected < 0) {
            throw ValidationException.invalid("expected_version", ValidationReason.MUST_NOT_BE_NEGATIVE);
        }
        ProjectId project = create ? requiredProject(c.projectId())
                : VisibleText.isBlank("project_id", c.projectId()) ? null : ProjectId.of(c.projectId());
        String title = create || c.title() != null ? TextRule.TITLE.required(c.title()) : null;
        AdrStatus status = c.status() == null ? null : Tokens.parse("status", c.status(), AdrStatus.values());
        List<AdrId> supersedes = supersedes(c, id);
        AdrId supersededBy = VisibleText.isBlank("superseded_by", c.supersededBy()) ? null
                : AdrId.of(c.supersededBy());
        if (!supersedes.isEmpty() && status != null && status != AdrStatus.ACCEPTED) {
            throw ValidationException.invalid("supersedes", ValidationReason.EXISTS_ONLY_FOR,
                    "status " + AdrStatus.ACCEPTED.name());
        }
        return new Input(id, create ? null : expected, project, title, text(c.context(), TextRule.CONTEXT),
                text(c.decision(), TextRule.DECISION), text(c.alternatives(), TextRule.ALTERNATIVES),
                text(c.consequences(), TextRule.CONSEQUENCES), owner(c.ownerActorId()),
                text(c.originRef(), TextRule.ORIGIN_REF), status, supersedes, supersededBy, links(c.links()));
    }

    private static Text text(@Nullable String raw, TextRule rule) {
        return raw == null ? Text.ABSENT : new Text(true, rule.optional(raw));
    }

    private static Text owner(@Nullable String raw) {
        if (raw == null) {
            return Text.ABSENT;
        }
        return new Text(true, VisibleText.isBlank("owner_actor_id", raw) ? null : AuthorId.of(raw).value());
    }

    private static List<AdrId> supersedes(AdrSaveCommand c, @Nullable AdrId self) {
        if (c.supersedes().size() > AdrSaveCommand.MAX_SUPERSEDES) {
            throw ValidationException.invalid("supersedes", ValidationReason.MUST_HOLD_ITEMS, "0",
                    Integer.toString(AdrSaveCommand.MAX_SUPERSEDES));
        }
        List<AdrId> out = new ArrayList<>();
        for (String raw : c.supersedes()) {
            AdrId other = AdrId.parse(raw).orElseThrow(AdrId::malformed);
            if (Objects.equals(other, self)) {
                throw ValidationException.invalid("supersedes", ValidationReason.MUST_DIFFER_FROM, "id");
            }
            if (out.contains(other)) {
                throw ValidationException.invalid("supersedes", ValidationReason.MUST_DIFFER_FROM, other.value());
            }
            out.add(other);
        }
        out.sort(Comparator.comparing(AdrId::value));
        return List.copyOf(out);
    }

    private static List<LinkChange> links(List<AdrSaveCommand.@Nullable LinkInput> raw) {
        if (raw.size() > AdrSaveCommand.MAX_LINKS) {
            throw ValidationException.invalid("links", ValidationReason.MUST_HOLD_ITEMS, "0",
                    Integer.toString(AdrSaveCommand.MAX_LINKS));
        }
        Map<String, LinkChange> out = new LinkedHashMap<>();
        for (AdrSaveCommand.LinkInput link : raw) {
            if (link == null || link.kind() == null || link.id() == null || VisibleText.isBlank("links.id", link.id())) {
                throw ValidationException.invalid("links", ValidationReason.REQUIRED);
            }
            String id = linkTarget(link.kind(), link.id());
            LinkChange change = new LinkChange(link.kind(), id, link.removing());
            if (out.putIfAbsent(change.key(), change) != null) {
                throw ValidationException.invalid("links", ValidationReason.MUST_DIFFER_FROM, change.key());
            }
        }
        return List.copyOf(out.values());
    }

    /** The kinds of link of a call: the three kinds of record ({@link LinkKind}) and {@code milestone}. */
    private static final List<String> LINK_KINDS = List.of("issue", "spec", "task", "milestone");
    private static final Map<String, UnaryOperator<String>> LINK_TARGET_PARSERS = Map.of(
            "issue", raw -> IssueId.parse(raw).orElseThrow(IssueId::malformed).value(),
            "spec", raw -> SpecId.of(raw).value(),
            "task", raw -> TaskId.of(raw).value(),
            "milestone", raw -> MilestoneIds.required("links.id", raw));

    /** The id of the target of a link in its canonical form, or the milestone id / name for a milestone. */
    private static String linkTarget(String kind, String raw) {
        UnaryOperator<String> parser = LINK_TARGET_PARSERS.get(kind);
        if (parser == null) {
            throw ValidationException.invalid("links.kind", ValidationReason.UNKNOWN_VALUE, LINK_KINDS, kind);
        }
        return parser.apply(raw);
    }

    private AdrResult create(WriteContext ctx, Input in) {
        Instant now = clock.instant();
        Project project = rows.project(Objects.requireNonNull(in.project()));
        ctx.pinProject(rows, project.id());
        authorize(ctx, project.id(), in);
        AdrId id = AdrId.of(project.code(), ids.nextAdrNo(project.code()));
        Adr row = new Adr(id, project.id(), Objects.requireNonNull(in.title()), AdrStatus.PROPOSED, in.context().value(),
                in.decision().value(), in.alternatives().value(), in.consequences().value(), null, null,
                in.owner().value(), in.originRef().value(), 1, now, now, ctx.author().value());
        IssuedIds.insert(() -> {
            adrs.insert(row);
            return row;
        }, HistoryEntity.ADR, project.code(), id.value());
        ChangeSet changes = ChangeSet.empty().with("title", null, row.title())
                .withIfChanged("context", null, row.context()).withIfChanged("decision", null, row.decision())
                .withIfChanged("alternatives", null, row.alternatives())
                .withIfChanged("consequences", null, row.consequences())
                .withIfChanged("owner_actor_id", null, row.ownerActorId())
                .withIfChanged("origin_ref", null, row.originRef());
        long first = ctx.appendHistory(history, entry(row, HistoryOp.CREATE, changes));
        Outcome outcome = decide(ctx, row, in, now);
        linkAll(ctx, outcome.after(), in.links());
        return result(ctx, outcome, first);
    }

    private AdrResult change(WriteContext ctx, Input in) {
        Instant now = clock.instant();
        AdrId id = Objects.requireNonNull(in.id());
        Adr hint = load(id);
        ctx.pinProject(rows, hint.projectId());
        // read again under the pin: what a write of the project committed before it is seen now
        Adr row = load(id);
        Rows.requireVersion(HistoryEntity.ADR.token(), row.id().value(), in.expectedVersion(), row.version());
        if (in.project() != null && !Objects.equals(in.project(), row.projectId())) {
            throw new TransitionException(TransitionCode.PROJECT_MOVE_FORBIDDEN, List.of());
        }
        authorize(ctx, row.projectId(), in);
        long first = -1;
        Adr current = row;
        if (in.changesDetails()) {
            if (in.changesText()) {
                row.requireEditable();
            }
            Adr edited = row.edited(Objects.requireNonNullElse(in.title(), row.title()), in.context().or(row.context()),
                    in.decision().or(row.decision()), in.alternatives().or(row.alternatives()),
                    in.consequences().or(row.consequences()), in.owner().or(row.ownerActorId()),
                    in.originRef().or(row.originRef()), now);
            ChangeSet changes = ChangeSet.empty().withIfChanged("title", row.title(), edited.title())
                    .withIfChanged("context", row.context(), edited.context())
                    .withIfChanged("decision", row.decision(), edited.decision())
                    .withIfChanged("alternatives", row.alternatives(), edited.alternatives())
                    .withIfChanged("consequences", row.consequences(), edited.consequences())
                    .withIfChanged("owner_actor_id", row.ownerActorId(), edited.ownerActorId())
                    .withIfChanged("origin_ref", row.originRef(), edited.originRef());
            if (!changes.isEmpty()) {
                first = ctx.appendHistory(history, entry(row, HistoryOp.EDIT, changes).withBefore(Snapshot.AdrRow.of(row)));
                current = edited;
            }
        }
        Outcome outcome = decide(ctx, current, in, now);
        long firstOfStatus = outcome.historyId();
        LinkOutcome linked = linkAll(ctx, outcome.after(), in.links());
        boolean written = current != row || outcome.moved();
        if (!written && outcome.superseded().isEmpty() && linked.changed() == 0) {
            throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
        }
        if (written) {
            write(row, outcome.after());
        }
        long firstHistory = first >= 0 ? first : (firstOfStatus >= 0 ? firstOfStatus : linked.firstHistoryId());
        return result(ctx, outcome.withVersion(written ? row.version() + 1 : row.version()), firstHistory);
    }

    /** What the status part of a call did. */
    private record Outcome(Adr after, boolean moved, List<String> superseded, long historyId, long version) {

        Outcome withVersion(long newVersion) {
            return new Outcome(after, moved, superseded, historyId, newVersion);
        }
    }

    /**
     * Moves the record to the status of the call, supersedes the records it names, or records the record that supersedes it.
     * The rows of the other records are written here (in the order of their ids); the row of this record is written by the
     * caller (it is new, or it is written once with the change of its text).
     */
    private Outcome decide(WriteContext ctx, Adr row, Input in, Instant now) {
        AdrStatus to = in.status() == null ? row.status() : in.status();
        boolean moved = to != row.status();
        if (moved && !row.status().allows(to)) {
            throw new TransitionException(TransitionCode.TRANSITION_INVALID, List.of(row.status().name(), to.name()));
        }
        if (!in.supersedes().isEmpty() && to != AdrStatus.ACCEPTED) {
            throw new TransitionException(TransitionCode.ADR_NOT_ACCEPTED, List.of(row.id().value(), to.name()));
        }
        AdrId by = null;
        if (in.supersededBy() != null) {
            Adr successor = sameProject(ctx, row, in.supersededBy(), "superseded_by");
            if (successor.status() != AdrStatus.ACCEPTED) {
                throw new TransitionException(TransitionCode.ADR_NOT_ACCEPTED,
                        List.of(successor.id().value(), successor.status().name()));
            }
            by = successor.id();
        }
        List<Adr> replaced = new ArrayList<>();
        for (AdrId other : in.supersedes()) {
            Adr old = sameProject(ctx, row, other, "supersedes");
            if (old.status() != AdrStatus.ACCEPTED) {
                throw new TransitionException(TransitionCode.ADR_NOT_ACCEPTED,
                        List.of(old.id().value(), old.status().name()));
            }
            replaced.add(old);
        }
        Adr after = moved ? row.moved(to, by, now) : row;
        long historyId = -1;
        if (moved) {
            ChangeSet changes = ChangeSet.empty().with("status", row.status().name(), to.name());
            if (row.status() == AdrStatus.PROPOSED) {
                changes = changes.with("decided_at", null, ChangeSet.text(after.decidedAt()));
            }
            if (by != null) {
                changes = changes.with("superseded_by", null, by.value());
            }
            historyId = ctx.appendHistory(history, entry(row, HistoryOp.TRANSITION, changes)
                    .withStates(row.status().name(), to.name()).withBefore(Snapshot.AdrRow.of(row)));
        }
        if (moved && in.create()) {
            write(row, after);
        }
        List<String> superseded = new ArrayList<>();
        for (Adr old : replaced) {
            Adr gone = old.moved(AdrStatus.SUPERSEDED, row.id(), now);
            write(old, gone);
            long supersededHistory = ctx.appendHistory(history, entry(old, HistoryOp.TRANSITION,
                    ChangeSet.empty().with("status", old.status().name(), AdrStatus.SUPERSEDED.name())
                            .with("superseded_by", null, row.id().value()))
                    .withStates(old.status().name(), AdrStatus.SUPERSEDED.name()).withBefore(Snapshot.AdrRow.of(old)));
            if (historyId < 0) {
                historyId = supersededHistory;
            }
            superseded.add(old.id().value());
        }
        long version = moved && in.create() ? row.version() + 1 : row.version();
        return new Outcome(after, moved, List.copyOf(superseded), historyId, version);
    }

    private Adr sameProject(WriteContext ctx, Adr row, AdrId other, String path) {
        Adr found = load(other);
        if (!Objects.equals(found.projectId(), row.projectId())) {
            throw gate.elsewhere(ctx.session(), new Resolution.Found(found.projectId(), HistoryEntity.ADR.token(), other.value()),
                    ValidationException.invalid(path, ValidationReason.MUST_MATCH, row.projectId().value()));
        }
        return found;
    }

    /** What the link operations of a call changed and the first history row they wrote (-1 when none changed). */
    private record LinkOutcome(int changed, long firstHistoryId) {
    }

    /** Adds and removes the links of the call; returns the count of changed links and the first written history row id. */
    private LinkOutcome linkAll(WriteContext ctx, Adr row, List<LinkChange> links) {
        int changed = 0;
        long firstHistoryId = -1;
        for (LinkChange link : links) {
            long historyId = "milestone".equals(link.kind()) ? milestone(ctx, row, link) : record(ctx, row, link);
            if (historyId >= 0) {
                if (firstHistoryId < 0) {
                    firstHistoryId = historyId;
                }
                changed++;
            }
        }
        return new LinkOutcome(changed, firstHistoryId);
    }

    private long record(WriteContext ctx, Adr row, LinkChange link) {
        LinkKind kind = LinkKind.valueOf(link.kind().toUpperCase(Locale.ROOT));
        boolean done;
        if (link.remove()) {
            done = adrs.unlink(row.id(), kind, link.id());
        } else {
            ProjectId target = switch (kind) {
                case ISSUE -> rows.issue(IssueId.of(link.id())).projectId();
                case SPEC -> rows.spec(SpecId.of(link.id())).projectId();
                case TASK -> rows.task(TaskId.of(link.id())).projectId();
            };
            if (!Objects.equals(target, row.projectId())) {
                throw gate.elsewhere(ctx.session(), new Resolution.Found(target, link.kind(), link.id()),
                        ValidationException.invalid("links", ValidationReason.MUST_MATCH, row.projectId().value()));
            }
            done = adrs.link(row.id(), kind, link.id(), ctx.author().value());
        }
        if (!done) {
            return -1;
        }
        ChangeSet changes = link.remove() ? ChangeSet.empty().with(link.kind(), link.id(), null)
                : ChangeSet.empty().with(link.kind(), null, link.id());
        return ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.ADR_LINK, kind.key(row.id(), link.id()),
                link.remove() ? HistoryOp.UNLINK : HistoryOp.LINK, changes).withOwner(row.id().value())
                .withProject(row.projectId().value())
                .withMilestonesOf(new EntryMilestones.Item(HistoryEntity.ADR, row.id().value()),
                        new EntryMilestones.Item(HistoryEntity.valueOf(kind.name()), link.id())));
    }

    private long milestone(WriteContext ctx, Adr row, LinkChange link) {
        String project = row.projectId().value();
        MilestoneRepository.Stored milestone = milestones.findById(project, link.id())
                .or(() -> findMilestoneByName(project, link.id()))
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("milestone", link.id())));
        boolean done;
        if (link.remove()) {
            done = milestones.unlinkItem(project, HistoryEntity.ADR, row.id().value(), milestone.id());
        } else {
            if (!milestone.status().acceptsWork()) {
                throw new TransitionException(TransitionCode.MILESTONE_NOT_ACTIVE,
                        List.of(milestone.name(), milestone.status().name()));
            }
            done = milestones.linkItem(project, HistoryEntity.ADR, row.id().value(), milestone.id());
        }
        if (!done) {
            return -1;
        }
        ChangeSet changes = link.remove() ? ChangeSet.empty().with("milestone", milestone.name(), null)
                : ChangeSet.empty().with("milestone", null, milestone.name());
        HistoryWriter.Entry entry = entry(row, link.remove() ? HistoryOp.UNLINK : HistoryOp.LINK, changes);
        return ctx.appendHistory(history, link.remove()
                ? entry.unlinking(project, HistoryEntity.ADR, row.id().value(), milestone.id())
                : entry.linking(project, HistoryEntity.ADR, row.id().value(), milestone.id()));
    }

    /** The text of a link may also be an id, which can be longer than a name: a text that is too long for one names no milestone. */
    private Optional<MilestoneRepository.Stored> findMilestoneByName(String project, String raw) {
        return Optional.ofNullable(TextRule.MILESTONE_NAME.fitting("links.id", raw))
                .flatMap(name -> milestones.find(project, name));
    }

    private void authorize(WriteContext ctx, ProjectId project, Input in) {
        if (ctx.session().console()) {
            return;
        }
        List<Target> targets = new ArrayList<>();
        if (in.create()) {
            targets.add(new Target(project, Scope.ADR_CREATE));
            if ((in.status() != null && in.status() != AdrStatus.PROPOSED) || !in.supersedes().isEmpty()
                    || !in.links().isEmpty()) {
                targets.add(new Target(project, Scope.ADR_UPDATE));
            }
        } else {
            targets.add(new Target(project, Scope.ADR_UPDATE));
        }
        ctx.authorize(gate, targets);
    }

    private static HistoryWriter.Entry entry(Adr row, HistoryOp op, ChangeSet changes) {
        return HistoryWriter.Entry.of(HistoryEntity.ADR, row.id().value(), op, changes)
                .withProject(row.projectId().value());
    }

    private static AdrResult result(WriteContext ctx, Outcome outcome, long historyId) {
        Adr after = outcome.after();
        return new AdrResult(WriteStatus.COMMITTED, HistoryEntity.ADR.token(), after.id().value(),
                after.projectId().value(), outcome.version(), after.status().name(), outcome.superseded(),
                historyId, ctx.author().value(), ctx.login());
    }

    /** The record of the id; NOT_FOUND names it when no record has it. */
    private Adr load(AdrId id) {
        return adrs.findById(id).orElseThrow(
                () -> new LookupException(LookupCode.NOT_FOUND, List.of(HistoryEntity.ADR.token(), id.value())));
    }

    /**
     * Writes {@code after} over the row read as {@code expected}. Under the pin of the project no other write of a record of
     * the project runs, so the row is still the one that was read; a row that changed all the same is refused, never
     * overwritten.
     */
    private void write(Adr expected, Adr after) {
        if (!adrs.update(after)) {
            long current = adrs.findById(expected.id()).map(Adr::version).orElse(-1L);
            throw Rows.versionConflict(HistoryEntity.ADR.token(), expected.id().value(), expected.version(), current);
        }
    }
}
