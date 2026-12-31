// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.EntryMilestones;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.tests.RecordItems;
import org.veridger.application.write.WriteResult.TestLinkResult;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestLinkAction;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.PurposeId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseText;
import org.veridger.domain.value.Token;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;
import org.veridger.domain.workrule.WorkRuleId;

/**
 * Adds a link of a record to the test cases that check it, takes one away, or carries one to another item of the record. The record
 * is an issue, a task, a specification, an observed case of an issue, a decision record or a work rule of the project; a work rule
 * must be in effect in the project, and the link keeps the version of the rule it was made for.
 *
 * <p>A link of an issue or a task is part of its test scope, which its completion requires: it reads the active enabled test cases
 * linked to the milestone that judges the work. The record must be an item of that milestone to get a link, and every link of one
 * record reads the same milestone. A link can be taken away also after the record left that milestone, so that it can get a scope in
 * the one it moved to. Only these links may pick cases by tag or kind, or exclude cases. An author may take out any case, with the
 * reason of the change; a case that open work loses before it is met is recorded, so the reviewer of the work sees it and can
 * return the work. A link of another record names one case and has no milestone.
 *
 * <p>A link of a specification or a task may name the item of the record that its case checks ({@link RecordItems}); when the text
 * of the item changes, the author carries the link to the item it now checks, and the change is in the history for the reviewer.
 *
 * <p>The owner links a case to a specification at the admin console as well ({@link ConsoleTestCaseOperation}).
 *
 * <p>A change of the test scope of an issue or a task is made by {@link ScopeLinkChange}, and {@link ScopeMove} moves a whole
 * scope to another milestone. The links of a record that leaves its project are ended by {@link MovedRecordLinks}.
 *
 * <p>Locks, in this order: the row of the project, the grant {@code test_scope} of the project, and for an issue or a task the
 * summary row of the milestone, or of both milestones of a move in the order of their ids. One history row of entity 
 * {@code test_scope} on the record records the change.
 */
@Component
public class TestLinkOperation extends WriteOperation<TestLinkCommand, TestLinkResult> {

    /** The most characters of the reason of a change. */
    public static final int MAX_REASON = 1000;

    private final TestMilestones milestones;
    private final TestScopeRepository scopes;
    private final LinkSubjects subjects;
    private final NewLinks newLinks;
    private final ScopeLinkChange scopeChange;
    private final ItemChecks itemChecks;
    private final ScopeMove scopeMove;

    TestLinkOperation(WriteTools tools, TestMilestones milestones, TestScopeRepository scopes, LinkSubjects subjects,
            NewLinks newLinks, ScopeLinkChange scopeChange, ItemChecks itemChecks,
            ScopeMove scopeMove) {
        super(tools, ReceiptOperation.BATCH, TestLinkResult.class);
        this.milestones = milestones;
        this.scopes = scopes;
        this.subjects = subjects;
        this.newLinks = newLinks;
        this.scopeChange = scopeChange;
        this.itemChecks = itemChecks;
        this.scopeMove = scopeMove;
    }

    /** Runs a link from the authenticated owner console, recording who the owner signed in as in the history. */
    void runAsConsole(OwnerIdentity owner, TestLinkCommand command) {
        ScopedValue.where(TestCaseLinks.CONSOLE_EVIDENCE, ConsoleTransitionService.EVIDENCE_PREFIX + owner.value())
                .run(() -> runAsConsole(command));
    }

    /** The records that test cases are linked to. */
    @RequiredArgsConstructor
    enum OwnerKind implements Token {
        ISSUE(HistoryEntity.ISSUE),
        TASK(HistoryEntity.TASK),
        SPEC(HistoryEntity.SPEC),
        ISSUE_CASE(HistoryEntity.ISSUE_CASE),
        ADR(HistoryEntity.ADR),
        RULE(HistoryEntity.RULE),
        PURPOSE(HistoryEntity.PURPOSE);

        private final HistoryEntity entity;

        /** The entity of the record in the history. */
        HistoryEntity entity() {
            return entity;
        }

        @Override
        public String token() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** Whether the completion of the record requires its cases, in a milestone that judges it. */
        boolean judged() {
            return this == ISSUE || this == TASK;
        }

        /** Whether the text of the record has items that a link may name. */
        boolean itemized() {
            return this == SPEC || this == TASK;
        }

        static OwnerKind of(TestScopeRepository.Owner owner) {
            return valueOf(owner.entity());
        }
    }

    /** The change as read: an added link, or the number of one to take away or to carry to the item of {@code item}. */
    record Change(TestLinkAction action, @Nullable TestSelectorMode mode, @Nullable TestPatternKind kind,
            @Nullable String pattern, @Nullable Integer item, @Nullable Integer linkNo) {

        boolean adds() {
            return action == TestLinkAction.ADD;
        }

        /** Whether the change is of a link that picks cases rather than including one case. */
        boolean rule() {
            return kind != TestPatternKind.CASE || mode != TestSelectorMode.INCLUDE;
        }
    }

    /** What the change of a link is done to: the record, its project, and its items. */
    record Subject(ProjectId project, TestScopeRepository.Owner owner, OwnerKind kind, List<RecordItems.Item> items,
            @Nullable Long ruleVerNo) {
    }

    @Override
    protected Resolution resolve(TestLinkCommand c) {
        return Resolution.of(new Target(ProjectId.of(c.projectId()), Scope.TEST_SCOPE));
    }

    @Override
    protected Prepared<TestLinkResult> prepare(TestLinkCommand c) {
        ProjectId project = ProjectId.of(c.projectId());
        TestScopeRepository.Owner owner = owner(c.entity(), c.id());
        Change change = change(c);
        String reason = TestSyncOperation.limited("reason", c.reason(), MAX_REASON);
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("project_id", project.value())
                .text("entity", owner.entity()).text("id", owner.id()).text("action", change.action().token())
                .text("milestone_id", c.milestoneId()).text("milestone", c.milestone())
                .text("mode", change.mode() == null ? null : change.mode().name())
                .text("kind", change.kind() == null ? null : change.kind().name()).text("pattern", change.pattern())
                .text("item", change.item() == null ? null : change.item().toString())
                .text("link_no", change.linkNo() == null ? null : change.linkNo().toString())
                .text("reason", reason);
        return new Prepared<>(payload, ctx -> execute(ctx, project, owner, c, change, reason));
    }

    private TestLinkResult execute(WriteContext ctx, ProjectId project, TestScopeRepository.Owner owner, TestLinkCommand c,
            Change change, @Nullable String reason) {
        ctx.pinProject(rows(), project);
        if (!ctx.session().console()) {
            authorize(ctx, List.of(new Target(project, Scope.TEST_SCOPE)));
        }
        milestones.requireEnabled(project.value());
        OwnerKind kind = OwnerKind.of(owner);
        if (!kind.judged()) {
            if (change.action() == TestLinkAction.MOVE) {
                throw ValidationException.invalid("action", ValidationReason.EXISTS_ONLY_FOR,
                        OwnerKind.ISSUE.token() + ", " + OwnerKind.TASK.token());
            }
            if (change.adds() && change.rule()) {
                throw ValidationException.invalid(change.kind() == TestPatternKind.CASE ? "mode" : "kind",
                        ValidationReason.EXISTS_ONLY_FOR, OwnerKind.ISSUE.token() + ", " + OwnerKind.TASK.token());
            }
            if (named(c)) {
                throw ValidationException.invalid("milestone_id", ValidationReason.EXISTS_ONLY_FOR,
                        OwnerKind.ISSUE.token() + ", " + OwnerKind.TASK.token());
            }
        }
        if (change.item() != null && !kind.itemized()) {
            throw ValidationException.invalid("item", ValidationReason.EXISTS_ONLY_FOR,
                    OwnerKind.SPEC.token() + ", " + OwnerKind.TASK.token());
        }
        Subject subject = subjects.of(ctx, project, owner, kind);
        List<TestScopeRepository.Link> current = scopes.links(project.value(), owner);
        if (change.action() == TestLinkAction.CARRY) {
            return carry(ctx, subject, current, change, reason);
        }
        if (change.action() == TestLinkAction.MOVE) {
            return scopeMove.apply(ctx, subject, c, current, reason);
        }
        return kind.judged() ? scopeChange.apply(ctx, subject, c, current, change, reason)
                : changeLink(ctx, subject, current, change, reason);
    }

    /** Adds or takes away the link of one case to a record that has no test scope. */
    private TestLinkResult changeLink(WriteContext ctx, Subject subject, List<TestScopeRepository.Link> current, Change change,
            @Nullable String reason) {
        TestScopeRepository.Owner owner = subject.owner();
        TestScopeRepository.Link touched;
        if (change.adds()) {
            touched = newLinks.of(ctx, subject, current, change, null);
            scopes.insertLink(touched);
        } else {
            touched = numbered(owner, current, Objects.requireNonNull(change.linkNo()));
            scopes.deleteLink(subject.project().value(), owner, touched.linkNo());
        }
        ChangeSet changes = ChangeSet.empty()
                .with("link", change.adds() ? null : describe(touched), change.adds() ? describe(touched) : null)
                .withIfChanged("item", change.adds() ? null : touched.itemText(), change.adds() ? touched.itemText() : null)
                .with("reason", null, reason);
        Evidence evidence = TestCaseLinks.consoleEvidence(ctx);
        HistoryWriter.Entry entry = entry(subject, changes);
        long historyId = append(ctx, evidence == null ? entry : entry.withEvidence(evidence));
        return result(ctx, subject, null, change, touched.linkNo(), 0, 0, historyId);
    }

    /**
     * Points a link of a specification or a task at another of its items: the one that its case checks now. When that item took
     * the place of the one it checked before ({@link #reworded}, {@link ItemChecks#reworded}), the record of the old item
     * as taken out of the text is forgotten.
     */
    private TestLinkResult carry(WriteContext ctx, Subject subject, List<TestScopeRepository.Link> current, Change change,
            @Nullable String reason) {
        TestScopeRepository.Owner owner = subject.owner();
        TestScopeRepository.Link link = numbered(owner, current, Objects.requireNonNull(change.linkNo()));
        RecordItems.Item item = item(subject, Objects.requireNonNull(change.item()));
        if (Objects.equals(link.itemKey(), item.key())) {
            throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
        }
        scopes.carry(subject.project().value(), owner, link.linkNo(), item.key(), item.text(), link.itemKey());
        ChangeSet changes = ChangeSet.empty()
                .with("link", null, describe(link))
                .with("item", link.itemText(), item.text())
                .with("reason", null, reason);
        HistoryWriter.Entry entry = link.milestoneId() == null ? entry(subject, changes)
                : HistoryWriter.Entry.of(HistoryEntity.TEST_SCOPE, owner.id(), HistoryOp.EDIT, changes).withOwner(owner.id())
                        .withProject(subject.project().value()).ofMilestone(link.milestoneId());
        long historyId = append(ctx, entry);
        String replaced = link.itemKey();
        if (replaced != null && reworded(subject, current, link, item)) {
            // the item that the link checked was reworded into the one it checks now: it is replaced, not taken out of the text
            itemChecks.reworded(ctx, owner, replaced, item.key());
        }
        int members = link.milestoneId() == null ? 0 : scopes.memberCount(owner);
        return result(ctx, subject, link.milestoneId(), change, link.linkNo(), members, 0, historyId);
    }

    /**
     * Whether carrying the link to {@code item} tells that the item it checked was reworded into it: the old item is no longer in the
     * text and no other link names the new one yet. A link moved to an item that was there with its own link, or away from an item
     * that is still in the text, says nothing about an item taken out, so that one stays in sight.
     */
    private static boolean reworded(Subject subject, List<TestScopeRepository.Link> current, TestScopeRepository.Link link,
            RecordItems.Item item) {
        boolean oldStays = subject.items().stream().anyMatch(i -> Objects.equals(i.key(), link.itemKey()));
        boolean newNamed = current.stream().anyMatch(l -> l.linkNo() != link.linkNo() && Objects.equals(l.itemKey(), item.key()));
        return !oldStays && !newNamed;
    }

    static TestScopeRepository.Link numbered(TestScopeRepository.Owner owner, List<TestScopeRepository.Link> current,
            int linkNo) {
        return current.stream().filter(l -> l.linkNo() == linkNo).findFirst()
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_link", owner.id() + "#" + linkNo)));
    }

    static RecordItems.Item item(Subject subject, int no) {
        return RecordItems.numbered(subject.items(), no).orElseThrow(
                () -> new LookupException(LookupCode.NOT_FOUND, List.of("item", subject.owner().id() + "#" + no)));
    }

    /** The history row of a change of the links of a record that has no test scope. */
    private static HistoryWriter.Entry entry(Subject subject, ChangeSet changes) {
        TestScopeRepository.Owner owner = subject.owner();
        HistoryWriter.Entry entry = HistoryWriter.Entry.of(HistoryEntity.TEST_SCOPE, owner.id(), HistoryOp.EDIT, changes)
                .withOwner(owner.id()).withProject(subject.project().value());
        return subject.kind() == OwnerKind.SPEC
                ? entry.withMilestonesOf(new EntryMilestones.Item(HistoryEntity.SPEC, owner.id())) : entry;
    }

    static TestLinkResult result(WriteContext ctx, Subject subject, @Nullable String milestoneId, Change change,
            int linkNo, int members, int left, long historyId) {
        return new TestLinkResult(WriteStatus.COMMITTED, subject.project().value(), subject.kind().token(),
                subject.owner().id(), milestoneId, change.action().token(), linkNo, members, left, null, null, null, null,
                historyId, ctx.author().value(), ctx.login());
    }

    /** Whether the command names a milestone. */
    static boolean named(TestLinkCommand c) {
        return !VisibleText.isBlank("milestone_id", c.milestoneId()) || !VisibleText.isBlank("milestone", c.milestone());
    }

    /** How a link reads in the history: its number, mode, kind and pattern. */
    static String describe(TestScopeRepository.Link l) {
        return "#" + l.linkNo() + " " + l.mode().name() + " " + l.kind().name() + " " + l.pattern();
    }

    /** The record named by the command, by its kind and its id. */
    static TestScopeRepository.Owner owner(@Nullable String entity, @Nullable String id) {
        if (VisibleText.isBlank("entity", entity)) {
            throw ValidationException.invalid("entity", ValidationReason.REQUIRED);
        }
        String given = VisibleText.text("id", id, false, true);
        if (given == null) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED);
        }
        OwnerKind kind = Tokens.parse("entity", VisibleText.token(entity).toLowerCase(Locale.ROOT), OwnerKind.values());
        String key = switch (kind) {
            case ISSUE -> IssueId.of(given).value();
            case TASK -> TaskId.of(given).value();
            case SPEC -> SpecId.of(given).value();
            case ISSUE_CASE -> Long.toString(caseNumber(given));
            case ADR -> AdrId.of(given).value();
            case RULE -> WorkRuleId.of(given).value();
            case PURPOSE -> PurposeId.of(given).value();
        };
        return new TestScopeRepository.Owner(kind.name(), key);
    }

    /** The number of an observed case of an issue: a positive whole number. */
    private static long caseNumber(String given) {
        long number;
        try {
            number = Long.parseLong(given);
        } catch (NumberFormatException notANumber) {
            throw ValidationException.invalid("id", ValidationReason.MUST_BE_POSITIVE, notANumber);
        }
        if (number < 1) {
            throw ValidationException.invalid("id", ValidationReason.MUST_BE_POSITIVE);
        }
        return number;
    }

    private static Change change(TestLinkCommand c) {
        Integer item = c.item();
        if (item != null && item < 1) {
            throw ValidationException.invalid("item", ValidationReason.MUST_BE_POSITIVE);
        }
        TestLinkAction action = Tokens.parse("action", VisibleText.token(c.action()).toLowerCase(Locale.ROOT),
                TestLinkAction.values());
        if (action == TestLinkAction.ADD) {
            if (c.linkNo() != null) {
                throw ValidationException.invalid("link_no", ValidationReason.EXISTS_ONLY_FOR,
                        TestLinkAction.REMOVE.token() + ", " + TestLinkAction.CARRY.token());
            }
            TestSelectorMode mode = VisibleText.isBlank("mode", c.mode()) ? TestSelectorMode.INCLUDE
                    : Tokens.parse("mode", c.mode(), TestSelectorMode.values());
            if (VisibleText.isBlank("kind", c.kind())) {
                throw ValidationException.invalid("kind", ValidationReason.REQUIRED);
            }
            TestPatternKind kind = Tokens.parse("kind", c.kind(), TestPatternKind.values());
            return new Change(action, mode, kind, pattern(kind, c.pattern()), item, null);
        }
        if (action == TestLinkAction.MOVE) {
            moveOnly(c, item);
            return new Change(action, null, null, null, null, null);
        }
        if (c.linkNo() == null) {
            throw ValidationException.invalid("link_no", ValidationReason.REQUIRED);
        }
        if (c.linkNo() < 1) {
            throw ValidationException.invalid("link_no", ValidationReason.MUST_BE_POSITIVE);
        }
        if (c.pattern() != null || c.kind() != null || c.mode() != null) {
            throw ValidationException.invalid(c.pattern() != null ? "pattern" : c.kind() != null ? "kind" : "mode",
                    ValidationReason.EXISTS_ONLY_FOR, TestLinkAction.ADD.token());
        }
        if (action == TestLinkAction.REMOVE && item != null) {
            throw ValidationException.invalid("item", ValidationReason.EXISTS_ONLY_FOR,
                    TestLinkAction.ADD.token() + ", " + TestLinkAction.CARRY.token());
        }
        if (action == TestLinkAction.CARRY && item == null) {
            throw ValidationException.invalid("item", ValidationReason.REQUIRED);
        }
        return new Change(action, null, null, null, item, c.linkNo());
    }

    /** A move takes all links of the record to the milestone it names, so it names no link and changes none. */
    private static void moveOnly(TestLinkCommand c, @Nullable Integer item) {
        if (c.linkNo() != null) {
            throw ValidationException.invalid("link_no", ValidationReason.EXISTS_ONLY_FOR,
                    TestLinkAction.REMOVE.token() + ", " + TestLinkAction.CARRY.token());
        }
        if (item != null) {
            throw ValidationException.invalid("item", ValidationReason.EXISTS_ONLY_FOR,
                    TestLinkAction.ADD.token() + ", " + TestLinkAction.CARRY.token());
        }
        if (c.pattern() != null || c.kind() != null || c.mode() != null) {
            throw ValidationException.invalid(c.pattern() != null ? "pattern" : c.kind() != null ? "kind" : "mode",
                    ValidationReason.EXISTS_ONLY_FOR, TestLinkAction.ADD.token());
        }
        if (!named(c)) {
            throw ValidationException.invalid("milestone_id", ValidationReason.REQUIRED);
        }
    }

    /** The pattern in the form of its kind: the number of a case, the code of a tag, or a code of {@code TEST_CASE_KIND}. */
    private static String pattern(TestPatternKind kind, @Nullable String raw) {
        return switch (kind) {
            case CASE -> {
                String number = VisibleText.text("pattern", raw, false, true);
                if (!TestCaseId.isValid(number)) {
                    throw ValidationException.invalid("pattern", ValidationReason.TEST_ID_FORMAT, TestCaseId.FORM);
                }
                yield Objects.requireNonNull(number);
            }
            case TAG -> TestCaseText.tagCode(raw, "pattern");
            case KIND -> TestCaseText.requiredKindCode(raw, "pattern");
        };
    }
}
