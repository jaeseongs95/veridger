// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import java.util.List;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.ProposalView;
import org.veridger.application.workrule.WorkRuleModels.RuleDraftsView;
import org.veridger.application.workrule.WorkRulePlanner.ProjectComposition;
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

/**
 * Signed read service for {@code ledger_rule_drafts}. Requires caller proof ({@code _hostAttestation} or OAuth) and
 * a live {@link Scope#RULE_PUBLISH} grant on {@code project_id}, or {@link Scope#RULE_PROPOSE} for the proposals of the session
 * itself, takes no {@code operationKey}, writes no receipt or
 * history, is exempt from ACK gating, reads {@code draft_rev} BEFORE {@code work_rule_draft}, and tags the response
 * {@code untrusted_content = true}.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class RuleDraftsService {

    private final WriteGate gate;
    private final ProjectRepository projects;
    private final WorkRuleReadRepository read;
    private final WorkRulePlanner planner;
    private final WorkRuleReadService readService;

    public RuleDraftsView drafts(@Nullable String actor, String rawProjectId) {
        AuthorId author = gate.verifyAuthor(actor, "");
        ProjectId projectId = ProjectId.of(rawProjectId);
        if (!gate.isLive(author, new Target(projectId, Scope.RULE_PROPOSE))) {
            gate.requireLive(author, new Target(projectId, Scope.RULE_PUBLISH));
        }
        if (!projects.existsById(projectId)) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", projectId.value()));
        }

        SetRow projectSet = read.findProjectSet(projectId.value())
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND,
                        List.of("work_rule_set", projectId.value())));
        List<ProposalView> own = readService.proposalsOfProject(projectId.value(), null).stream()
                .filter(proposal -> Objects.equals(proposal.proposedBy(), author.value())).toList();
        if (!gate.isLive(author, new Target(projectId, Scope.RULE_PUBLISH))) {
            return new RuleDraftsView(projectId.value(), projectSet.setCode(), null, null, null, null, null, null, own, true);
        }
        List<DraftRow> draftRows = read.draftsOfSet(projectSet.setCode());
        PublishPlan plan = planner.planPublish(projectSet, draftRows, false);
        int projectBytes = plan.compositions().stream()
                .findFirst()
                .map(ProjectComposition::totalCanonicalBytes)
                .orElse(0);
        List<DraftItemView> items = draftRows.stream().map(WorkRulePlanner::toDraftView).toList();
        List<ProposalView> pending = readService.proposalsOfSet(projectSet.setCode(), WorkRuleProposalState.PENDING);

        return new RuleDraftsView(projectId.value(), projectSet.setCode(), projectSet.draftRev(), items, plan.diff(),
                plan.activeRules().size(), projectBytes, pending, own, true);
    }
}
