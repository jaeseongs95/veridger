// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.AttachmentLinks;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.EntryMilestones;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.workrule.WorkRuleHeadCache.HeadSnapshot;
import org.veridger.application.write.WriteResult.RecordVerificationResult;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.domain.workrule.WorkRuleId;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.CheckOutcome;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.UtcInstant;
import org.veridger.domain.value.VerificationId;
import org.springframework.stereotype.Component;

/**
 * Records a verification of issues, specifications or tasks of one project: an immutable record with its targets, check
 * items and evidence, and one {@code CREATE} history row of entity {@code verification}.
 *
 * <p>Locks, in the order of {@code LockOrder}: the project row (its number is taken from it), then the rows of the targets (issues,
 * specifications, tasks, each by id), then the grant {@code verification_record} of the project. A completion of a target holds
 * the row of that target while it reads the records ({@link VerificationGate}), so a record and a completion of the same target
 * never decide on each other's half-written state; two records of the same target are written one after the other, so their
 * numbers are in the order they commit and the latest record is well defined.
 */
@Component
public class RecordVerificationOperation extends WriteOperation<RecordVerificationCommand, RecordVerificationResult> {

    /** The most targets of one record. */
    public static final int MAX_TARGETS = 50;
    /** The most check items of one record. */
    public static final int MAX_ITEMS = 200;
    /** The most evidence attachments of one record. */
    public static final int MAX_ATTACHMENTS = 20;

    private final WriteGate gate;
    private final Rows rows;
    private final IdAllocator ids;
    private final VerificationRepository verifications;
    private final WorkRuleReadRepository workRules;
    private final WorkRuleAckGate ackGate;
    private final HistoryWriter history;
    private final AttachmentLinks attachments;
    private final Clock clock;

    public RecordVerificationOperation(WriteGate gate, ReceiptService receipts, Rows rows, IdAllocator ids,
            VerificationRepository verifications, WorkRuleReadRepository workRules, WorkRuleAckGate ackGate,
            HistoryWriter history, AttachmentLinks attachments, Clock clock) {
        super(gate, receipts, ReceiptOperation.RECORD_VERIFICATION, RecordVerificationResult.class);
        this.gate = gate;
        this.rows = rows;
        this.ids = ids;
        this.verifications = verifications;
        this.workRules = workRules;
        this.ackGate = ackGate;
        this.history = history;
        this.attachments = attachments;
        this.clock = clock;
    }

    @Override
    protected Resolution resolve(RecordVerificationCommand c) {
        return Resolution.of(new Target(ProjectId.of(c.projectId()), Scope.VERIFICATION_REC));
    }

    /** One target as validated: its kind ({@code ISSUE}, {@code SPEC}, {@code TASK}) and its id. */
    private record TargetRef(HistoryEntity entity, String id) {
    }

    @Override
    protected Prepared<RecordVerificationResult> prepare(RecordVerificationCommand c) {
        ProjectId project = ProjectId.of(c.projectId());
        List<TargetRef> targets = targets(c.targets());
        String method = TextRule.METHOD_SUMMARY.required(c.methodSummary());
        List<VerificationRepository.Item> items = items(c.items());
        VerificationVerdict verdict = Tokens.parse("result", c.result(), VerificationVerdict.values());
        items.stream().filter(item -> item.outcome() == CheckOutcome.FAIL).findFirst()
                .filter(_ -> verdict == VerificationVerdict.PASS).ifPresent(failed -> {
                    throw ValidationException.invalid("result", ValidationReason.VERDICT_CONTRADICTS_ITEMS,
                            Integer.toString(failed.no()));
                });
        Instant performedAt = c.performedAt() == null || c.performedAt().isBlank() ? null
                : UtcInstant.parse("performed_at", c.performedAt()).value().truncatedTo(ChronoUnit.MICROS);
        String environment = TextRule.ENVIRONMENT.optional(c.environment());
        List<String> evidence = attachmentIds(c.attachmentIds());
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("project_id", project.value())
                .with("targets", new CanonicalPayload.Items(targets.stream()
                        .map(t -> (CanonicalPayload) CanonicalPayload.Fields.empty().text("entity", t.entity().token())
                                .text("id", t.id()))
                        .toList()))
                .text("method_summary", method)
                .with("items", new CanonicalPayload.Items(items.stream()
                        .map(i -> (CanonicalPayload) CanonicalPayload.Fields.empty().text("what", i.what())
                                .text("how", i.how()).text("expected", i.expected()).text("actual", i.actual())
                                .text("outcome", i.outcome().name()).text("rule_id", i.ruleId()))
                        .toList()))
                .text("result", verdict.name())
                .text("performed_at", ChangeSet.text(performedAt))
                .text("environment", environment)
                .with("attachment_ids", evidence.isEmpty() ? null
                        : new CanonicalPayload.Items(evidence.stream()
                                .map(id -> (CanonicalPayload) new CanonicalPayload.Text(id)).toList()));
        return new Prepared<>(payload, ctx -> execute(ctx, project, targets, method, items, verdict, performedAt,
                environment, evidence));
    }

    private RecordVerificationResult execute(WriteContext ctx, ProjectId project, List<TargetRef> targets, String method,
            List<VerificationRepository.Item> items, VerificationVerdict verdict, @Nullable Instant performedAt,
            @Nullable String environment, List<String> evidence) {
        for (String attachment : evidence) {
            attachments.requireOwnedBy(attachment, ctx.author());
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (performedAt != null && performedAt.isAfter(now)) {
            throw ValidationException.invalid("performed_at", ValidationReason.MUST_NOT_BE_IN_FUTURE);
        }
        ctx.pinProject(rows, project);
        Project row = rows.project(project);
        for (TargetRef target : lockOrder(targets)) {
            ProjectId owner = switch (target.entity()) {
                case ISSUE -> ctx.pinIssue(rows, IssueId.of(target.id()));
                case SPEC -> ctx.pinSpec(rows, SpecId.of(target.id()));
                // targets() accepts issue, spec and task only
                default -> ctx.pinTask(rows, TaskId.of(target.id()));
            };
            if (!Objects.equals(owner, project)) {
                throw gate.elsewhere(ctx.session(), new Resolution.Found(owner, target.entity().token(), target.id()),
                        ValidationException.invalid("targets[" + targets.indexOf(target) + "].id",
                                ValidationReason.TARGET_IN_OTHER_PROJECT, project.value()));
            }
        }
        ctx.authorize(gate, List.of(new Target(project, Scope.VERIFICATION_REC)));
        List<VerificationRepository.Item> stampedItems = stampRuleVersions(ctx, project, items);
        long number = ids.nextVerificationNo(row.code());
        VerificationId id = VerificationId.of(row.code(), number);
        List<VerificationRepository.Target> stored = targets.stream()
                .map(t -> new VerificationRepository.Target(DeliverableTarget.of(t.entity()), t.id())).toList();
        verifications.insert(new VerificationRepository.Stored(id.value(), project.value(), number, verdict, method,
                environment, performedAt == null ? now : performedAt, now, ctx.author().value()), stored, stampedItems,
                evidence);
        ctx.markRecordedVerification(id.value(), verdict, number, stored, stampedItems);
        List<String> targetIds = targets.stream().map(TargetRef::id).toList();
        ChangeSet changes = ChangeSet.empty()
                .with("targets", null, String.join(", ", targetIds))
                .with("result", null, verdict.name())
                .with("method_summary", null, method)
                .with("items", null, Integer.toString(items.size()))
                .with("failed_items", null, Long.toString(items.stream()
                        .filter(i -> i.outcome() == CheckOutcome.FAIL).count()))
                .with("performed_at", null, ChangeSet.text(performedAt == null ? now : performedAt))
                .with("environment", null, environment)
                .with("attachment_ids", null, evidence.isEmpty() ? null : String.join(", ", evidence));
        long historyId = ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.VERIFICATION, id.value(),
                HistoryOp.CREATE, changes).withOwner(id.value()).withProject(project.value())
                .withMilestonesOf(targets.stream().map(t -> new EntryMilestones.Item(t.entity(), t.id()))
                        .toArray(EntryMilestones.Item[]::new)));
        return new RecordVerificationResult(WriteStatus.COMMITTED, id.value(), project.value(), verdict.name(), targetIds,
                historyId, ctx.author().value(), ctx.login());
    }

    /** The targets in the order their rows are locked: issues, then specifications, then tasks, each by id. */
    private static List<TargetRef> lockOrder(List<TargetRef> targets) {
        List<TargetRef> ordered = new ArrayList<>(targets);
        ordered.sort(Comparator.comparingInt((TargetRef t) -> t.entity().ordinal()).thenComparing(TargetRef::id));
        return ordered;
    }

    private static List<TargetRef> targets(@Nullable List<RecordVerificationCommand.@Nullable TargetInput> input) {
        if (input == null || input.isEmpty() || input.size() > MAX_TARGETS) {
            throw ValidationException.invalid("targets", ValidationReason.MUST_HOLD_ITEMS, "1",
                    Integer.toString(MAX_TARGETS));
        }
        List<TargetRef> out = new ArrayList<>(input.size());
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < input.size(); i++) {
            RecordVerificationCommand.TargetInput target = input.get(i);
            String path = "targets[" + i + "]";
            if (target == null) {
                throw ValidationException.invalid(path, ValidationReason.REQUIRED);
            }
            HistoryEntity kind = Tokens.parse(path + ".entity", target.entity(), BatchLockPlanner.VERIFICATION_TARGETS);
            String raw = target.id();
            if (raw == null || raw.isBlank()) {
                throw ValidationException.invalid(path + ".id", ValidationReason.REQUIRED);
            }
            String id = switch (kind) {
                case ISSUE -> IssueId.parse(raw).map(IssueId::value).orElseThrow(
                        () -> ValidationException.invalid(path + ".id", ValidationReason.MUST_MATCH, IssueId.FORMAT.pattern()));
                case SPEC -> SpecId.parse(raw).map(SpecId::value).orElseThrow(
                        () -> ValidationException.invalid(path + ".id", ValidationReason.MUST_MATCH, "<PROJECT_CODE>-S-<number>"));
                default -> TaskId.parse(raw).map(TaskId::value).orElseThrow(
                        () -> ValidationException.invalid(path + ".id", ValidationReason.MUST_MATCH, "<PROJECT_CODE>-T-<number>"));
            };
            if (!seen.add(id)) {
                throw ValidationException.invalid("targets", ValidationReason.LISTED_TWICE, id);
            }
            out.add(new TargetRef(kind, id));
        }
        return List.copyOf(out);
    }

    private static List<VerificationRepository.Item> items(
            @Nullable List<RecordVerificationCommand.@Nullable ItemInput> input) {
        if (input == null || input.isEmpty() || input.size() > MAX_ITEMS) {
            throw ValidationException.invalid("items", ValidationReason.MUST_HOLD_ITEMS, "1", Integer.toString(MAX_ITEMS));
        }
        List<VerificationRepository.Item> out = new ArrayList<>(input.size());
        for (int i = 0; i < input.size(); i++) {
            RecordVerificationCommand.ItemInput item = input.get(i);
            String path = "items[" + i + "]";
            if (item == null) {
                throw ValidationException.invalid(path, ValidationReason.REQUIRED);
            }
            CheckOutcome outcome = Tokens.parse(path + ".outcome", item.outcome(), CheckOutcome.values());
            String actual = text(path + ".actual", TextRule.CHECK_DETAIL, item.actual(), false);
            String ruleId = null;
            if (item.ruleId() != null && !item.ruleId().isBlank()) {
                ruleId = WorkRuleId.of(item.ruleId().trim()).value();
                if (outcome == CheckOutcome.NA && actual == null) {
                    throw ValidationException.invalid(path + ".actual", ValidationReason.WORK_RULE_NA_REASON_REQUIRED,
                            ruleId);
                }
            }
            out.add(new VerificationRepository.Item(i + 1,
                    Objects.requireNonNull(text(path + ".what", TextRule.CHECK_WHAT, item.what(), true)),
                    text(path + ".how", TextRule.CHECK_DETAIL, item.how(), false),
                    text(path + ".expected", TextRule.CHECK_DETAIL, item.expected(), false),
                    actual, outcome, ruleId, null));
        }
        return List.copyOf(out);
    }

    private List<VerificationRepository.Item> stampRuleVersions(WriteContext ctx, ProjectId project,
            List<VerificationRepository.Item> items) {
        boolean anyRule = items.stream().anyMatch(i -> i.ruleId() != null);
        if (!anyRule) {
            return items;
        }
        HeadSnapshot head = ctx.workRuleHead(project, ackGate::loadHead);
        Map<String, Long> effectiveVerByRule = new LinkedHashMap<>();
        if (head.revNo() > 0) {
            for (RuleVerRow r : workRules.rulesOfProjectRev(project.value(), head.revNo())) {
                effectiveVerByRule.put(r.ruleId(), r.verNo());
            }
        }
        List<VerificationRepository.Item> stamped = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) {
            VerificationRepository.Item it = items.get(i);
            if (it.ruleId() == null) {
                stamped.add(it);
                continue;
            }
            Long verNo = effectiveVerByRule.get(it.ruleId());
            if (verNo == null) {
                throw ValidationException.invalid("items[" + i + "].rule_id", ValidationReason.WORK_RULE_NOT_APPLICABLE,
                        it.ruleId());
            }
            stamped.add(new VerificationRepository.Item(it.no(), it.what(), it.how(), it.expected(), it.actual(),
                    it.outcome(), it.ruleId(), verNo));
        }
        return List.copyOf(stamped);
    }

    /** A text of a check item by the limits of {@code rule}, refused under the path of the item. */
    private static @Nullable String text(String path, TextRule rule, @Nullable String raw, boolean required) {
        String value = rule.normalized(raw);
        if (value == null) {
            if (required) {
                throw ValidationException.invalid(path, ValidationReason.REQUIRED);
            }
            return null;
        }
        if (value.codePointCount(0, value.length()) > rule.max()) {
            throw ValidationException.invalid(path, ValidationReason.MUST_BE_AT_MOST_CHARS, Integer.toString(rule.max()));
        }
        return value;
    }

    private static List<String> attachmentIds(@Nullable List<@Nullable String> input) {
        if (input == null || input.isEmpty()) {
            return List.of();
        }
        if (input.size() > MAX_ATTACHMENTS) {
            throw ValidationException.invalid("attachment_ids", ValidationReason.MUST_HOLD_ITEMS, "0",
                    Integer.toString(MAX_ATTACHMENTS));
        }
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < input.size(); i++) {
            String id = input.get(i);
            if (id == null || id.isBlank()) {
                throw ValidationException.invalid("attachment_ids[" + i + "]", ValidationReason.REQUIRED);
            }
            if (!seen.add(id)) {
                throw ValidationException.invalid("attachment_ids", ValidationReason.LISTED_TWICE, id);
            }
        }
        return List.copyOf(input);
    }
}
