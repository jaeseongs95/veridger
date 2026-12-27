// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongConsumer;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.EntryMilestones;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.tests.RecordItems;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.workrule.WorkRuleHeadCache.HeadSnapshot;
import org.veridger.application.write.WriteResult.TestLinkResult;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.PurposeRepository;
import org.veridger.database.repository.TestCaseDemandRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestItemRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestLinkAction;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.IssueId;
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
 * <p>Locks, in this order: the row of the project, the grant {@code test_scope} of the project, and for an issue or a task the
 * summary row of the milestone. One history row of entity {@code test_scope} on the record records the change.
 */
@Component
public class TestLinkOperation extends WriteOperation<TestLinkCommand, TestLinkResult> {

    /** The most characters of the reason of a change. */
    public static final int MAX_REASON = 1000;

    private final TestMilestones milestones;
    private final MilestoneRepository milestoneRows;
    private final TestCaseRepository cases;
    private final TestTags tags;
    private final TestScopeRepository scopes;
    private final TestScopes scoping;
    private final CaseMilestones caseMilestones;
    private final TestCaseDemandRepository demands;
    private final IssueCaseRepository issueCases;
    private final AdrRepository adrs;
    private final WorkRuleReadRepository workRules;
    private final WorkRuleAckGate ackGate;
    private final TestItemRepository items;
    private final PurposeRepository purposes;

    TestLinkOperation(WriteTools tools, TestMilestones milestones, MilestoneRepository milestoneRows, TestCaseRepository cases,
            TestTags tags, TestScopeRepository scopes, TestScopes scoping, CaseMilestones caseMilestones,
            TestCaseDemandRepository demands, IssueCaseRepository issueCases, AdrRepository adrs, WorkRuleReadRepository workRules,
            WorkRuleAckGate ackGate, TestItemRepository items, PurposeRepository purposes) {
        super(tools, ReceiptOperation.BATCH, TestLinkResult.class);
        this.milestones = milestones;
        this.milestoneRows = milestoneRows;
        this.cases = cases;
        this.tags = tags;
        this.scopes = scopes;
        this.scoping = scoping;
        this.caseMilestones = caseMilestones;
        this.demands = demands;
        this.issueCases = issueCases;
        this.adrs = adrs;
        this.workRules = workRules;
        this.ackGate = ackGate;
        this.items = items;
        this.purposes = purposes;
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
    private record Subject(ProjectId project, TestScopeRepository.Owner owner, OwnerKind kind, List<RecordItems.Item> items,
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
        Subject subject = subject(ctx, project, owner, kind);
        List<TestScopeRepository.Link> current = scopes.links(project.value(), owner);
        if (change.action() == TestLinkAction.CARRY) {
            return carry(ctx, subject, current, change, reason);
        }
        return kind.judged() ? changeScope(ctx, subject, c, current, change, reason)
                : changeLink(ctx, subject, current, change, reason);
    }

    /** Adds or takes away a link of an issue or a task, and counts its test scope again. */
    private TestLinkResult changeScope(WriteContext ctx, Subject subject, TestLinkCommand c,
            List<TestScopeRepository.Link> current, Change change, @Nullable String reason) {
        String project = subject.project().value();
        TestScopeRepository.Owner owner = subject.owner();
        TestMilestones.Milestone milestone = change.adds() || current.isEmpty() ? milestone(project, owner, c, current)
                : milestoneOfRules(project, c, current);
        List<TestScopeRepository.Link> after = new ArrayList<>(current);
        TestScopeRepository.Link touched;
        if (change.adds()) {
            touched = added(ctx, subject, current, change, milestone.id());
            after.add(touched);
        } else {
            touched = numbered(owner, current, Objects.requireNonNull(change.linkNo()));
            after.remove(touched);
        }

        caseMilestones.hold(project, milestone.id());
        List<TestCaseRepository.ScopeCandidate> matched = scoping.matchedBy(touched);
        Set<String> selected = scoping.select(project, TestScopes.rules(after), matched);
        Set<String> present = scopes.membersAmong(owner,
                matched.stream().map(TestCaseRepository.ScopeCandidate::id).toList());
        List<String> gained = selected.stream().filter(id -> !present.contains(id)).toList();
        List<String> lost = present.stream().filter(id -> !selected.contains(id)).toList();
        int before = scopes.memberCount(owner);
        int members = before + gained.size() - lost.size();
        TestScopes.Owed owed = scoping.owed(project, milestone.id(), lost);

        if (change.adds()) {
            scopes.insertLink(touched);
        } else {
            scopes.deleteLink(project, owner, touched.linkNo());
        }
        scoping.changeMembers(owner, project, milestone.id(), gained, lost);
        ChangeSet changes = ChangeSet.empty()
                .with("milestone", null, milestone.name())
                .with("link", change.adds() ? null : describe(touched), change.adds() ? describe(touched) : null)
                .withIfChanged("item", change.adds() ? null : touched.itemText(), change.adds() ? touched.itemText() : null)
                .with("members", Integer.toString(before), Integer.toString(members))
                .with("reason", null, reason);
        long historyId = append(ctx, HistoryWriter.Entry.of(HistoryEntity.TEST_SCOPE, owner.id(),
                HistoryOp.EDIT, changes).withOwner(owner.id()).withProject(project).ofMilestone(milestone.id()));
        scoping.recordDropped(ctx, owed, historyId);
        return result(ctx, subject, milestone.id(), change, touched.linkNo(), members, lost.size(), historyId);
    }

    /** Adds or takes away the link of one case to a record that has no test scope. */
    private TestLinkResult changeLink(WriteContext ctx, Subject subject, List<TestScopeRepository.Link> current, Change change,
            @Nullable String reason) {
        TestScopeRepository.Owner owner = subject.owner();
        TestScopeRepository.Link touched;
        if (change.adds()) {
            touched = added(ctx, subject, current, change, null);
            scopes.insertLink(touched);
        } else {
            touched = numbered(owner, current, Objects.requireNonNull(change.linkNo()));
            scopes.deleteLink(subject.project().value(), owner, touched.linkNo());
        }
        ChangeSet changes = ChangeSet.empty()
                .with("link", change.adds() ? null : describe(touched), change.adds() ? describe(touched) : null)
                .withIfChanged("item", change.adds() ? null : touched.itemText(), change.adds() ? touched.itemText() : null)
                .with("reason", null, reason);
        long historyId = append(ctx, entry(subject, changes));
        return result(ctx, subject, null, change, touched.linkNo(), 0, 0, historyId);
    }

    /**
     * Points a link of a specification or a task at another of its items: the one that its case checks now. The item it checked
     * before counts as reworded into it, so a record of that item as taken out of the text is forgotten.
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
        if (replaced != null) {
            // the item that the link checked was reworded into the one it checks now: it is replaced, not taken out of the text
            LongConsumer forget = ignored -> items.undrop(owner, List.of(replaced));
            BatchBuffer batch = ctx.batch();
            if (batch == null) {
                forget.accept(historyId);
            } else {
                batch.afterHistory(historyId, forget);
            }
        }
        int members = link.milestoneId() == null ? 0 : scopes.memberCount(owner);
        return result(ctx, subject, link.milestoneId(), change, link.linkNo(), members, 0, historyId);
    }

    /** The link that an added change makes; for a record without a test scope, an equal link that it has changes nothing. */
    private TestScopeRepository.Link added(WriteContext ctx, Subject subject, List<TestScopeRepository.Link> current,
            Change change, @Nullable String milestoneId) {
        String project = subject.project().value();
        String pattern = Objects.requireNonNull(change.pattern());
        TestPatternKind kind = Objects.requireNonNull(change.kind());
        TestSelectorMode mode = Objects.requireNonNull(change.mode());
        if (kind == TestPatternKind.CASE && cases.findCase(project, pattern).isEmpty()) {
            throw Rows.notFound("test_case", pattern);
        }
        if (kind == TestPatternKind.TAG) {
            tags.requireForRule(project, pattern);
        }
        RecordItems.Item item = change.item() == null ? null : item(subject, change.item());
        String itemKey = item == null ? null : item.key();
        // a rule of a test scope may be given twice, and a case stays in the scope until every rule that holds it is gone; a link
        // of another record names one case, which it names once
        if (!subject.kind().judged() && current.stream().anyMatch(l -> l.mode() == mode && l.kind() == kind
                && Objects.equals(l.pattern(), pattern) && Objects.equals(l.itemKey(), itemKey))) {
            throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
        }
        TestScopeRepository.Owner owner = subject.owner();
        return new TestScopeRepository.Link(project, owner.entity(), owner.id(), scopes.nextLinkNo(project, owner), milestoneId, mode,
                kind, pattern, itemKey, item == null ? null : item.text(), null, subject.ruleVerNo(), ctx.author().value(),
                now());
    }

    private static TestScopeRepository.Link numbered(TestScopeRepository.Owner owner, List<TestScopeRepository.Link> current,
            int linkNo) {
        return current.stream().filter(l -> l.linkNo() == linkNo).findFirst()
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_link", owner.id() + "#" + linkNo)));
    }

    private static RecordItems.Item item(Subject subject, int no) {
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

    private static TestLinkResult result(WriteContext ctx, Subject subject, @Nullable String milestoneId, Change change,
            int linkNo, int members, int left, long historyId) {
        return new TestLinkResult(WriteStatus.COMMITTED, subject.project().value(), subject.kind().token(),
                subject.owner().id(), milestoneId, change.action().token(), linkNo, members, left, historyId,
                ctx.author().value(), ctx.login());
    }

    /** Refuses to move open work that still has cases in its scope: the project it goes to does not have them. */
    private void requireNoCases(String project, String milestoneId, TestScopeRepository.Owner owner, List<String> members) {
        if (members.isEmpty() || scoping.openOwners(List.of(owner)).isEmpty()) {
            return;
        }
        int unmet = scoping.owed(project, milestoneId, members).byOwner().getOrDefault(owner, List.of()).size();
        throw ValidationException.invalid("project_id", ValidationReason.TEST_SCOPE_REDUCED, Integer.toString(unmet),
                Integer.toString(members.size()), "0");
    }

    /**
     * Ends the links of a specification or a task that moves to another project: the cases they name are of the project it leaves.
     * The test scope of a task is of a milestone of that project too: open work does not move while its scope holds a case, nor
     * while a reviewer asks for a case back. Nor does work move while a reviewer asks for an item of its text back; the items it lost
     * are forgotten with its links. Each link is one history row in the project it leaves. The caller holds the rows of both
     * projects.
     */
    void endMoved(WriteContext ctx, ProjectId left, HistoryEntity entity, String id) {
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.name(), id);
        List<String> itemsAsked = items.demandsOf(owner).stream().map(TestItemRepository.Change::text).toList();
        if (!itemsAsked.isEmpty()) {
            throw ValidationException.invalid("project_id", ValidationReason.CASES_ASKED_BACK, String.join(" | ", itemsAsked));
        }
        items.deleteAll(owner);
        if (entity == HistoryEntity.TASK) {
            List<String> asked = demands.ofOwner(owner).stream().map(TestCaseDemandRepository.Demand::caseId).toList();
            if (!asked.isEmpty()) {
                if (!scoping.openOwners(List.of(owner)).isEmpty()) {
                    throw ValidationException.invalid("project_id", ValidationReason.CASES_ASKED_BACK, String.join(", ", asked));
                }
                demands.delete(owner, asked);
            }
        }
        String project = left.value();
        List<TestScopeRepository.Link> links = scopes.links(project, owner);
        if (links.isEmpty()) {
            return;
        }
        // the links of one task all read the same milestone; those of a specification read none
        String milestoneId = links.getFirst().milestoneId();
        TestMilestones.Milestone milestone = milestoneId == null ? null : milestones.milestone(project, milestoneId, null);
        if (milestone != null) {
            List<String> members = List.copyOf(scopes.members(owner));
            requireNoCases(project, milestone.id(), owner, members);
            scopes.changeMembers(owner, project, milestone.id(), List.of(), members);
        }
        for (TestScopeRepository.Link link : links) {
            scopes.deleteLink(project, owner, link.linkNo());
            ChangeSet changes = ChangeSet.empty().with("milestone", milestone == null ? null : milestone.name(), null)
                    .with("link", describe(link), null);
            HistoryWriter.Entry entry = HistoryWriter.Entry.of(HistoryEntity.TEST_SCOPE, owner.id(), HistoryOp.EDIT, changes)
                    .withOwner(owner.id()).withProject(project);
            append(ctx, milestone == null ? entry : entry.ofMilestone(milestone.id()));
        }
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

    /**
     * The record of the change as it is now: it must be of the project of the command, and a work rule must be in effect in it. A
     * specification or a task is read with its items.
     */
    private Subject subject(WriteContext ctx, ProjectId project, TestScopeRepository.Owner owner, OwnerKind kind) {
        String id = owner.id();
        List<RecordItems.Item> items = List.of();
        Long ruleVerNo = null;
        ProjectId of = switch (kind) {
            case ISSUE -> rows().issue(IssueId.of(id)).projectId();
            case TASK -> {
                Task task = rows().task(TaskId.of(id));
                items = RecordItems.of(task.successCondition());
                yield task.projectId();
            }
            case SPEC -> {
                Spec spec = rows().spec(SpecId.of(id));
                items = RecordItems.of(spec.acceptanceCriteria());
                yield spec.projectId();
            }
            case ISSUE_CASE -> rows().issue(issueCases.findById(Long.valueOf(id))
                    .orElseThrow(() -> Rows.notFound(OwnerKind.ISSUE_CASE.token(), id)).issueId()).projectId();
            case ADR -> adrs.findById(AdrId.of(id)).orElseThrow(() -> Rows.notFound(OwnerKind.ADR.token(), id)).projectId();
            case RULE -> {
                ruleVerNo = ruleVersion(ctx, project, id);
                yield project;
            }
            case PURPOSE -> ProjectId.of(purposes.find(id).orElseThrow(() -> Rows.notFound(OwnerKind.PURPOSE.token(), id))
                    .projectId());
        };
        if (!Objects.equals(project, of)) {
            throw gate().elsewhere(ctx.session(), new Resolution.Found(of, kind.entity.token(), id),
                    ValidationException.invalid("id", ValidationReason.TARGET_IN_OTHER_PROJECT, project.value()));
        }
        return new Subject(project, owner, kind, items, ruleVerNo);
    }

    /** The version of the work rule that is in effect in the project; a rule that is not is refused. */
    private long ruleVersion(WriteContext ctx, ProjectId project, String ruleId) {
        HeadSnapshot head = ctx.workRuleHead(project, ackGate::loadHead);
        return (head.revNo() > 0 ? workRules.rulesOfProjectRev(project.value(), head.revNo()) : List.<RuleVerRow>of()).stream()
                .filter(rule -> Objects.equals(rule.ruleId(), ruleId)).map(RuleVerRow::verNo).findFirst()
                .orElseThrow(() -> ValidationException.invalid("id", ValidationReason.WORK_RULE_NOT_APPLICABLE, ruleId));
    }

    /**
     * The milestone that the links of the record read, for taking one of them away. A milestone that the record is still an item
     * of must accept work, as for an added link; one that it left does not count the record any more, whatever its state.
     */
    private TestMilestones.Milestone milestoneOfRules(String project, TestLinkCommand c, List<TestScopeRepository.Link> current) {
        TestScopeRepository.Link rule = current.getFirst();
        String ruleMilestone = Objects.requireNonNull(rule.milestoneId());
        HistoryEntity kind = HistoryEntity.valueOf(rule.ownerEntity());
        if (milestoneRows.milestonesForItem(project, kind, rule.ownerId()).stream()
                .anyMatch(m -> Objects.equals(m.id(), ruleMilestone))) {
            return milestone(project, new TestScopeRepository.Owner(rule.ownerEntity(), rule.ownerId()), c, current);
        }
        if (named(c)) {
            TestMilestones.Milestone given = milestones.milestone(project, c.milestoneId(), c.milestone());
            if (!Objects.equals(given.id(), ruleMilestone)) {
                throw ValidationException.invalid("milestone_id", ValidationReason.TEST_SCOPE_MILESTONE, given.name());
            }
        }
        return milestones.milestone(project, ruleMilestone, null);
    }

    private static boolean named(TestLinkCommand c) {
        return !VisibleText.isBlank("milestone_id", c.milestoneId()) || !VisibleText.isBlank("milestone", c.milestone());
    }

    /**
     * The milestone whose linked cases the scope reads: the one the command names, else the one of the links the record has, else
     * the only milestone of the record. The record must be an item of it, it must still accept work, and a record whose links read
     * one milestone cannot add a link that reads another.
     */
    private TestMilestones.Milestone milestone(String project, TestScopeRepository.Owner owner, TestLinkCommand c,
            List<TestScopeRepository.Link> current) {
        HistoryEntity kind = HistoryEntity.valueOf(owner.entity());
        List<MilestoneRepository.Stored> of = milestoneRows.milestonesForItem(project, kind, owner.id());
        String id;
        String label;
        if (named(c)) {
            TestMilestones.Milestone m = milestones.milestone(project, c.milestoneId(), c.milestone());
            id = m.id();
            label = m.name();
        } else if (!current.isEmpty()) {
            id = Objects.requireNonNull(current.getFirst().milestoneId());
            label = id;
        } else if (of.size() == 1) {
            id = of.getFirst().id();
            label = of.getFirst().name();
        } else {
            throw ValidationException.invalid("milestone_id", ValidationReason.TEST_SCOPE_MILESTONE,
                    of.isEmpty() ? "-" : String.join(", ", of.stream().map(MilestoneRepository.Stored::name).toList()));
        }
        String wanted = id;
        MilestoneRepository.Stored stored = of.stream().filter(m -> Objects.equals(m.id(), wanted)).findFirst()
                .orElseThrow(() -> ValidationException.invalid("milestone_id", ValidationReason.TEST_SCOPE_MILESTONE,
                        label));
        if (!current.isEmpty() && !Objects.equals(current.getFirst().milestoneId(), stored.id())) {
            throw ValidationException.invalid("milestone_id", ValidationReason.TEST_SCOPE_MILESTONE, stored.name());
        }
        if (!stored.status().acceptsWork()) {
            throw new TransitionException(TransitionCode.MILESTONE_NOT_ACTIVE,
                    List.of(stored.name(), stored.status().name()));
        }
        return new TestMilestones.Milestone(stored.id(), stored.name());
    }
}
