// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.database.repository.TestCaseDemandRepository;
import org.veridger.database.repository.TestItemRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.ProjectId;

/** The test links of a specification or a task that moves to another project, which end where it leaves. */
@Component
@RequiredArgsConstructor
class MovedRecordLinks {

    private final WriteTools tools;
    private final TestMilestones milestones;
    private final TestScopeRepository scopes;
    private final TestScopes scoping;
    private final TestCaseDemandRepository demands;
    private final TestItemRepository items;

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
                    .with("link", TestLinkOperation.describe(link), null);
            HistoryWriter.Entry entry = HistoryWriter.Entry.of(HistoryEntity.TEST_SCOPE, owner.id(), HistoryOp.EDIT, changes)
                    .withOwner(owner.id()).withProject(project);
            tools.append(ctx, milestone == null ? entry : entry.ofMilestone(milestone.id()));
        }
    }
}
