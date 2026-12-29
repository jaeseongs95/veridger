// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import java.util.List;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.PublishResult;
import org.veridger.database.repository.WorkRuleMutationRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.DraftRow;
import org.veridger.database.repository.WorkRuleReadRepository.ProposalRow;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.VisibleText;
import org.veridger.domain.workrule.WorkRuleDraftAction;

/**
 * Puts one rule into effect in one step of the owner: a rule that the owner writes, changes or retires, and a proposal that the
 * owner approves. Staging and publication are one transaction, and the drafts that wait in the set stay as they are.
 *
 * <p>Lock order: {@code work_rule_lock -> work_rule_set -> project_rules_head}, as for every publication.
 */
@Service
@Transactional
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class WorkRuleApplyService {

    private static final String WRITTEN = "The owner wrote this rule";
    private static final String RETIRED = "The owner retired this rule";

    private final WorkRuleReadRepository read;
    private final WorkRuleMutationRepository mut;
    private final WorkRuleDraftService drafts;
    private final WorkRulePublishService publish;

    /** A rule that took effect, with the revision of its set and the projects that follow it. */
    public record AppliedRule(String ruleId, PublishResult published) {
    }

    /**
     * Writes, changes or retires one rule and publishes it.
     *
     * @param rawReason           what the history keeps; a text of its own when it is blank
     * @param requireGlobalReauth asked as the last check when the set belongs to every project
     */
    public AppliedRule applyRule(String setCode, DraftInput input, long expectedDraftRev, @Nullable String rawReason,
            OwnerIdentity actor, Runnable requireGlobalReauth) {
        mut.lockSentinel();
        String reason = reasonOr(rawReason, input.action() == WorkRuleDraftAction.RETIRE ? RETIRED : WRITTEN);
        // a new rule, or one that is a draft still, is stored and published; a published rule keeps the draft that waits for it
        if (input.action() == WorkRuleDraftAction.ADD) {
            String ruleId = drafts.saveDraftAsOwner(setCode, input, expectedDraftRev, actor).ruleId();
            return new AppliedRule(ruleId, publish.publishRuleAsOwner(setCode, ruleId, reason, actor, requireGlobalReauth));
        }
        DraftRow change = drafts.unstoredDraftAsOwner(setCode, input, expectedDraftRev, actor);
        return new AppliedRule(change.ruleId(), publish.publishUnstoredAsOwner(change, reason, actor, requireGlobalReauth));
    }

    /**
     * Approves a pending proposal and publishes it.
     *
     * @param rawReason why the owner approves it; the reason of the proposal when it is blank
     */
    public AppliedRule applyProposal(String setCode, String proposalId, @Nullable String rawReason, long expectedVersion,
            long expectedDraftRev, OwnerIdentity actor, Runnable requireGlobalReauth) {
        mut.lockSentinel();
        String reason = reasonOr(rawReason, read.findProposal(proposalId).map(ProposalRow::reason).orElseThrow(
                () -> new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_proposal", proposalId))));
        drafts.decideProposalAsOwner(setCode, proposalId, true, reason, expectedVersion, expectedDraftRev, actor);
        String ruleId = read.draftsOfSet(setCode).stream()
                .filter(draft -> Objects.equals(draft.originProposalId(), proposalId))
                .map(DraftRow::ruleId).findFirst().orElseThrow();
        return new AppliedRule(ruleId, publish.publishRuleAsOwner(setCode, ruleId, reason, actor, requireGlobalReauth));
    }

    private static String reasonOr(@Nullable String rawReason, String otherwise) {
        return rawReason == null || VisibleText.isBlank("reason", rawReason) ? otherwise : rawReason;
    }
}
