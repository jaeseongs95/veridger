// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.gate.Lookup;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.history.Snapshot;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.workrule.WorkRuleHeadCache.HeadSnapshot;
import org.veridger.application.write.WriteResult.LinkResult;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.domain.model.IssueRuleLink;
import org.veridger.domain.workrule.WorkRuleId;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CodeCatalog;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.CriterionLink;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.IssueRelation;
import org.veridger.domain.model.IssueSpecLink;
import org.veridger.domain.model.IssueTaskLink;
import org.veridger.domain.model.Link;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.model.SpecTaskLink;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.MilestoneIds;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.TestCaseId;

/**
 * Links or unlinks issues, specifications, tasks, milestone criteria, and issue-to-issue relations.
 * Adding an existing link or removing an absent one fails with {@code NOTHING_CHANGES}; unlinking records the removed
 * row in {@code before_data}.
 */
@Component
public class LinkOperation extends WriteOperation<LinkCommand, LinkResult> {

    private final WriteGate gate;
    private final Rows rows;
    private final CommonCodeRepository codes;
    private static final ScopedValue<String> CONSOLE_EVIDENCE = ScopedValue.newInstance();

    private final LinkRepository links;
    private final MilestoneRepository milestones;
    private final WorkRuleReadRepository workRules;
    private final WorkRuleAckGate ackGate;
    private final HistoryRepository historyRows;
    private final HistoryWriter history;
    private final TestCaseRepository testCases;
    private final TestCaseSpecs testCaseSpecs;
    private final TestRunRepository testRuns;
    private final TestWaiverRepository testWaivers;
    private final TestMilestonePin milestonePin;
    private final TestMilestones testMilestones;
    private final TestScopes testScopes;
    private final TestTags testTags;
    private final TestStandings testStandings;
    private final ProjectAttributeService attributes;
    private final Clock clock;

    @Autowired
    LinkOperation(WriteGate gate, ReceiptService receipts, Rows rows, CommonCodeRepository codes,
            LinkRepository links, MilestoneRepository milestones, WorkRuleReadRepository workRules,
            WorkRuleAckGate ackGate, HistoryRepository historyRows, HistoryWriter history,
            TestCaseRepository testCases, TestCaseSpecs testCaseSpecs, TestRunRepository testRuns,
            TestWaiverRepository testWaivers,
            TestMilestonePin milestonePin, TestMilestones testMilestones, TestScopes testScopes, TestTags testTags,
            TestStandings testStandings, ProjectAttributeService attributes, Clock clock) {
        super(gate, receipts, ReceiptOperation.LINK, LinkResult.class);
        this.gate = gate;
        this.rows = rows;
        this.codes = codes;
        this.links = links;
        this.milestones = milestones;
        this.workRules = workRules;
        this.ackGate = ackGate;
        this.historyRows = historyRows;
        this.history = history;
        this.testCases = testCases;
        this.testCaseSpecs = testCaseSpecs;
        this.testRuns = testRuns;
        this.testWaivers = testWaivers;
        this.milestonePin = milestonePin;
        this.testMilestones = testMilestones;
        this.testScopes = testScopes;
        this.testTags = testTags;
        this.testStandings = testStandings;
        this.attributes = attributes;
        this.clock = clock;
    }

    private void requireActiveCriterionMilestone(Criterion row) {
        MilestoneRepository.Stored stored = milestones.findById(row.projectId().value(), row.milestoneId())
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("milestone", row.milestoneId())));
        if (!stored.status().acceptsWork()) {
            throw new TransitionException(TransitionCode.MILESTONE_NOT_ACTIVE,
                    List.of(stored.name(), stored.status().name()));
        }
    }

    private LinkKind knownKind(@Nullable String token) {
        LinkKind kind = LinkKind.ofToken(token);
        if (kind != LinkKind.RELATION) {
            return kind;
        }
        CodeCatalog catalog = codes.catalog(CodeGroup.RELATION_KIND);
        if (token != null && catalog.entries().stream().anyMatch(e -> Objects.equals(e.code().value(), token))) {
            return kind;
        }
        throw unknownKind(catalog, token);
    }

    private CodeDirection directionOf(@Nullable String token) {
        CodeCatalog catalog = codes.catalog(CodeGroup.RELATION_KIND);
        if (token == null) {
            throw unknownKind(catalog, null);
        }
        return catalog.directionOf(CodeValue.of(token)).orElseThrow(() -> unknownKind(catalog, token));
    }

    private static ValidationException unknownKind(CodeCatalog catalog, @Nullable String token) {
        List<String> allowed = new ArrayList<>();
        for (LinkKind kind : LinkKind.values()) {
            if (kind != LinkKind.RELATION) {
                allowed.add(kind.token());
            }
        }
        catalog.validCodes().forEach(code -> allowed.add(code.value()));
        return ValidationException.invalid("kind", ValidationReason.UNKNOWN_VALUE, allowed, String.valueOf(token));
    }

    @Override
    protected Lookup resolve(LinkCommand c) {
        return Lookup.afterActor(() -> switch (knownKind(c.kind())) {
            case ISSUE_TASK -> List.of(
                    new Target(rows.issue(IssueId.of(c.a())).projectId(), Scope.ISSUE_UPDATE),
                    new Target(rows.task(TaskId.of(c.b())).projectId(), Scope.ISSUE_UPDATE));
            case ISSUE_SPEC -> List.of(
                    new Target(rows.issue(IssueId.of(c.a())).projectId(), Scope.SPEC_UPDATE),
                    new Target(rows.spec(SpecId.of(c.b())).projectId(), Scope.SPEC_UPDATE));
            case SPEC_TASK -> List.of(
                    new Target(rows.spec(SpecId.of(c.a())).projectId(), Scope.SPEC_UPDATE),
                    new Target(rows.task(TaskId.of(c.b())).projectId(), Scope.SPEC_UPDATE));
            case CRITERION_TASK -> List.of(
                    new Target(rows.criterion(CriterionId.of(c.a())).projectId(), Scope.CRITERION_UPDATE),
                    new Target(rows.task(TaskId.of(c.b())).projectId(), Scope.CRITERION_UPDATE));
            case CRITERION_ISSUE -> List.of(
                    new Target(rows.criterion(CriterionId.of(c.a())).projectId(), Scope.CRITERION_UPDATE),
                    new Target(rows.issue(IssueId.of(c.b())).projectId(), Scope.CRITERION_UPDATE));
            case CRITERION_SPEC -> List.of(
                    new Target(rows.criterion(CriterionId.of(c.a())).projectId(), Scope.CRITERION_UPDATE),
                    new Target(rows.spec(SpecId.of(c.b())).projectId(), Scope.CRITERION_UPDATE));
            case RELATION -> List.of(
                    new Target(rows.issue(IssueId.of(c.a())).projectId(), Scope.ISSUE_UPDATE),
                    new Target(rows.issue(IssueId.of(c.b())).projectId(), Scope.ISSUE_UPDATE));
            case ISSUE_RULE -> {
                WorkRuleId.of(c.b());
                yield List.of(new Target(rows.issue(IssueId.of(c.a())).projectId(), Scope.ISSUE_UPDATE));
            }
            case TEST_CASE_MILESTONE -> {
                MilestoneIds.required("b", c.b());
                yield List.of(new Target(projectOfCase(TestCaseId.of(c.a())), Scope.TEST_SYNC));
            }
            case TEST_CASE_SPEC -> List.of(
                    new Target(projectOfCase(TestCaseId.of(c.a())), Scope.TEST_SYNC),
                    new Target(rows.spec(SpecId.of(c.b())).projectId(), Scope.SPEC_UPDATE));
        });
    }

    private ProjectId projectOfCase(TestCaseId id) {
        return testCases.findCase(id.value()).map(kase -> ProjectId.of(kase.projectId()))
                .orElseThrow(() -> Rows.notFound("test_case", id.value()));
    }

    @Override
    protected Prepared<LinkResult> prepare(LinkCommand c) {
        LinkKind kind = LinkKind.ofToken(c.kind());
        boolean remove = c.remove() != null && c.remove();
        CodeDirection direction = kind == LinkKind.RELATION ? directionOf(c.kind()) : CodeDirection.CANONICAL;
        List<String> ends = switch (kind) {
            case ISSUE_TASK -> List.of(IssueId.of(c.a()).value(), TaskId.of(c.b()).value());
            case ISSUE_SPEC -> List.of(IssueId.of(c.a()).value(), SpecId.of(c.b()).value());
            case SPEC_TASK -> List.of(SpecId.of(c.a()).value(), TaskId.of(c.b()).value());
            case CRITERION_TASK -> List.of(CriterionId.of(c.a()).value(), TaskId.of(c.b()).value());
            case CRITERION_ISSUE -> List.of(CriterionId.of(c.a()).value(), IssueId.of(c.b()).value());
            case CRITERION_SPEC -> List.of(CriterionId.of(c.a()).value(), SpecId.of(c.b()).value());
            case RELATION -> {
                IssueRelation.Pair pair = IssueRelation.Pair.of(IssueId.of(c.a()), IssueId.of(c.b()), direction);
                yield List.of(pair.first().value(), pair.second().value());
            }
            case ISSUE_RULE -> List.of(IssueId.of(c.a()).value(), WorkRuleId.of(c.b()).value());
            case TEST_CASE_MILESTONE -> List.of(TestCaseId.of(c.a()).value(), MilestoneIds.required("b", c.b()));
            case TEST_CASE_SPEC -> List.of(TestCaseId.of(c.a()).value(), SpecId.of(c.b()).value());
        };
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("kind", c.kind())
                .text("a", ends.get(0)).text("b", ends.get(1)).text("remove", Boolean.toString(remove));
        // the ends as given, for a relation may name them in either order; each is present once its id was read
        String token = Objects.requireNonNull(c.kind());
        String a = Objects.requireNonNull(c.a());
        String b = Objects.requireNonNull(c.b());
        return new Prepared<>(payload, ctx -> execute(ctx, kind, token, a, b, direction, remove));
    }

    private record PreparedLink(Link link, ProjectId ownerProject) {
    }

    private LinkResult execute(WriteContext ctx, LinkKind kind, String token, String a, String b,
            CodeDirection direction, boolean remove) {
        if (kind == LinkKind.TEST_CASE_MILESTONE) {
            return executeTestCaseMilestone(ctx, TestCaseId.of(a).value(), MilestoneIds.required("b", b), remove);
        }
        if (kind == LinkKind.TEST_CASE_SPEC) {
            return executeTestCaseSpec(ctx, TestCaseId.of(a), SpecId.of(b), remove);
        }
        AuthorId author = ctx.author();
        // Canonical entity pin order: spec -> task -> criterion (issues cannot move projects), then session_grant asc.
        PreparedLink prepared = switch (kind) {
            case ISSUE_TASK -> {
                IssueId issue = IssueId.of(a);
                TaskId task = TaskId.of(b);
                ctx.requirePinnedIssue(issue);
                ProjectId issueProject = rows.issue(issue).projectId();
                ProjectId taskProject = ctx.pinTask(rows, task);
                ctx.authorize(gate, List.of(new Target(issueProject, Scope.ISSUE_UPDATE),
                        new Target(taskProject, Scope.ISSUE_UPDATE)));
                yield new PreparedLink(new IssueTaskLink(issue, task, author), issueProject);
            }
            case ISSUE_SPEC -> {
                IssueId issue = IssueId.of(a);
                SpecId spec = SpecId.of(b);
                ctx.requirePinnedIssue(issue);
                ProjectId issueProject = rows.issue(issue).projectId();
                ProjectId specProject = ctx.pinSpec(rows, spec);
                ctx.authorize(gate, List.of(new Target(issueProject, Scope.SPEC_UPDATE),
                        new Target(specProject, Scope.SPEC_UPDATE)));
                yield new PreparedLink(new IssueSpecLink(issue, spec, author), issueProject);
            }
            case SPEC_TASK -> {
                SpecId spec = SpecId.of(a);
                TaskId task = TaskId.of(b);
                ProjectId specProject = ctx.pinSpec(rows, spec);
                ProjectId taskProject = ctx.pinTask(rows, task);
                ctx.authorize(gate, List.of(new Target(specProject, Scope.SPEC_UPDATE),
                        new Target(taskProject, Scope.SPEC_UPDATE)));
                yield new PreparedLink(new SpecTaskLink(spec, task, author), specProject);
            }
            case CRITERION_TASK -> {
                CriterionId criterion = CriterionId.of(a);
                TaskId task = TaskId.of(b);
                ProjectId projectHint = !remove && !ctx.isBatched() ? pinCriterionProjectHint(ctx, criterion) : null;
                ProjectId taskProject = ctx.pinTask(rows, task);
                ProjectId criterionProject = pinLinkedCriterion(ctx, criterion, projectHint, taskProject, remove);
                yield new PreparedLink(CriterionLink.toTask(criterion, task, author), criterionProject);
            }
            case CRITERION_ISSUE -> {
                CriterionId criterion = CriterionId.of(a);
                IssueId issue = IssueId.of(b);
                ProjectId projectHint = !remove && !ctx.isBatched() ? pinCriterionProjectHint(ctx, criterion) : null;
                ctx.requirePinnedIssue(issue);
                ProjectId issueProject = rows.issue(issue).projectId();
                ProjectId criterionProject = pinLinkedCriterion(ctx, criterion, projectHint, issueProject, remove);
                yield new PreparedLink(CriterionLink.toIssue(criterion, issue, author), criterionProject);
            }
            case CRITERION_SPEC -> {
                CriterionId criterion = CriterionId.of(a);
                SpecId spec = SpecId.of(b);
                ProjectId projectHint = !remove && !ctx.isBatched() ? pinCriterionProjectHint(ctx, criterion) : null;
                ProjectId specProject = ctx.pinSpec(rows, spec);
                ProjectId criterionProject = pinLinkedCriterion(ctx, criterion, projectHint, specProject, remove);
                yield new PreparedLink(CriterionLink.toSpec(criterion, spec, author), criterionProject);
            }
            case RELATION -> {
                IssueId first = IssueId.of(a);
                IssueId second = IssueId.of(b);
                ctx.requirePinnedIssue(first);
                ctx.requirePinnedIssue(second);
                ProjectId firstProject = rows.issue(first).projectId();
                ProjectId secondProject = rows.issue(second).projectId();
                ctx.authorize(gate, List.of(new Target(firstProject, Scope.ISSUE_UPDATE),
                        new Target(secondProject, Scope.ISSUE_UPDATE)));
                // the direction that decided the order of the two ends must still be the one of the code until this
                // transaction ends (the owner cannot change it while a relation is being stored)
                ctx.holdRelationDirection(codes, token, direction);
                IssueRelation relation = IssueRelation.between(first, second, CodeValue.of(token), direction, author);
                if (!remove) {
                    codes.catalog(CodeGroup.RELATION_KIND).check("issue_relation.kind", relation.relation(), null);
                }
                ProjectId ownerProject = Objects.equals(relation.a(), first) ? firstProject : secondProject;
                yield new PreparedLink(relation, ownerProject);
            }
            case ISSUE_RULE -> {
                IssueId issue = IssueId.of(a);
                WorkRuleId rule = WorkRuleId.of(b);
                ctx.requirePinnedIssue(issue);
                ProjectId issueProject = rows.issue(issue).projectId();
                ctx.authorize(gate, List.of(new Target(issueProject, Scope.ISSUE_UPDATE)));
                if (!remove) {
                    HeadSnapshot head = ctx.workRuleHead(issueProject, ackGate::loadHead);
                    boolean effective = head.revNo() > 0 && workRules.rulesOfProjectRev(issueProject.value(),
                            head.revNo()).stream().map(RuleVerRow::ruleId)
                            .anyMatch(id -> Objects.equals(id, rule.value()));
                    if (!effective) {
                        throw ValidationException.invalid("b", ValidationReason.WORK_RULE_NOT_APPLICABLE, rule.value());
                    }
                }
                yield new PreparedLink(new IssueRuleLink(issue, rule, author), issueProject);
            }
            case TEST_CASE_MILESTONE, TEST_CASE_SPEC -> throw new IllegalStateException("handled before switch");
        };
        Link link = prepared.link();
        String historyKey = HistoryKey.entityId(link);
        HistoryWriter.Entry entry = HistoryWriter.Entry.of(link.historyEntity(), historyKey,
                remove ? HistoryOp.UNLINK : HistoryOp.LINK,
                remove ? ChangeSet.empty().with("kind", token, null) : ChangeSet.empty().with("kind", null, token))
                .withOwner(HistoryKey.owner(link))
                .withProject(prepared.ownerProject().value())
                .withMilestonesOf(HistoryKey.ends(link));
        try {
            if (remove) {
                Snapshot stored = stored(ctx, link).orElseThrow(
                        () -> new TransitionException(TransitionCode.NOTHING_CHANGES, List.of()));
                if (!removeLink(link)) {
                    throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
                }
                entry = entry.withBefore(stored);
            } else if (!addLink(link)) {
                throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
            }
        } catch (DuplicateKeyException e) {
            throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of(), e);
        }
        long historyId = ctx.appendHistory(history, entry);
        return new LinkResult(WriteStatus.COMMITTED, link.historyEntity().token(), historyKey, remove,
                historyId, author.value(), ctx.login());
    }

    /** Runs a link/unlink from the authenticated owner console, recording console evidence in history. */
    LinkResult runAsConsole(org.veridger.domain.value.OwnerIdentity owner, LinkCommand command) {
        return ScopedValue.where(CONSOLE_EVIDENCE, ConsoleTransitionService.EVIDENCE_PREFIX + owner.value())
                .call(() -> runAsConsole(command));
    }

    /** Links a case to a specification of its project that it checks, or takes the link away. */
    private LinkResult executeTestCaseSpec(WriteContext ctx, TestCaseId caseId, SpecId spec, boolean remove) {
        ProjectId project = projectOfCase(caseId);
        ctx.pinProject(rows, project);
        ProjectId specProject = ctx.pinSpec(rows, spec);
        if (!ctx.session().console()) {
            ctx.authorize(gate, List.of(new Target(project, Scope.TEST_SYNC),
                    new Target(specProject, Scope.SPEC_UPDATE)));
        }
        testMilestones.requireEnabled(project.value());
        long historyId;
        if (remove) {
            historyId = testCaseSpecs.unlink(ctx, project, caseId.value(), spec, consoleEvidence(ctx));
        } else {
            TestCaseSpecs.requireSameProject(project, specProject, "b");
            historyId = testCaseSpecs.link(ctx, project, caseId.value(), spec,
                    clock.instant().truncatedTo(ChronoUnit.MICROS), consoleEvidence(ctx));
        }
        return new LinkResult(WriteStatus.COMMITTED, HistoryEntity.TEST_CASE.token(), caseId.value() + "@" + spec.value(),
                remove, historyId, ctx.author().value(), ctx.login());
    }

    /** The evidence of a link that the owner makes at the console; none for any other caller. */
    private static @Nullable Evidence consoleEvidence(WriteContext ctx) {
        return ctx.session().console() && CONSOLE_EVIDENCE.isBound() ? Evidence.of(CONSOLE_EVIDENCE.get(), null, null) : null;
    }

    private LinkResult executeTestCaseMilestone(WriteContext ctx, String caseId, String milestoneId, boolean remove) {
        TestCaseRepository.Case initial = testCases.findCase(caseId)
                .orElseThrow(() -> Rows.notFound("test_case", caseId));
        ProjectId project = ProjectId.of(initial.projectId());
        ctx.pinProject(rows, project);
        if (!ctx.session().console()) {
            ctx.authorize(gate, List.of(new Target(project, Scope.TEST_SYNC)));
        }
        testMilestones.requireEnabled(project.value());
        TestCaseRepository.Case kase = testCases.findCase(project.value(), caseId)
                .orElseThrow(() -> Rows.notFound("test_case", caseId));
        MilestoneRepository.Stored ms = milestones.findById(project.value(), milestoneId)
                .orElseThrow(() -> Rows.notFound("milestone", milestoneId));
        TestRunRepository.Summary summary = testRuns.ensureSummary(project.value(), ms.id());
        milestonePin.pin(project.value(), ms.id());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (remove) {
            Optional<TestCaseRepository.MilestoneLink> existingLink = testCases.findMilestoneLink(project.value(),
                    kase.id(), ms.id());
            if (existingLink.isEmpty()) {
                throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
            }
            if (!ctx.session().console()) {
                if (!ms.status().acceptsWork()) {
                    throw new TransitionException(TransitionCode.MILESTONE_NOT_ACTIVE,
                            List.of(ms.name(), ms.status().name()));
                }
                if (!existingLink.orElseThrow().disabled()) {
                    TestStanding standing = testStandings.ofScope(project.value(), ms.id(), List.of(kase.id()), null)
                            .getOrDefault(kase.id(), TestStanding.NOT_RUN);
                    if (attributes.of(project.value()).testGate()
                            && (!standing.satisfied()
                                    || testScopes.hasUnmetReturnedOwner(project.value(), ms.id(), kase.id()))) {
                        throw ValidationException.invalid("a", ValidationReason.TEST_CASE_UNMET_PROTECTED, kase.id(),
                                ms.name());
                    }
                    TestScopes.ScopeReduction reduction = testScopes.checkSingleCaseReduction(project.value(), ms.id(),
                            kase, Set.of(), false, standing);
                    if (reduction.blocks()) {
                        throw ValidationException.invalid("a", ValidationReason.TEST_SCOPE_REDUCED,
                                Integer.toString(reduction.unmetLost()), Integer.toString(reduction.beforeSize()),
                                Integer.toString(reduction.afterSize()));
                    }
                }
            }
            testCases.unlinkCase(project.value(), kase.id(), ms.id());
            testRuns.deleteCaseState(project.value(), ms.id(), kase.id());
            testWaivers.expireStandingOfCase(project.value(), ms.id(), kase.id(), ctx.author().value(), now,
                    "unlinked from milestone");
            testScopes.removeCaseFromMilestone(project.value(), ms.id(), kase.id());
            testStandings.refreshSummary(project.value(), ms.id());
        } else {
            if (!ms.status().acceptsWork()) {
                throw new TransitionException(TransitionCode.MILESTONE_NOT_ACTIVE,
                        List.of(ms.name(), ms.status().name()));
            }
            if (kase.state() != TestCaseState.ACTIVE) {
                throw ValidationException.invalid("a", ValidationReason.TEST_CASE_NOT_IN_MILESTONE, kase.id());
            }
            if (testCases.findMilestoneLink(project.value(), kase.id(), ms.id()).isPresent()) {
                throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
            }
            testCases.linkCases(List.of(new TestCaseRepository.MilestoneLink(project.value(), kase.id(), ms.id(), false,
                    summary.publishSeq(), ctx.author().value(), now)));
            testScopes.updateCaseInMilestone(project.value(), ms.id(), kase,
                    testTags.codesOf(project.value(), kase.id()), true);
            testStandings.refreshSummary(project.value(), ms.id());
        }
        ChangeSet changes = ChangeSet.empty().with("milestone", remove ? ms.name() : null, remove ? null : ms.name());
        HistoryWriter.Entry historyEntry = HistoryWriter.Entry.of(HistoryEntity.TEST_CASE, kase.id(),
                remove ? HistoryOp.UNLINK : HistoryOp.LINK, changes).withOwner(ms.id()).withProject(project.value())
                .ofMilestone(ms.id());
        historyEntry = remove ? historyEntry.unlinking(project.value(), HistoryEntity.TEST_CASE, kase.id(), ms.id())
                : historyEntry.linking(project.value(), HistoryEntity.TEST_CASE, kase.id(), ms.id());
        Evidence evidence = consoleEvidence(ctx);
        if (evidence != null) {
            historyEntry = historyEntry.withEvidence(evidence);
        }
        long historyId = ctx.appendHistory(history, historyEntry);
        return new LinkResult(WriteStatus.COMMITTED, HistoryEntity.TEST_CASE.token(), kase.id() + "@" + ms.id(),
                remove, historyId, ctx.author().value(), ctx.login());
    }

    private boolean addLink(Link link) {
        return switch (link) {
            case IssueTaskLink l -> links.add(l);
            case IssueSpecLink l -> links.add(l);
            case SpecTaskLink l -> links.add(l);
            case IssueRelation l -> links.add(l);
            case CriterionLink l -> links.add(l);
            case IssueRuleLink l -> links.add(l);
        };
    }

    private boolean removeLink(Link link) {
        return switch (link) {
            case IssueTaskLink l -> links.remove(l.issueId(), l.taskId());
            case IssueSpecLink l -> links.remove(l.issueId(), l.specId());
            case SpecTaskLink l -> links.remove(l.specId(), l.taskId());
            case IssueRelation l -> links.remove(l);
            case CriterionLink l -> links.remove(l);
            case IssueRuleLink l -> links.remove(l.issueId(), l.ruleId());
        };
    }

    private ProjectId pinCriterionProjectHint(WriteContext ctx, CriterionId criterion) {
        ProjectId hint = rows.criterion(criterion).projectId();
        ctx.pinProject(rows, hint);
        return hint;
    }

    /**
     * Pins the criterion of a criterion link once its other end ({@code otherProject}) is pinned, authorizes both ends, and for a
     * new link checks the pinned project against {@code hint} and requires the milestone of the criterion to be active.
     */
    private ProjectId pinLinkedCriterion(WriteContext ctx, CriterionId criterion, @Nullable ProjectId hint,
            ProjectId otherProject, boolean remove) {
        ProjectId criterionProject = ctx.pinCriterion(rows, criterion);
        if (!remove) {
            verifyPinnedCriterionProject(ctx, criterion, hint, criterionProject);
        }
        ctx.authorize(gate, List.of(new Target(otherProject, Scope.CRITERION_UPDATE),
                new Target(criterionProject, Scope.CRITERION_UPDATE)));
        if (!remove) {
            requireActiveCriterionMilestone(rows.criterion(criterion));
        }
        return criterionProject;
    }

    private void verifyPinnedCriterionProject(WriteContext ctx, CriterionId criterion, @Nullable ProjectId hint,
            ProjectId pinnedProject) {
        if (ctx.isBatched()) {
            ctx.pinProject(rows, pinnedProject);
        } else if (!Objects.equals(pinnedProject, hint)) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION,
                    List.of(HistoryEntity.CRITERION.token(), criterion.value()));
        }
    }

    private Optional<Snapshot> stored(WriteContext ctx, Link link) {
        return switch (link) {
            case IssueTaskLink l -> links.tasksOf(l.issueId()).stream()
                    .filter(x -> Objects.equals(x.taskId(), l.taskId()))
                    .findFirst().map(Snapshot.IssueTaskRow::of);
            case IssueSpecLink l -> links.specsOfIssue(l.issueId()).contains(l.specId().value())
                    ? Optional.of(new Snapshot.IssueSpecRow(l.issueId().value(), l.specId().value(),
                            latestCreator(ctx, HistoryEntity.ISSUE_SPEC, HistoryKey.entityId(l))))
                    : Optional.empty();
            case SpecTaskLink l -> links.tasksOfSpec(l.specId()).contains(l.taskId().value())
                    ? Optional.of(new Snapshot.SpecTaskRow(l.specId().value(), l.taskId().value(),
                            latestCreator(ctx, HistoryEntity.SPEC_TASK, HistoryKey.entityId(l))))
                    : Optional.empty();
            case IssueRelation l -> links.relationsOf(l.a()).stream()
                    .filter(x -> Objects.equals(x.a(), l.a()) && Objects.equals(x.b(), l.b())
                            && Objects.equals(x.relation(), l.relation()))
                    .findFirst().map(Snapshot.IssueRelationRow::of);
            case CriterionLink l -> links.linksOf(l.criterionId()).stream()
                    .filter(x -> Objects.equals(x.linkKey(), l.linkKey()))
                    .findFirst().map(Snapshot.CriterionLinkRow::of);
            case IssueRuleLink l -> links.rulesOfIssue(l.issueId()).stream()
                    .filter(x -> Objects.equals(x.ruleId(), l.ruleId()))
                    .findFirst().map(Snapshot.IssueRuleRow::of);
        };
    }

    private String latestCreator(WriteContext ctx, HistoryEntity entity, String historyId) {
        if (ctx.isBatched()) {
            Optional<AuthorId> buffered = Objects.requireNonNull(ctx.batch()).latestLinkAuthor(entity, historyId);
            if (buffered.isPresent()) {
                return buffered.orElseThrow().value();
            }
        }
        List<HistoryEntry> entries = historyRows.findByEntityAndEntityIdOrderById(entity, historyId);
        for (int i = entries.size() - 1; i >= 0; i--) {
            HistoryEntry entry = entries.get(i);
            if (entry.op() == HistoryOp.LINK || entry.op() == HistoryOp.IMPORT) {
                return entry.authorId().value();
            }
        }
        return AuthorId.OWNER.value();
    }
}
