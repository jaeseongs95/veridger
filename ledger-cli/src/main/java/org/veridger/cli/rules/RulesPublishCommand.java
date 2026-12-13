// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.rules;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.application.workrule.WorkRuleModels.AffectedProjectRev;
import org.veridger.application.workrule.WorkRuleModels.ProjectLimitStatus;
import org.veridger.application.workrule.WorkRuleModels.PublishPreview;
import org.veridger.application.workrule.WorkRuleModels.PublishResult;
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
 * {@code rules-publish --set=<code> --reason=<reason> [--dry-run] [--confirm=<code>]}: publishes the current staged
 * drafts of a work-rule set as the local server owner ({@code delegated=0}, no {@code draft_rev} optimistic precondition).
 * Publishing a global ({@code all_projects}) set requires {@code --confirm=<code>} matching the set code exactly.
 */
@Component
public class RulesPublishCommand implements Command {

    static final String SET = "set";
    static final String REASON = "reason";
    static final String DRY_RUN = "dry-run";
    static final String CONFIRM = "confirm";

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    RulesPublishCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.RULES_PUBLISH;
    }

    @Override
    public Set<String> options() {
        return Set.of(SET, REASON, DRY_RUN, CONFIRM);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String setCode = CliOptions.required(arguments, SET);
        boolean dryRun = CliOptions.flag(arguments, DRY_RUN);
        String reason = dryRun ? CliOptions.valueOrNull(arguments, REASON) : CliOptions.required(arguments, REASON);
        String confirm = CliOptions.valueOrNull(arguments, CONFIRM);

        CliLedger target = DatabaseBeans.require(ledger);
        if (dryRun) {
            PublishPreview preview = target.call(() -> target.workRulePublish().previewPublish(setCode));
            output.info(messages.get("rules-publish.dry-run", preview.setCode(),
                    Integer.toString(preview.diff().added().size()),
                    Integer.toString(preview.diff().changed().size()),
                    Integer.toString(preview.diff().retired().size()),
                    Integer.toString(preview.activeRuleCount()),
                    Integer.toString(preview.maxActiveRules()),
                    Integer.toString(preview.maxObservedBytes()),
                    Integer.toString(preview.maxCanonicalBytes()),
                    preview.noChange() ? "NO_CHANGE" : (preview.limitExceeded() ? "LIMIT_EXCEEDED" : "READY")));
            for (ProjectLimitStatus status : preview.affectedProjects()) {
                output.info(messages.get("rules-publish.dry-run-project", status.projectId(),
                        Integer.toString(status.totalRules()), Integer.toString(status.canonicalBytes()),
                        Boolean.toString(status.exceeded())));
            }
            return;
        }

        RuleSetView set = target.call(() -> target.workRuleRead().findSet(setCode));
        if (set.allProjects() && !Objects.equals(confirm, set.setCode())) {
            throw new UsageException(ErrorCode.RULES_CONFIRM_REQUIRED, set.setCode());
        }
        PublishResult published = target.call(
                () -> target.workRulePublish().publishAsOwner(setCode, reason, null, target.actor()));
        output.info(messages.get("rules-publish.published", published.setCode(), Long.toString(published.setRevNo()),
                published.setSha256(), Integer.toString(published.newVersions().size())));
        for (AffectedProjectRev affected : published.affectedProjects()) {
            output.info(messages.get("rules-publish.affected", affected.projectId(),
                    Long.toString(affected.rulesRev()),
                    affected.rulesSha256() == null ? "-" : affected.rulesSha256()));
        }
    }
}
