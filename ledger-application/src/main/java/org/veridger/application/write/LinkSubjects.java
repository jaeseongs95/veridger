// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.Resolution;
import org.veridger.application.tests.RecordItems;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.workrule.WorkRuleHeadCache.HeadSnapshot;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.PurposeRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/** The record that a change of test links is about, read from the table of its kind. */
@Component
@RequiredArgsConstructor
class LinkSubjects {

    private final WriteTools tools;
    private final IssueCaseRepository issueCases;
    private final AdrRepository adrs;
    private final WorkRuleReadRepository workRules;
    private final WorkRuleAckGate ackGate;
    private final PurposeRepository purposes;
    private final RecordItems recordItems;

    /**
     * The record of the change as it is now: it must be of the project of the command, and a work rule must be in effect in it. A
     * specification or a task is read with its items.
     */
    TestLinkOperation.Subject of(WriteContext ctx, ProjectId project, TestScopeRepository.Owner owner,
            TestLinkOperation.OwnerKind kind) {
        String id = owner.id();
        List<RecordItems.Item> items = List.of();
        Long ruleVerNo = null;
        ProjectId of = switch (kind) {
            case ISSUE -> tools.rows().issue(IssueId.of(id)).projectId();
            case TASK -> {
                Task task = tools.rows().task(TaskId.of(id));
                items = recordItems.of(task.successCondition());
                yield task.projectId();
            }
            case SPEC -> {
                Spec spec = tools.rows().spec(SpecId.of(id));
                items = recordItems.of(spec.acceptanceCriteria());
                yield spec.projectId();
            }
            case ISSUE_CASE -> tools.rows().issue(issueCases.findById(Long.valueOf(id))
                    .orElseThrow(() -> Rows.notFound(TestLinkOperation.OwnerKind.ISSUE_CASE.token(), id)).issueId()).projectId();
            case ADR -> adrs.findById(AdrId.of(id))
                    .orElseThrow(() -> Rows.notFound(TestLinkOperation.OwnerKind.ADR.token(), id)).projectId();
            case RULE -> {
                ruleVerNo = ruleVersion(ctx, project, id);
                yield project;
            }
            case PURPOSE -> ProjectId.of(purposes.find(id)
                    .orElseThrow(() -> Rows.notFound(TestLinkOperation.OwnerKind.PURPOSE.token(), id)).projectId());
        };
        if (!Objects.equals(project, of)) {
            throw tools.gate().elsewhere(ctx.session(), new Resolution.Found(of, kind.entity().token(), id),
                    ValidationException.invalid("id", ValidationReason.TARGET_IN_OTHER_PROJECT, project.value()));
        }
        return new TestLinkOperation.Subject(project, owner, kind, items, ruleVerNo);
    }

    /** The version of the work rule that is in effect in the project; a rule that is not is refused. */
    private long ruleVersion(WriteContext ctx, ProjectId project, String ruleId) {
        HeadSnapshot head = ctx.workRuleHead(project, ackGate::loadHead);
        return (head.revNo() > 0 ? workRules.rulesOfProjectRev(project.value(), head.revNo()) : List.<RuleVerRow>of()).stream()
                .filter(rule -> Objects.equals(rule.ruleId(), ruleId)).map(RuleVerRow::verNo).findFirst()
                .orElseThrow(() -> ValidationException.invalid("id", ValidationReason.WORK_RULE_NOT_APPLICABLE, ruleId));
    }
}
