// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.write.WriteResult.RuleDecideResult;
import org.veridger.application.write.WriteResult.RuleProposeResult;
import org.veridger.application.write.WriteResult.RulesAckResult;
import org.veridger.application.write.WriteResult.RulesPublishResult;
import org.veridger.domain.rule.Channel;

/**
 * Single-call transactional service facade for MCP work-rule write tools ({@code ledger_rule_propose},
 * {@code ledger_rules_ack}, {@code ledger_rule_decide}, {@code ledger_rules_publish}).
 * {@code decide} and {@code publish} run on {@link Channel#REVIEWER} ({@code ledger_reviewer}).
 */
@Service
@Transactional
public class WorkRuleWriteService {

    private final RuleProposeOperation proposeOp;
    private final RulesAckOperation ackOp;
    private final RuleDecideOperation decideOp;
    private final RulesPublishOperation publishOp;

    public WorkRuleWriteService(RuleProposeOperation proposeOp, RulesAckOperation ackOp,
            RuleDecideOperation decideOp, RulesPublishOperation publishOp) {
        this.proposeOp = proposeOp;
        this.ackOp = ackOp;
        this.decideOp = decideOp;
        this.publishOp = publishOp;
    }

    public RuleProposeResult propose(@Nullable String actor, RuleProposeCommand command) {
        return proposeOp.run(actor, Channel.AUTHOR, command);
    }

    public RulesAckResult ack(@Nullable String actor, RulesAckCommand command) {
        return ackOp.run(actor, Channel.AUTHOR, command);
    }

    public RuleDecideResult decide(@Nullable String actor, RuleDecideCommand command) {
        return decideOp.run(actor, Channel.REVIEWER, command);
    }

    public RulesPublishResult publish(@Nullable String actor, RulesPublishCommand command) {
        return publishOp.run(actor, Channel.REVIEWER, command);
    }
}
