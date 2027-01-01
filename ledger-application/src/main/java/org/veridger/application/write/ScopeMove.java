// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.write.WriteResult.TestLinkResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestLinkAction;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.value.IdOrder;

/**
 * Moves the whole test scope of an issue or a task to another milestone of the record: every link reads that milestone, the
 * cases are counted again there, and every case that the scope held or a link names that it does not have there stays in sight
 * as dropped, whether it was met or not. The record may have left the milestone that it moves from.
 */
@Component
@RequiredArgsConstructor
class ScopeMove {

    private final WriteTools tools;
    private final TestMilestones milestones;
    private final MilestoneRepository milestoneRows;
    private final TestScopeRepository scopes;
    private final TestCaseRepository cases;
    private final TestScopes scoping;
    private final CaseMilestones caseMilestones;

    TestLinkResult apply(WriteContext ctx, TestLinkOperation.Subject subject, TestLinkCommand c,
            List<TestScopeRepository.Link> links, @Nullable String reason) {
        String project = subject.project().value();
        TestScopeRepository.Owner owner = subject.owner();
        if (links.isEmpty()) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("test_link", owner.id()));
        }
        String from = Objects.requireNonNull(links.getFirst().milestoneId());
        TestMilestones.Milestone to = milestones.milestone(project, c.milestoneId(), c.milestone());
        if (Objects.equals(to.id(), from)) {
            throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
        }
        List<MilestoneRepository.Stored> of = milestoneRows.milestonesForItem(project,
                HistoryEntity.valueOf(owner.entity()), owner.id());
        MilestoneRepository.Stored target = of.stream().filter(m -> Objects.equals(m.id(), to.id())).findFirst()
                .orElseThrow(() -> ValidationException.invalid("milestone_id", ValidationReason.TEST_SCOPE_MILESTONE,
                        to.name()));
        requireWork(target);
        // a milestone that still counts the record has to accept work; one that the record left does not count it any more
        of.stream().filter(m -> Objects.equals(m.id(), from)).forEach(ScopeMove::requireWork);
        Stream.of(from, to.id()).sorted().forEach(id -> caseMilestones.hold(project, id));

        Set<String> before = scopes.members(owner);
        Set<String> held = new LinkedHashSet<>(before);
        links.stream().filter(l -> l.kind() == TestPatternKind.CASE && l.mode() == TestSelectorMode.INCLUDE)
                .forEach(l -> held.add(l.pattern()));
        List<TestCaseRepository.ScopeCandidate> enabled = cases.scopeCandidatesOfMilestone(project, to.id());
        Set<String> selected = scoping.select(project, TestScopes.rules(links), enabled);
        Set<String> there = enabled.stream().map(TestCaseRepository.ScopeCandidate::id).collect(Collectors.toSet());
        // a case that the milestone has and the scope does not is one that an EXCLUDE takes out, as before the move
        List<String> gone = held.stream().filter(id -> !there.contains(id)).sorted(IdOrder.BY_NUMBER).toList();
        Set<String> retiredCases = gone.isEmpty() ? Set.of() : cases.states(project, gone).entrySet().stream()
                .filter(found -> found.getValue() == TestCaseState.RETIRED).map(Map.Entry::getKey).collect(Collectors.toSet());
        List<String> retired = gone.stream().filter(retiredCases::contains).toList();
        List<String> dropped = gone.stream().filter(id -> !retiredCases.contains(id)).toList();
        int left = (int) before.stream().filter(id -> !selected.contains(id)).count();

        scopes.moveLinks(project, owner, to.id());
        scoping.moveMembers(owner, project, to.id(), selected);
        String fromName = milestoneRows.findById(project, from).map(MilestoneRepository.Stored::name).orElse(from);
        ChangeSet changes = ChangeSet.empty()
                .with("milestone", fromName, to.name())
                .with("links", null, Integer.toString(links.size()))
                .with("members", Integer.toString(before.size()), Integer.toString(selected.size()))
                .withIfChanged("dropped_case", null, dropped.isEmpty() ? null : String.join(", ", dropped))
                .withIfChanged("retired_cases", null, retired.isEmpty() ? null : String.join(", ", retired))
                .with("reason", null, reason);
        long historyId = tools.append(ctx, HistoryWriter.Entry.of(HistoryEntity.TEST_SCOPE, owner.id(),
                HistoryOp.EDIT, changes).withOwner(owner.id()).withProject(project).movingBetween(from, to.id()));
        // as for a link change, nothing is kept for a reviewer of work that is verified already
        if (!gone.isEmpty() && !scoping.openOwners(List.of(owner)).isEmpty()) {
            scoping.recordDropped(ctx, new TestScopes.Owed(project, to.id(), Map.of(owner, gone)), historyId);
        }
        return new TestLinkResult(WriteStatus.COMMITTED, project, subject.kind().token(), owner.id(), to.id(),
                TestLinkAction.MOVE.token(), null, selected.size(), left, from, links.size(), dropped, retired, historyId,
                ctx.author().value(), ctx.login());
    }

    private static void requireWork(MilestoneRepository.Stored milestone) {
        if (!milestone.status().acceptsWork()) {
            throw new TransitionException(TransitionCode.MILESTONE_NOT_ACTIVE,
                    List.of(milestone.name(), milestone.status().name()));
        }
    }
}
