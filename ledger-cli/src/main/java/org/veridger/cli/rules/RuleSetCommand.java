// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.rules;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.application.workrule.WorkRuleModels.AffectedProjectRev;
import org.veridger.application.workrule.WorkRuleModels.RuleSetView;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.database.CliLedger;
import org.veridger.cli.database.DatabaseBeans;

/**
 * {@code rule-set list|add|rename|retire|link|unlink|all-projects}: manages shared work-rule sets, project links,
 * and global {@code all_projects} status (requiring {@code --confirm=<code>} for {@code all-projects}).
 */
@Component
public class RuleSetCommand implements Command {

    static final String NAME = "name";
    static final String PROJECT = "project";
    static final String ORDER = "order";
    static final String ON = "on";
    static final String OFF = "off";
    static final String CONFIRM = "confirm";
    static final String REASON = "reason";

    /** The actions of the command, each with its word on the command line. */
    enum Action {
        LIST("list"), ADD("add"), RENAME("rename"), RETIRE("retire"), LINK("link"), UNLINK("unlink"),
        ALL_PROJECTS("all-projects");

        private final String word;

        Action(String word) {
            this.word = word;
        }

        /** The action a word names; a word that names none is INVALID_OPTION_VALUE. */
        static Action of(String word) {
            return Arrays.stream(values()).filter(action -> Objects.equals(action.word, word)).findFirst()
                    .orElseThrow(() -> new UsageException(ErrorCode.INVALID_OPTION_VALUE));
        }
    }

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    RuleSetCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.RULE_SET;
    }

    @Override
    public Set<String> options() {
        return Set.of(NAME, PROJECT, ORDER, ON, OFF, CONFIRM, REASON);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        switch (Action.of(operands.getFirst())) {
            case LIST -> {
                if (operands.size() > 1) {
                    throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
                }
                runList(DatabaseBeans.require(ledger));
            }
            case ADD -> {
                String code = requireCodeOperand(operands);
                String name = CliOptions.required(arguments, NAME);
                runAdd(DatabaseBeans.require(ledger), code, name);
            }
            case RENAME -> {
                String code = requireCodeOperand(operands);
                String name = CliOptions.required(arguments, NAME);
                runRename(DatabaseBeans.require(ledger), code, name);
            }
            case RETIRE -> {
                String code = requireCodeOperand(operands);
                runRetire(DatabaseBeans.require(ledger), code);
            }
            case LINK -> {
                String code = requireCodeOperand(operands);
                String projectId = CliOptions.required(arguments, PROJECT);
                Integer order = CliOptions.integerOrNull(arguments, ORDER);
                runLink(DatabaseBeans.require(ledger), code, projectId, order);
            }
            case UNLINK -> {
                String code = requireCodeOperand(operands);
                String projectId = CliOptions.required(arguments, PROJECT);
                runUnlink(DatabaseBeans.require(ledger), code, projectId);
            }
            case ALL_PROJECTS -> {
                String code = requireCodeOperand(operands);
                boolean on = CliOptions.flag(arguments, ON);
                boolean off = CliOptions.flag(arguments, OFF);
                if (on == off) {
                    throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
                }
                String confirm = CliOptions.valueOrNull(arguments, CONFIRM);
                if (!Objects.equals(confirm, code)) {
                    throw new UsageException(ErrorCode.RULES_CONFIRM_REQUIRED, code);
                }
                String reason = CliOptions.valueOrNull(arguments, REASON);
                runAllProjects(DatabaseBeans.require(ledger), code, on, reason);
            }
        }
    }

    private void runList(CliLedger target) {
        List<RuleSetView> sets = target.call(() -> target.workRuleRead().listSharedSets());
        if (sets.isEmpty()) {
            output.info(messages.get("rule-set.list-empty"));
            return;
        }
        for (RuleSetView set : sets) {
            output.info(messages.get("rule-set.list-line", set.setCode(), set.state().name(),
                    set.allProjects() ? "all-projects" : "linked:" + set.linkedProjectCount(),
                    set.latestRevNo() == null ? "0" : Long.toString(set.latestRevNo()),
                    Long.toString(set.draftRev()), set.name()));
        }
    }

    private void runAdd(CliLedger target, String code, String name) {
        RuleSetView added = target.call(() -> target.workRuleSets().addSharedSet(code, name, target.actor()));
        output.info(messages.get("rule-set.added", added.setCode(), added.name()));
    }

    private void runRename(CliLedger target, String code, String name) {
        RuleSetView updated = target.call(() -> target.workRuleSets().renameSharedSet(code, name, target.actor()));
        output.info(messages.get("rule-set.renamed", updated.setCode(), updated.name()));
    }

    private void runRetire(CliLedger target, String code) {
        RuleSetView retired = target.call(() -> target.workRuleSets().retireSharedSet(code, target.actor()));
        output.info(messages.get("rule-set.retired", retired.setCode()));
    }

    private void runLink(CliLedger target, String code, String projectId, @Nullable Integer order) {
        Optional<AffectedProjectRev> affected = target.call(
                () -> target.workRuleSets().linkSharedSet(projectId, code, order, target.actor()));
        output.info(messages.get("rule-set.linked", code, projectId,
                affected.map(a -> Long.toString(a.rulesRev())).orElse("-")));
    }

    private void runUnlink(CliLedger target, String code, String projectId) {
        Optional<AffectedProjectRev> affected = target.call(
                () -> target.workRuleSets().unlinkSharedSet(projectId, code, target.actor()));
        output.info(messages.get("rule-set.unlinked", code, projectId,
                affected.map(a -> Long.toString(a.rulesRev())).orElse("-")));
    }

    private void runAllProjects(CliLedger target, String code, boolean on, @Nullable String reason) {
        List<AffectedProjectRev> affected = target.call(
                () -> target.workRuleSets().setAllProjects(code, on, reason, target.actor()));
        output.info(messages.get("rule-set.all-projects", code, on ? "ON" : "OFF",
                Integer.toString(affected.size())));
    }

    private static String requireCodeOperand(List<String> operands) {
        if (operands.size() < 2) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 2) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        return operands.get(1);
    }
}
