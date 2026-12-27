// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.write.WriteResult.LinkResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;

/** Puts a test case into a milestone or takes it out, and links it to a specification that it checks or unlinks it. */
@Component
@RequiredArgsConstructor
class TestCaseLinks {

    /** The evidence of a link that the owner makes at the console. */
    static final ScopedValue<String> CONSOLE_EVIDENCE = ScopedValue.newInstance();

    private final WriteTools tools;
    private final TestCaseRepository testCases;
    private final MilestoneRepository milestones;
    private final TestMilestones testMilestones;
    private final CaseMilestones caseMilestones;
    private final TestTags testTags;
    private final TestCaseSpecs testCaseSpecs;

    /** Links a case to a specification of its project that it checks, or takes the link away. The caller holds both projects. */
    LinkResult changeSpec(WriteContext ctx, ProjectId project, String caseId, SpecId spec, ProjectId specProject, boolean remove) {
        testMilestones.requireEnabled(project.value());
        long historyId;
        if (remove) {
            historyId = testCaseSpecs.unlink(ctx, project, caseId, spec, consoleEvidence(ctx));
        } else {
            testCaseSpecs.requireSameProject(ctx, project, specProject, spec, "b");
            historyId = testCaseSpecs.link(ctx, project, caseId, spec, tools.now(), consoleEvidence(ctx));
        }
        return new LinkResult(WriteStatus.COMMITTED, HistoryEntity.TEST_CASE.token(), caseId + "@" + spec.value(), remove, historyId,
                ctx.author().value(), ctx.login());
    }

    /** Links a case to a milestone of its project, or takes it out. The caller holds the project. */
    LinkResult changeMilestone(WriteContext ctx, ProjectId project, String caseId, String milestoneId, boolean remove) {
        testMilestones.requireEnabled(project.value());
        TestCaseRepository.Case kase = testCases.findCase(project.value(), caseId)
                .orElseThrow(() -> Rows.notFound("test_case", caseId));
        MilestoneRepository.Stored ms = milestones.findById(project.value(), milestoneId)
                .orElseThrow(() -> Rows.notFound("milestone", milestoneId));
        TestRunRepository.Summary held = caseMilestones.hold(project.value(), ms.id());
        boolean linked = testCases.findMilestoneLink(project.value(), kase.id(), ms.id()).isPresent();
        TestScopes.Owed owed = null;
        if (remove) {
            if (!linked) {
                throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
            }
            if (!ctx.session().console()) {
                requireAcceptsWork(ms);
            }
            owed = caseMilestones.unlink(held, kase.id());
        } else {
            requireAcceptsWork(ms);
            if (kase.state() != TestCaseState.ACTIVE) {
                throw ValidationException.invalid("a", ValidationReason.TEST_CASE_NOT_IN_MILESTONE, kase.id());
            }
            if (linked) {
                throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
            }
            caseMilestones.link(held, kase, testTags.codesOf(project.value(), kase.id()), ctx.author().value(), tools.now());
        }
        HistoryWriter.Entry entry = HistoryWriter.Entry.of(HistoryEntity.TEST_CASE, kase.id(),
                remove ? HistoryOp.UNLINK : HistoryOp.LINK,
                ChangeSet.empty().with("milestone", remove ? ms.name() : null, remove ? null : ms.name()))
                .withOwner(ms.id()).withProject(project.value()).ofMilestone(ms.id());
        entry = remove ? entry.unlinking(project.value(), HistoryEntity.TEST_CASE, kase.id(), ms.id())
                : entry.linking(project.value(), HistoryEntity.TEST_CASE, kase.id(), ms.id());
        Evidence evidence = consoleEvidence(ctx);
        long historyId = tools.append(ctx, evidence == null ? entry : entry.withEvidence(evidence));
        if (owed != null) {
            caseMilestones.recordDropped(ctx, owed, historyId);
        }
        return new LinkResult(WriteStatus.COMMITTED, HistoryEntity.TEST_CASE.token(), kase.id() + "@" + ms.id(), remove, historyId,
                ctx.author().value(), ctx.login());
    }

    private static void requireAcceptsWork(MilestoneRepository.Stored milestone) {
        if (!milestone.status().acceptsWork()) {
            throw new TransitionException(TransitionCode.MILESTONE_NOT_ACTIVE,
                    List.of(milestone.name(), milestone.status().name()));
        }
    }

    /** The evidence of a link that the owner makes at the console; none for any other caller. */
    private static @Nullable Evidence consoleEvidence(WriteContext ctx) {
        return ctx.session().console() && CONSOLE_EVIDENCE.isBound() ? Evidence.of(CONSOLE_EVIDENCE.get(), null, null) : null;
    }
}
