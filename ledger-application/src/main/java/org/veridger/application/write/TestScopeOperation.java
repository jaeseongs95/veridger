// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.write.WriteResult.TestScopeResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseDemandRepository;
import org.veridger.database.repository.TestCaseRepository;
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
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestScopeAction;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseText;
import org.veridger.domain.value.Token;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;
import org.springframework.stereotype.Component;

/**
 * Adds a selector to the test scope of an issue or a task, or takes one away, and recalculates the scope against the
 * active enabled test cases linked to its milestone. The owner must be an item of that milestone to get a selector, and every
 * selector of one owner evaluates the cases linked to the same milestone. A selector can be taken away also after the owner
 * left that milestone, so that it can get a scope in the one it moved to. An author may take out any case, with the reason of
 * the change; a case that open work loses before it is met is recorded, so the reviewer of the work sees it and can return the work.
 *
 * <p>Locks, in this order: the row of the project, the grant {@code test_scope} of the project, and the summary row of the
 * milestone. One history row of entity {@code test_scope} on the owner records the change.
 */
@Component
public class TestScopeOperation extends WriteOperation<TestScopeCommand, TestScopeResult> {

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

    TestScopeOperation(WriteTools tools, TestMilestones milestones, MilestoneRepository milestoneRows, TestCaseRepository cases,
            TestTags tags, TestScopeRepository scopes, TestScopes scoping, CaseMilestones caseMilestones,
            TestCaseDemandRepository demands) {
        super(tools, ReceiptOperation.BATCH, TestScopeResult.class);
        this.milestones = milestones;
        this.milestoneRows = milestoneRows;
        this.cases = cases;
        this.tags = tags;
        this.scopes = scopes;
        this.scoping = scoping;
        this.caseMilestones = caseMilestones;
        this.demands = demands;
    }

    /** The records that own a scope. */
    enum OwnerKind implements Token {
        ISSUE, TASK;

        @Override
        public String token() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** The change as read: an added selector, or the number of one to take away. */
    record Change(TestScopeAction action, @Nullable TestSelectorMode mode, @Nullable TestPatternKind kind,
            @Nullable String pattern, @Nullable Integer selectorNo) {

        boolean adds() {
            return action == TestScopeAction.ADD;
        }
    }

    @Override
    protected Resolution resolve(TestScopeCommand c) {
        return Resolution.of(new Target(ProjectId.of(c.projectId()), Scope.TEST_SCOPE));
    }

    @Override
    protected Prepared<TestScopeResult> prepare(TestScopeCommand c) {
        ProjectId project = ProjectId.of(c.projectId());
        TestScopeRepository.Owner owner = owner(c.entity(), c.id());
        Change change = change(c);
        String reason = TestSyncOperation.limited("reason", c.reason(), MAX_REASON);
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("project_id", project.value())
                .text("entity", owner.entity()).text("id", owner.id()).text("action", change.action().token())
                .text("milestone_id", c.milestoneId()).text("milestone", c.milestone())
                .text("mode", change.mode() == null ? null : change.mode().name())
                .text("kind", change.kind() == null ? null : change.kind().name()).text("pattern", change.pattern())
                .text("selector_no", change.selectorNo() == null ? null : change.selectorNo().toString())
                .text("reason", reason);
        return new Prepared<>(payload, ctx -> execute(ctx, project, owner, c, change, reason));
    }

    private TestScopeResult execute(WriteContext ctx, ProjectId project, TestScopeRepository.Owner owner, TestScopeCommand c,
            Change change, @Nullable String reason) {
        ctx.pinProject(rows(), project);
        authorize(ctx, List.of(new Target(project, Scope.TEST_SCOPE)));
        milestones.requireEnabled(project.value());
        requireInProject(ctx, project, owner);
        List<TestScopeRepository.Selector> current = scopes.selectors(owner);
        TestMilestones.Milestone milestone = change.adds() || current.isEmpty() ? milestone(project.value(), owner, c, current)
                : milestoneOfRules(project.value(), c, current);
        Instant now = now();

        List<TestScopeRepository.Selector> after = new ArrayList<>(current);
        TestScopeRepository.Selector touched;
        if (change.adds()) {
            String pattern = Objects.requireNonNull(change.pattern());
            if (change.kind() == TestPatternKind.CASE && cases.findCase(project.value(), pattern).isEmpty()) {
                throw Rows.notFound("test_case", pattern);
            }
            if (change.kind() == TestPatternKind.TAG) {
                tags.requireForRule(project.value(), pattern);
            }
            touched = new TestScopeRepository.Selector(project.value(), owner.entity(), owner.id(),
                    scopes.nextSelectorNo(owner), milestone.id(), Objects.requireNonNull(change.mode()),
                    Objects.requireNonNull(change.kind()), pattern,
                    ctx.author().value(), now);
            after.add(touched);
        } else {
            int selectorNo = Objects.requireNonNull(change.selectorNo());
            touched = current.stream().filter(s -> s.selectorNo() == selectorNo).findFirst()
                    .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND,
                            List.of("test_selector", owner.id() + "#" + selectorNo)));
            after.remove(touched);
        }

        caseMilestones.hold(project.value(), milestone.id());
        List<TestCaseRepository.ScopeCandidate> matched = scoping.matchedBy(touched);
        Set<String> selected = scoping.select(project.value(), TestScopes.rules(after), matched);
        Set<String> present = scopes.membersAmong(owner,
                matched.stream().map(TestCaseRepository.ScopeCandidate::id).toList());
        List<String> gained = selected.stream().filter(id -> !present.contains(id)).toList();
        List<String> lost = present.stream().filter(id -> !selected.contains(id)).toList();
        int before = scopes.memberCount(owner);
        int members = before + gained.size() - lost.size();
        TestScopes.Owed owed = scoping.owed(project.value(), milestone.id(), lost);

        if (change.adds()) {
            scopes.insertSelector(touched);
        } else {
            scopes.deleteSelector(owner, touched.selectorNo());
        }
        scoping.changeMembers(owner, project.value(), milestone.id(), gained, lost);
        String text = describe(touched);
        ChangeSet changes = ChangeSet.empty()
                .with("milestone", null, milestone.name())
                .with("selector", change.adds() ? null : text, change.adds() ? text : null)
                .with("members", Integer.toString(before), Integer.toString(members))
                .with("reason", null, reason);
        long historyId = append(ctx, HistoryWriter.Entry.of(HistoryEntity.TEST_SCOPE, owner.id(),
                HistoryOp.EDIT, changes).withOwner(owner.id()).withProject(project.value()).ofMilestone(milestone.id()));
        scoping.recordDropped(ctx, owed, historyId);
        return new TestScopeResult(WriteStatus.COMMITTED, project.value(),
                HistoryEntity.valueOf(owner.entity()).token(), owner.id(), milestone.id(), change.action().token(),
                touched.selectorNo(), members, lost.size(), historyId, ctx.author().value(), ctx.login());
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
     * Ends the test scope of a task that moves to another project: its selectors and members are of a milestone of the project
     * it leaves. Open work does not move while its scope holds a case, nor while a reviewer asks for a case back. Each selector is one history row in the project it leaves.
     * The caller holds the rows of both projects.
     */
    void endMoved(WriteContext ctx, TaskId task) {
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(HistoryEntity.TASK.name(), task.value());
        List<String> asked = demands.ofOwner(owner).stream().map(TestCaseDemandRepository.Demand::caseId).toList();
        if (!asked.isEmpty()) {
            if (!scoping.openOwners(List.of(owner)).isEmpty()) {
                throw ValidationException.invalid("project_id", ValidationReason.CASES_ASKED_BACK, String.join(", ", asked));
            }
            demands.delete(owner, asked);
        }
        List<TestScopeRepository.Selector> selectors = scopes.selectors(owner);
        if (selectors.isEmpty()) {
            return;
        }
        // the selectors of one owner all read the same milestone
        String project = selectors.getFirst().projectId();
        TestMilestones.Milestone milestone = milestones.milestone(project, selectors.getFirst().milestoneId(), null);
        List<String> members = List.copyOf(scopes.members(owner));
        requireNoCases(project, milestone.id(), owner, members);
        scopes.changeMembers(owner, project, milestone.id(), List.of(), members);
        for (TestScopeRepository.Selector selector : selectors) {
            scopes.deleteSelector(owner, selector.selectorNo());
            ChangeSet changes = ChangeSet.empty().with("milestone", milestone.name(), null)
                    .with("selector", describe(selector), null);
            append(ctx, HistoryWriter.Entry.of(HistoryEntity.TEST_SCOPE, owner.id(), HistoryOp.EDIT, changes)
                    .withOwner(owner.id()).withProject(project).ofMilestone(milestone.id()));
        }
    }

    /** How a selector reads in the history: its number, mode, kind and pattern. */
    static String describe(TestScopeRepository.Selector s) {
        return "#" + s.selectorNo() + " " + s.mode().name() + " " + s.kind().name() + " " + s.pattern();
    }

    /** The owner named by the command: an issue or a task by its id. */
    static TestScopeRepository.Owner owner(@Nullable String entity, @Nullable String id) {
        if (VisibleText.isBlank("entity", entity)) {
            throw ValidationException.invalid("entity", ValidationReason.REQUIRED);
        }
        String given = VisibleText.text("id", id, false, true);
        if (given == null) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED);
        }
        return switch (Tokens.parse("entity", VisibleText.token(entity).toLowerCase(Locale.ROOT), OwnerKind.values())) {
            case ISSUE -> new TestScopeRepository.Owner(HistoryEntity.ISSUE.name(), IssueId.of(given).value());
            case TASK -> new TestScopeRepository.Owner(HistoryEntity.TASK.name(), TaskId.of(given).value());
        };
    }

    private static Change change(TestScopeCommand c) {
        return switch (Tokens.parse("action", VisibleText.token(c.action()).toLowerCase(Locale.ROOT),
                TestScopeAction.values())) {
            case ADD -> {
                if (c.selectorNo() != null) {
                    throw ValidationException.invalid("selector_no", ValidationReason.EXISTS_ONLY_FOR,
                            TestScopeAction.REMOVE.token());
                }
                TestSelectorMode mode = VisibleText.isBlank("mode", c.mode()) ? TestSelectorMode.INCLUDE
                        : Tokens.parse("mode", c.mode(), TestSelectorMode.values());
                if (VisibleText.isBlank("kind", c.kind())) {
                    throw ValidationException.invalid("kind", ValidationReason.REQUIRED);
                }
                TestPatternKind kind = Tokens.parse("kind", c.kind(), TestPatternKind.values());
                yield new Change(TestScopeAction.ADD, mode, kind, pattern(kind, c.pattern()), null);
            }
            case REMOVE -> {
                if (c.selectorNo() == null) {
                    throw ValidationException.invalid("selector_no", ValidationReason.REQUIRED);
                }
                if (c.selectorNo() < 1) {
                    throw ValidationException.invalid("selector_no", ValidationReason.MUST_BE_POSITIVE);
                }
                if (c.pattern() != null || c.kind() != null || c.mode() != null) {
                    throw ValidationException.invalid(c.pattern() != null ? "pattern" : c.kind() != null ? "kind" : "mode",
                            ValidationReason.EXISTS_ONLY_FOR, TestScopeAction.ADD.token());
                }
                yield new Change(TestScopeAction.REMOVE, null, null, null, c.selectorNo());
            }
        };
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

    private void requireInProject(WriteContext ctx, ProjectId project, TestScopeRepository.Owner owner) {
        boolean issue = Objects.equals(HistoryEntity.ISSUE.name(), owner.entity());
        ProjectId of = issue ? rows().issue(IssueId.of(owner.id())).projectId()
                : rows().task(TaskId.of(owner.id())).projectId();
        if (!Objects.equals(project, of)) {
            HistoryEntity kind = issue ? HistoryEntity.ISSUE : HistoryEntity.TASK;
            throw gate().elsewhere(ctx.session(), new Resolution.Found(of, kind.token(), owner.id()),
                    ValidationException.invalid("id", ValidationReason.TARGET_IN_OTHER_PROJECT, project.value()));
        }
    }

    /**
     * The milestone that the selectors of the owner read, for taking one of them away. A milestone that the owner is still an item
     * of must accept work, as for an added selector; one that it left does not count the owner any more, whatever its state.
     */
    private TestMilestones.Milestone milestoneOfRules(String project, TestScopeCommand c,
            List<TestScopeRepository.Selector> current) {
        TestScopeRepository.Selector rule = current.getFirst();
        HistoryEntity kind = HistoryEntity.valueOf(rule.ownerEntity());
        if (milestoneRows.milestonesForItem(project, kind, rule.ownerId()).stream()
                .anyMatch(m -> Objects.equals(m.id(), rule.milestoneId()))) {
            return milestone(project, new TestScopeRepository.Owner(rule.ownerEntity(), rule.ownerId()), c, current);
        }
        if (named(c)) {
            TestMilestones.Milestone given = milestones.milestone(project, c.milestoneId(), c.milestone());
            if (!Objects.equals(given.id(), rule.milestoneId())) {
                throw ValidationException.invalid("milestone_id", ValidationReason.TEST_SCOPE_MILESTONE, given.name());
            }
        }
        return milestones.milestone(project, rule.milestoneId(), null);
    }

    private static boolean named(TestScopeCommand c) {
        return !VisibleText.isBlank("milestone_id", c.milestoneId()) || !VisibleText.isBlank("milestone", c.milestone());
    }

    /**
     * The milestone whose linked cases the scope reads: the one the command names, else the one of the selectors the owner has, else
     * the only milestone of the owner. The owner must be an item of it, it must still accept work, and an owner whose selectors
     * read one milestone cannot add a selector that reads another.
     */
    private TestMilestones.Milestone milestone(String project, TestScopeRepository.Owner owner, TestScopeCommand c,
            List<TestScopeRepository.Selector> current) {
        HistoryEntity kind = HistoryEntity.valueOf(owner.entity());
        List<MilestoneRepository.Stored> of = milestoneRows.milestonesForItem(project, kind, owner.id());
        String id;
        String label;
        if (named(c)) {
            TestMilestones.Milestone m = milestones.milestone(project, c.milestoneId(), c.milestone());
            id = m.id();
            label = m.name();
        } else if (!current.isEmpty()) {
            id = current.getFirst().milestoneId();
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
