// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.write.WriteResult.TestLinkResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;

/**
 * A link added to or taken from the test scope of an issue or a task: the milestone that the links of the record read, the cases
 * that the scope gains and loses by it, and the history of the change.
 */
@Component
@RequiredArgsConstructor
class ScopeLinkChange {

    private final WriteTools tools;
    private final TestMilestones milestones;
    private final MilestoneRepository milestoneRows;
    private final TestScopeRepository scopes;
    private final TestScopes scoping;
    private final CaseMilestones caseMilestones;
    private final NewLinks newLinks;

    /** Adds or takes away a link of an issue or a task, and counts its test scope again. */
    TestLinkResult apply(WriteContext ctx, TestLinkOperation.Subject subject, TestLinkCommand c,
            List<TestScopeRepository.Link> current, TestLinkOperation.Change change, @Nullable String reason) {
        String project = subject.project().value();
        TestScopeRepository.Owner owner = subject.owner();
        TestMilestones.Milestone milestone = change.adds() || current.isEmpty() ? milestone(project, owner, c, current)
                : milestoneOfRules(project, c, current);
        List<TestScopeRepository.Link> after = new ArrayList<>(current);
        TestScopeRepository.Link touched;
        if (change.adds()) {
            touched = newLinks.of(ctx, subject, current, change, milestone.id());
            after.add(touched);
        } else {
            touched = TestLinkOperation.numbered(owner, current, Objects.requireNonNull(change.linkNo()));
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
                .with("link", change.adds() ? null : TestLinkOperation.describe(touched),
                        change.adds() ? TestLinkOperation.describe(touched) : null)
                .withIfChanged("item", change.adds() ? null : touched.itemText(), change.adds() ? touched.itemText() : null)
                .with("members", Integer.toString(before), Integer.toString(members))
                .with("reason", null, reason);
        long historyId = tools.append(ctx, HistoryWriter.Entry.of(HistoryEntity.TEST_SCOPE, owner.id(),
                HistoryOp.EDIT, changes).withOwner(owner.id()).withProject(project).ofMilestone(milestone.id()));
        scoping.recordDropped(ctx, owed, historyId);
        return TestLinkOperation.result(ctx, subject, milestone.id(), change, touched.linkNo(), members, lost.size(),
                historyId);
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
        if (TestLinkOperation.named(c)) {
            TestMilestones.Milestone given = milestones.milestone(project, c.milestoneId(), c.milestone());
            if (!Objects.equals(given.id(), ruleMilestone)) {
                throw ValidationException.invalid("milestone_id", ValidationReason.TEST_SCOPE_MILESTONE, given.name());
            }
        }
        return milestones.milestone(project, ruleMilestone, null);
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
        if (TestLinkOperation.named(c)) {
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
