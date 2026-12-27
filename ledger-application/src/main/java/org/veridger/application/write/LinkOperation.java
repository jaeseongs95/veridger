// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.history.Snapshot;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.workrule.WorkRuleHeadCache.HeadSnapshot;
import org.veridger.application.write.WriteResult.LinkResult;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.domain.model.IssueRuleLink;
import org.veridger.domain.workrule.WorkRuleId;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CodeCatalog;
import org.veridger.domain.model.IssueRelation;
import org.veridger.domain.model.IssueSpecLink;
import org.veridger.domain.model.IssueTaskLink;
import org.veridger.domain.model.Link;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.model.SpecTaskLink;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.MilestoneIds;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.TestCaseId;

/**
 * Links or unlinks issues, specifications, tasks, and issue-to-issue relations.
 * Adding an existing link or removing an absent one fails with {@code NOTHING_CHANGES}; unlinking records the removed
 * row in {@code before_data}.
 */
@Component
public class LinkOperation extends WriteOperation<LinkCommand, LinkResult> {

    private final CommonCodeRepository codes;
    private final WorkRuleReadRepository workRules;
    private final WorkRuleAckGate ackGate;
    private final TestCaseRepository testCases;
    private final ItemLinks itemLinks;
    private final TestCaseLinks caseLinks;

    LinkOperation(WriteTools tools, CommonCodeRepository codes, WorkRuleReadRepository workRules, WorkRuleAckGate ackGate,
            TestCaseRepository testCases, ItemLinks itemLinks, TestCaseLinks caseLinks) {
        super(tools, ReceiptOperation.LINK, LinkResult.class);
        this.codes = codes;
        this.workRules = workRules;
        this.ackGate = ackGate;
        this.testCases = testCases;
        this.itemLinks = itemLinks;
        this.caseLinks = caseLinks;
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
    protected Resolution resolve(LinkCommand c) {
        return switch (knownKind(c.kind())) {
            case ISSUE_TASK -> rows().issueTarget(IssueId.of(c.a()), Scope.ISSUE_UPDATE)
                    .and(rows().taskTarget(TaskId.of(c.b()), Scope.ISSUE_UPDATE));
            case ISSUE_SPEC -> rows().issueTarget(IssueId.of(c.a()), Scope.SPEC_UPDATE)
                    .and(rows().specTarget(SpecId.of(c.b()), Scope.SPEC_UPDATE));
            case SPEC_TASK -> rows().specTarget(SpecId.of(c.a()), Scope.SPEC_UPDATE)
                    .and(rows().taskTarget(TaskId.of(c.b()), Scope.SPEC_UPDATE));
            case RELATION -> rows().issueTarget(IssueId.of(c.a()), Scope.ISSUE_UPDATE)
                    .and(rows().issueTarget(IssueId.of(c.b()), Scope.ISSUE_UPDATE));
            case ISSUE_RULE -> {
                WorkRuleId.of(c.b());
                yield rows().issueTarget(IssueId.of(c.a()), Scope.ISSUE_UPDATE);
            }
            case TEST_CASE_MILESTONE -> {
                MilestoneIds.required("b", c.b());
                yield caseTarget(TestCaseId.of(c.a()));
            }
            case TEST_CASE_SPEC -> caseTarget(TestCaseId.of(c.a())).and(rows().specTarget(SpecId.of(c.b()), Scope.SPEC_UPDATE));
        };
    }

    private Resolution caseTarget(TestCaseId id) {
        return testCases.findCase(id.value())
                .map(kase -> Resolution.found(ProjectId.of(kase.projectId()), "test_case", id.value(), Scope.TEST_SYNC))
                .orElseGet(() -> Resolution.failed(Rows.notFound("test_case", id.value())));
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
            return executeTestCaseMilestone(ctx, TestCaseId.of(a), MilestoneIds.required("b", b), remove);
        }
        if (kind == LinkKind.TEST_CASE_SPEC) {
            return executeTestCaseSpec(ctx, TestCaseId.of(a), SpecId.of(b), remove);
        }
        AuthorId author = ctx.author();
        // Canonical entity pin order: spec -> task (issues cannot move projects), then session_grant asc.
        PreparedLink prepared = switch (kind) {
            case ISSUE_TASK -> {
                IssueId issue = IssueId.of(a);
                TaskId task = TaskId.of(b);
                ctx.requirePinnedIssue(issue);
                ProjectId issueProject = rows().issue(issue).projectId();
                ProjectId taskProject = ctx.pinTask(rows(), task);
                authorize(ctx, List.of(new Target(issueProject, Scope.ISSUE_UPDATE),
                        new Target(taskProject, Scope.ISSUE_UPDATE)));
                yield new PreparedLink(new IssueTaskLink(issue, task, author), issueProject);
            }
            case ISSUE_SPEC -> {
                IssueId issue = IssueId.of(a);
                SpecId spec = SpecId.of(b);
                ctx.requirePinnedIssue(issue);
                ProjectId issueProject = rows().issue(issue).projectId();
                ProjectId specProject = ctx.pinSpec(rows(), spec);
                authorize(ctx, List.of(new Target(issueProject, Scope.SPEC_UPDATE),
                        new Target(specProject, Scope.SPEC_UPDATE)));
                yield new PreparedLink(new IssueSpecLink(issue, spec, author), issueProject);
            }
            case SPEC_TASK -> {
                SpecId spec = SpecId.of(a);
                TaskId task = TaskId.of(b);
                ProjectId specProject = ctx.pinSpec(rows(), spec);
                ProjectId taskProject = ctx.pinTask(rows(), task);
                authorize(ctx, List.of(new Target(specProject, Scope.SPEC_UPDATE),
                        new Target(taskProject, Scope.SPEC_UPDATE)));
                yield new PreparedLink(new SpecTaskLink(spec, task, author), specProject);
            }
            case RELATION -> {
                IssueId first = IssueId.of(a);
                IssueId second = IssueId.of(b);
                ctx.requirePinnedIssue(first);
                ctx.requirePinnedIssue(second);
                ProjectId firstProject = rows().issue(first).projectId();
                ProjectId secondProject = rows().issue(second).projectId();
                authorize(ctx, List.of(new Target(firstProject, Scope.ISSUE_UPDATE),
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
                ProjectId issueProject = rows().issue(issue).projectId();
                authorize(ctx, List.of(new Target(issueProject, Scope.ISSUE_UPDATE)));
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
                Snapshot stored = itemLinks.stored(ctx, link).orElseThrow(
                        () -> new TransitionException(TransitionCode.NOTHING_CHANGES, List.of()));
                if (!itemLinks.remove(link)) {
                    throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
                }
                entry = entry.withBefore(stored);
            } else if (!itemLinks.add(link)) {
                throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
            }
        } catch (DuplicateKeyException e) {
            throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of(), e);
        }
        long historyId = append(ctx, entry);
        return new LinkResult(WriteStatus.COMMITTED, link.historyEntity().token(), historyKey, remove,
                historyId, author.value(), ctx.login());
    }

    private LinkResult executeTestCaseMilestone(WriteContext ctx, TestCaseId caseId, String milestoneId, boolean remove) {
        ProjectId project = projectOfCase(caseId);
        ctx.pinProject(rows(), project);
        if (!ctx.session().console()) {
            authorize(ctx, List.of(new Target(project, Scope.TEST_SYNC)));
        }
        return caseLinks.changeMilestone(ctx, project, caseId.value(), milestoneId, remove);
    }

    private LinkResult executeTestCaseSpec(WriteContext ctx, TestCaseId caseId, SpecId spec, boolean remove) {
        ProjectId project = projectOfCase(caseId);
        ctx.pinProject(rows(), project);
        ProjectId specProject = ctx.pinSpec(rows(), spec);
        if (!ctx.session().console()) {
            authorize(ctx, List.of(new Target(project, Scope.TEST_SYNC), new Target(specProject, Scope.SPEC_UPDATE)));
        }
        return caseLinks.changeSpec(ctx, project, caseId.value(), spec, specProject, remove);
    }

    private ProjectId projectOfCase(TestCaseId id) {
        return testCases.findCase(id.value()).map(kase -> ProjectId.of(kase.projectId()))
                .orElseThrow(() -> Rows.notFound("test_case", id.value()));
    }

    /** Runs a link/unlink from the authenticated owner console, recording console evidence in history. */
    void runAsConsole(org.veridger.domain.value.OwnerIdentity owner, LinkCommand command) {
        ScopedValue.where(TestCaseLinks.CONSOLE_EVIDENCE, ConsoleTransitionService.EVIDENCE_PREFIX + owner.value())
                .run(() -> runAsConsole(command));
    }
}
