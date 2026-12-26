// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.history;

import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CriterionLink;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.IssueRelation;
import org.veridger.domain.model.IssueRuleLink;
import org.veridger.domain.model.IssueSpecLink;
import org.veridger.domain.model.IssueTaskLink;
import org.veridger.domain.model.Link;
import org.veridger.domain.model.SpecTaskLink;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.workrule.WorkRuleId;

/**
 * The one owner of the composite {@code entity_id} of history rows: it builds the key and the {@code owner_key} of every
 * link, case and deliverable row, and it reads them back, so the two cannot drift apart.
 *
 * <p>Links and cases are {@code <owner>|<other>} (a relation {@code <a>|<b>|<kind>}), deliverables
 * {@code <target>:<targetId>@<kind>:<ref>}. An issue, ADR or work rule id has a fixed syntax without {@code |}, {@code :}
 * or {@code @}; the id of a spec, task or criterion is free text and may hold all three. So the key alone does not always
 * tell where one id ends: the row's {@code owner_key}, which the write stores from its command, does. A key is read only
 * when exactly one reading is possible: from the owner when the row has one, otherwise from the fixed syntax of one side
 * or from a key that has a single separator. Every other key is unreadable, never guessed.
 */
public record HistoryKey(HistoryEntity entity, String id) {

    private static final char DELIVERABLE_SEPARATOR = '@';
    private static final char ENTITY_PREFIX_SEPARATOR = ':';
    private static final char LINK_SEPARATOR = '|';
    private static final String HASH_SEPARATOR = "#";

    /** The target of a deliverable row: what its key names, without the kind and the reference. */
    public record DeliverableKey(DeliverableTarget target, String targetId) {
    }

    /** The ends of an issue case row: the issue and the case id. */
    public record CaseKey(IssueId issue, String caseId) {
    }

    /** The two sides of a {@code <left>|<right>} key. */
    private record Ends(String left, String right) {
    }

    /** Which side of a {@code <left>|<right>} key has a fixed syntax without {@code |}. */
    private enum FixedSide {
        LEFT, RIGHT, NONE
    }

    /**
     * The primary owning entity id of this history row, read from the key alone (for display; a row that stores its
     * owner names it in {@code owner_key}).
     */
    public String ownerId() {
        return switch (entity) {
            case ISSUE, SPEC, TASK, CRITERION, MILESTONE, ADR, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN,
                    TEST_SCOPE, TEST_TAG, RULE, RULE_PROPOSAL, RULE_ACK -> id;
            case DELIVERABLE -> deliverableTargetId(id);
            case ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, ISSUE_CASE, CRITERION_LINK, ADR_LINK,
                    ISSUE_RULE_LINK ->
                beforeLinkSeparator();
        };
    }

    /** The failure of a composite row whose key does not name its records one way. */
    public static ValidationException unreadable(HistoryEntity entity) {
        return ValidationException.invalid("history_id", ValidationReason.HISTORY_KEY_UNREADABLE, entity.token());
    }

    // ------------------------------------------------------------------------------------------------------- building

    /** The {@code entity_id} of the history rows of a link. */
    public static String entityId(Link link) {
        return switch (link) {
            case IssueTaskLink l -> pair(l.issueId().value(), l.taskId().value());
            case IssueSpecLink l -> pair(l.issueId().value(), l.specId().value());
            case SpecTaskLink l -> pair(l.specId().value(), l.taskId().value());
            case IssueRelation l -> pair(pair(l.a().value(), l.b().value()), l.relation().value());
            case CriterionLink l -> pair(l.criterionId().value(), criterionTarget(l));
            case IssueRuleLink l -> pair(l.issueId().value(), l.ruleId().value());
        };
    }

    /**
     * The {@code owner_key} of the history rows of a link: the id that the key starts with (the issue of an issue link or
     * relation, the spec of a spec link, the criterion of a criterion link).
     */
    public static String owner(Link link) {
        return switch (link) {
            case IssueTaskLink l -> l.issueId().value();
            case IssueSpecLink l -> l.issueId().value();
            case SpecTaskLink l -> l.specId().value();
            case IssueRelation l -> l.a().value();
            case CriterionLink l -> l.criterionId().value();
            case IssueRuleLink l -> l.issueId().value();
        };
    }

    /** The {@code entity_id} of the history rows of a link with {@code hidden} in the place of its far end. */
    public static String withoutFarEnd(Link link, String hidden) {
        String key = pair(owner(link), hidden);
        return link instanceof IssueRelation relation ? pair(key, relation.relation().value()) : key;
    }

    /** The {@code entity_id} of the history rows of an issue case; its {@code owner_key} is the issue. */
    public static String caseEntityId(String issueId, long caseId) {
        return pair(issueId, Long.toString(caseId));
    }

    /** The {@code entity_id} of the history rows of a tag of a project, which is also their {@code owner_key}. */
    public static String tagEntityId(String projectId, String code) {
        return pair(projectId, code);
    }

    /** The records that the history rows of a link are about: both ends, or the issue alone of a link to a work rule. */
    public static EntryMilestones.Item[] ends(Link link) {
        return switch (link) {
            case IssueTaskLink l -> items(HistoryEntity.ISSUE, l.issueId().value(), HistoryEntity.TASK, l.taskId().value());
            case IssueSpecLink l -> items(HistoryEntity.ISSUE, l.issueId().value(), HistoryEntity.SPEC, l.specId().value());
            case SpecTaskLink l -> items(HistoryEntity.SPEC, l.specId().value(), HistoryEntity.TASK, l.taskId().value());
            case IssueRelation l -> items(HistoryEntity.ISSUE, l.a().value(), HistoryEntity.ISSUE, l.b().value());
            case CriterionLink l -> items(HistoryEntity.CRITERION, l.criterionId().value(), criterionTargetKind(l),
                    criterionTarget(l));
            case IssueRuleLink l -> new EntryMilestones.Item[] {
                new EntryMilestones.Item(HistoryEntity.ISSUE, l.issueId().value())};
        };
    }

    /**
     * The two ends of an {@code ADR_LINK} row, whose key {@code <adr id>|<kind>:<target id>} has one reading: the id of a
     * decision record and the kind have a fixed syntax, and the rest is the target.
     */
    public static EntryMilestones.Item[] adrLinkEnds(String entityId) {
        int bar = entityId.indexOf(LINK_SEPARATOR);
        int colon = entityId.indexOf(ENTITY_PREFIX_SEPARATOR, bar);
        return items(HistoryEntity.ADR, entityId.substring(0, bar),
                Tokens.parse("kind", entityId.substring(bar + 1, colon), HistoryEntity.values()), entityId.substring(colon + 1));
    }

    private static EntryMilestones.Item[] items(HistoryEntity a, String aId, HistoryEntity b, String bId) {
        return new EntryMilestones.Item[] {new EntryMilestones.Item(a, aId), new EntryMilestones.Item(b, bId)};
    }

    private static HistoryEntity criterionTargetKind(CriterionLink link) {
        if (link.taskId() != null) {
            return HistoryEntity.TASK;
        }
        return link.issueId() != null ? HistoryEntity.ISSUE : HistoryEntity.SPEC;
    }

    /**
     * Formats the composite history id of a deliverable row, {@code <target>:<id>@<kind>:<ref>}; its {@code owner_key} is
     * the target id. The column holds {@link HistoryEntry#MAX_ENTITY_ID_LENGTH} characters and a reference may be longer
     * than what is left of them after the prefix (target, id and kind take up to 160 of the 300, the reference up to 300
     * itself): a composite that fits is kept as it is (every row written before is one), and one that does not keeps the
     * prefix, the first characters of the reference, {@code #} and the SHA-256 of the whole reference, so that it is still
     * one key per deliverable (the same function names it when it is read) and ends at the length of the column. The
     * whole reference is in the {@code changes} of the row.
     */
    public static String deliverableEntityId(String targetEntityToken, String targetId, String kind,
            String deliverableRef) {
        String prefix = targetEntityToken + ENTITY_PREFIX_SEPARATOR + targetId + DELIVERABLE_SEPARATOR + kind
                + ENTITY_PREFIX_SEPARATOR;
        int prefixLength = prefix.codePointCount(0, prefix.length());
        if (prefixLength + deliverableRef.codePointCount(0, deliverableRef.length()) <= HistoryEntry.MAX_ENTITY_ID_LENGTH) {
            return prefix + deliverableRef;
        }
        String digest = Sha256.ofText(deliverableRef).hex();
        int room = HistoryEntry.MAX_ENTITY_ID_LENGTH - prefixLength - HASH_SEPARATOR.length() - digest.length();
        return prefix + deliverableRef.substring(0, deliverableRef.offsetByCodePoints(0, room)) + HASH_SEPARATOR
                + digest;
    }

    // -------------------------------------------------------------------------------------------------------- reading
    // Every reader takes the key and the owner_key of the row (null when the row does not store one) and returns empty
    // when the key is not in the form above, does not start with its owner, or can be read more than one way.

    /** The link of an {@code ISSUE_TASK} row. */
    public static Optional<IssueTaskLink> issueTask(String entityId, @Nullable String ownerKey) {
        Optional<Ends> ends = split(entityId, ownerKey, FixedSide.LEFT);
        if (ends.isEmpty()) {
            return Optional.empty();
        }
        Optional<IssueId> issue = IssueId.parse(ends.orElseThrow().left());
        Optional<TaskId> task = TaskId.parse(ends.orElseThrow().right());
        return issue.isPresent() && task.isPresent()
                ? Optional.of(new IssueTaskLink(issue.orElseThrow(), task.orElseThrow())) : Optional.empty();
    }

    /** The link of an {@code ISSUE_SPEC} row. */
    public static Optional<IssueSpecLink> issueSpec(String entityId, @Nullable String ownerKey) {
        Optional<Ends> ends = split(entityId, ownerKey, FixedSide.LEFT);
        if (ends.isEmpty()) {
            return Optional.empty();
        }
        Optional<IssueId> issue = IssueId.parse(ends.orElseThrow().left());
        Optional<SpecId> spec = SpecId.parse(ends.orElseThrow().right());
        return issue.isPresent() && spec.isPresent()
                ? Optional.of(new IssueSpecLink(issue.orElseThrow(), spec.orElseThrow())) : Optional.empty();
    }

    /** The link of a {@code SPEC_TASK} row: both ids are free text, so a key without its owner needs a single {@code |}. */
    public static Optional<SpecTaskLink> specTask(String entityId, @Nullable String ownerKey) {
        Optional<Ends> ends = split(entityId, ownerKey, FixedSide.NONE);
        if (ends.isEmpty()) {
            return Optional.empty();
        }
        Optional<SpecId> spec = SpecId.parse(ends.orElseThrow().left());
        Optional<TaskId> task = TaskId.parse(ends.orElseThrow().right());
        return spec.isPresent() && task.isPresent()
                ? Optional.of(new SpecTaskLink(spec.orElseThrow(), task.orElseThrow())) : Optional.empty();
    }

    /** The link of an {@code ISSUE_RULE_LINK} row. */
    public static Optional<IssueRuleLink> issueRule(String entityId, @Nullable String ownerKey) {
        Optional<Ends> ends = split(entityId, ownerKey, FixedSide.LEFT);
        if (ends.isEmpty()) {
            return Optional.empty();
        }
        Optional<IssueId> issue = IssueId.parse(ends.orElseThrow().left());
        Optional<WorkRuleId> rule = WorkRuleId.parse(ends.orElseThrow().right());
        return issue.isPresent() && rule.isPresent()
                ? Optional.of(new IssueRuleLink(issue.orElseThrow(), rule.orElseThrow())) : Optional.empty();
    }

    /** The relation of an {@code ISSUE_RELATION} row, {@code <a>|<b>|<kind>}: both ends are issues. */
    public static Optional<IssueRelation> issueRelation(String entityId, @Nullable String ownerKey) {
        Optional<Ends> first = split(entityId, ownerKey, FixedSide.LEFT);
        if (first.isEmpty()) {
            return Optional.empty();
        }
        Optional<Ends> rest = split(first.orElseThrow().right(), null, FixedSide.LEFT);
        if (rest.isEmpty()) {
            return Optional.empty();
        }
        Optional<IssueId> a = IssueId.parse(first.orElseThrow().left());
        Optional<IssueId> b = IssueId.parse(rest.orElseThrow().left());
        String kind = rest.orElseThrow().right();
        if (a.isEmpty() || b.isEmpty() || Objects.equals(a, b) || !CodeValue.FORMAT.matcher(kind).matches()) {
            return Optional.empty();
        }
        return Optional.of(new IssueRelation(a.orElseThrow(), b.orElseThrow(), CodeValue.of(kind), null));
    }

    /**
     * The link of a {@code CRITERION_LINK} row of the link kind {@code kind} (the key does not say whether its target is
     * a task, an issue or a spec; the {@code kind} of the row's changes does). A kind that is not a criterion kind reads
     * nothing.
     */
    public static Optional<CriterionLink> criterionLink(String entityId, @Nullable String ownerKey, LinkKind kind) {
        FixedSide fixed = kind == LinkKind.CRITERION_ISSUE ? FixedSide.RIGHT : FixedSide.NONE;
        Optional<Ends> ends = split(entityId, ownerKey, fixed);
        if (ends.isEmpty()) {
            return Optional.empty();
        }
        Optional<CriterionId> criterion = CriterionId.parse(ends.orElseThrow().left());
        if (criterion.isEmpty()) {
            return Optional.empty();
        }
        CriterionId c = criterion.orElseThrow();
        String target = ends.orElseThrow().right();
        return switch (kind) {
            case CRITERION_TASK -> TaskId.parse(target).map(t -> CriterionLink.toTask(c, t));
            case CRITERION_ISSUE -> IssueId.parse(target).map(i -> CriterionLink.toIssue(c, i));
            case CRITERION_SPEC -> SpecId.parse(target).map(sp -> CriterionLink.toSpec(c, sp));
            default -> Optional.empty();
        };
    }

    /** The ends of an {@code ISSUE_CASE} row. */
    public static Optional<CaseKey> issueCase(String entityId, @Nullable String ownerKey) {
        Optional<Ends> ends = split(entityId, ownerKey, FixedSide.LEFT);
        if (ends.isEmpty()) {
            return Optional.empty();
        }
        String caseId = ends.orElseThrow().right();
        return IssueId.parse(ends.orElseThrow().left()).map(issue -> new CaseKey(issue, caseId));
    }

    /**
     * The target of a {@code DELIVERABLE} row. The key is {@code <target>:<targetId>@<kind>:<ref>}: with an owner, the
     * target id is the owner; without one, an issue id ends at the first {@code @}, and a spec or task id where exactly
     * one {@code @} is followed by a kind and {@code :}. A key of an older ledger, {@code <issueId>@...}, has no target
     * prefix (an issue id starts with an upper-case letter, a target token with a lower-case one).
     */
    public static Optional<DeliverableKey> deliverable(String entityId, @Nullable String ownerKey) {
        int colon = entityId.indexOf(ENTITY_PREFIX_SEPARATOR);
        Optional<DeliverableTarget> target = colon < 0 ? Optional.empty() : targetOfToken(entityId.substring(0, colon));
        if (target.isEmpty()) {
            return issueOnlyDeliverable(entityId, ownerKey);
        }
        DeliverableTarget kind = target.orElseThrow();
        String rest = entityId.substring(colon + 1);
        return targetId(kind, rest, ownerKey).filter(id -> validTarget(kind, id)).map(id -> new DeliverableKey(kind, id));
    }

    private static Optional<String> targetId(DeliverableTarget kind, String rest, @Nullable String ownerKey) {
        if (ownerKey != null) {
            return rest.startsWith(ownerKey + DELIVERABLE_SEPARATOR) ? Optional.of(ownerKey) : Optional.empty();
        }
        if (kind == DeliverableTarget.ISSUE) {
            int at = rest.indexOf(DELIVERABLE_SEPARATOR);
            return at <= 0 ? Optional.empty() : Optional.of(rest.substring(0, at));
        }
        return soleFreeTargetId(kind, rest);
    }

    // -------------------------------------------------------------------------------------------------------- helpers

    private static String pair(String left, String right) {
        return left + LINK_SEPARATOR + right;
    }

    private static String criterionTarget(CriterionLink link) {
        TaskId task = link.taskId();
        if (task != null) {
            return task.value();
        }
        IssueId issue = link.issueId();
        return issue != null ? issue.value() : Objects.requireNonNull(link.specId()).value();
    }

    /**
     * The two sides of {@code <left>|<right>}: after the owner when there is one, else at the only {@code |} that the
     * fixed syntax of one side allows, else at the single {@code |} of the key.
     */
    private static Optional<Ends> split(String key, @Nullable String ownerKey, FixedSide fixed) {
        int at;
        if (ownerKey != null) {
            at = key.startsWith(ownerKey + LINK_SEPARATOR) ? ownerKey.length() : -1;
        } else {
            at = switch (fixed) {
                case LEFT -> key.indexOf(LINK_SEPARATOR);
                case RIGHT -> key.lastIndexOf(LINK_SEPARATOR);
                case NONE -> key.indexOf(LINK_SEPARATOR) == key.lastIndexOf(LINK_SEPARATOR)
                        ? key.indexOf(LINK_SEPARATOR) : -1;
            };
        }
        if (at <= 0 || at == key.length() - 1) {
            return Optional.empty();
        }
        return Optional.of(new Ends(key.substring(0, at), key.substring(at + 1)));
    }

    private static Optional<DeliverableTarget> targetOfToken(String token) {
        for (DeliverableTarget target : DeliverableTarget.values()) {
            if (Objects.equals(target.token(), token)) {
                return Optional.of(target);
            }
        }
        return Optional.empty();
    }

    /** {@code <issueId>@...}, the deliverable key of an older ledger, whose only target was an issue. */
    private static Optional<DeliverableKey> issueOnlyDeliverable(String entityId, @Nullable String ownerKey) {
        int at = entityId.indexOf(DELIVERABLE_SEPARATOR);
        if (at <= 0) {
            return Optional.empty();
        }
        String issue = entityId.substring(0, at);
        if (ownerKey != null && !Objects.equals(ownerKey, issue)) {
            return Optional.empty();
        }
        return IssueId.parse(issue).map(id -> new DeliverableKey(DeliverableTarget.ISSUE, id.value()));
    }

    /**
     * The spec or task id before the only {@code @} that ends a valid id and is followed by a kind and {@code :}; none
     * when two such places exist (an id or a reference holds {@code @<kind>:}) or none does.
     */
    private static Optional<String> soleFreeTargetId(DeliverableTarget target, String rest) {
        String found = null;
        for (int at = rest.indexOf(DELIVERABLE_SEPARATOR); at >= 0; at = rest.indexOf(DELIVERABLE_SEPARATOR, at + 1)) {
            int colon = rest.indexOf(ENTITY_PREFIX_SEPARATOR, at + 1);
            if (at > 0 && colon > at + 1 && CodeValue.FORMAT.matcher(rest.substring(at + 1, colon)).matches()
                    && validTarget(target, rest.substring(0, at))) {
                if (found != null) {
                    return Optional.empty();
                }
                found = rest.substring(0, at);
            }
        }
        return Optional.ofNullable(found);
    }

    private static boolean validTarget(DeliverableTarget target, String id) {
        return switch (target) {
            case ISSUE -> IssueId.parse(id).isPresent();
            case SPEC -> SpecId.parse(id).isPresent();
            case TASK -> TaskId.parse(id).isPresent();
        };
    }

    private static String deliverableTargetId(String raw) {
        int at = raw.indexOf(DELIVERABLE_SEPARATOR);
        String left = at < 0 ? raw : raw.substring(0, at);
        int colon = left.indexOf(ENTITY_PREFIX_SEPARATOR);
        return colon < 0 ? left : left.substring(colon + 1);
    }

    private String beforeLinkSeparator() {
        int at = id.indexOf(LINK_SEPARATOR);
        return at < 0 ? id : id.substring(0, at);
    }
}
