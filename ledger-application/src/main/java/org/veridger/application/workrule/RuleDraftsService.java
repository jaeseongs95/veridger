// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.ProjectLimitStatus;
import org.veridger.application.workrule.WorkRuleModels.ProposalView;
import org.veridger.application.workrule.WorkRuleModels.RuleDraftsView;
import org.veridger.application.workrule.WorkRulePlanner.PublishPlan;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.DraftRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRow;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleText;

/**
 * Signed read service for {@code ledger_rule_drafts}. Requires caller proof ({@code _hostAttestation} or OAuth) and
 * a live {@link Scope#RULE_PUBLISH} grant on {@code project_id}, takes no {@code operationKey}, writes no receipt or
 * history, is exempt from ACK gating, reads {@code draft_rev} BEFORE {@code work_rule_draft}, and tags the response
 * {@code untrusted_content = true}.
 */
@Service
@Transactional(readOnly = true)
public class RuleDraftsService {

    private final WriteGate gate;
    private final ProjectRepository projects;
    private final WorkRuleReadRepository read;
    private final WorkRulePlanner planner;
    private final WorkRuleReadService readService;

    public RuleDraftsService(WriteGate gate, ProjectRepository projects, WorkRuleReadRepository read,
            WorkRulePlanner planner, WorkRuleReadService readService) {
        this.gate = gate;
        this.projects = projects;
        this.read = read;
        this.planner = planner;
        this.readService = readService;
    }

    public RuleDraftsView drafts(String actor, String rawProjectId) {
        AuthorId author = gate.verifyAuthor(actor, "");
        ProjectId projectId = ProjectId.of(rawProjectId);
        gate.requireLive(author, new Target(projectId, Scope.RULE_PUBLISH));
        if (!projects.existsById(projectId)) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", projectId.value()));
        }

        SetRow projectSet = read.findProjectSet(projectId.value())
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND,
                        List.of("work_rule_set", projectId.value())));
        List<DraftRow> draftRows = read.draftsOfSet(projectSet.setCode());
        PublishPlan plan = planner.planPublish(projectSet, draftRows, false);
        int projectBytes = plan.limitStatuses().stream()
                .findFirst()
                .map(ProjectLimitStatus::canonicalBytes)
                .orElse(0);
        List<DraftItemView> items = draftRows.stream().map(WorkRulePlanner::toDraftView).toList();
        List<ProposalView> pending = readService.proposalsOfSet(projectSet.setCode(), WorkRuleProposalState.PENDING);

        return new RuleDraftsView(projectId.value(), projectSet.setCode(), projectSet.draftRev(), items, plan.diff(),
                plan.activeRules().size(), WorkRuleText.MAX_ACTIVE_RULES_PER_SET, projectBytes,
                WorkRuleText.MAX_CANONICAL_BYTES, pending, true);
    }
}
