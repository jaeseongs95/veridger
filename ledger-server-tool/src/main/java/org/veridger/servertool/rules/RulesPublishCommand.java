// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.rules;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.application.workrule.WorkRuleModels.AffectedProjectRev;
import org.veridger.application.workrule.WorkRuleModels.ProjectLimitStatus;
import org.veridger.application.workrule.WorkRuleModels.PublishPreview;
import org.veridger.application.workrule.WorkRuleModels.PublishResult;
import org.veridger.application.workrule.WorkRulePublishService;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.Command;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/**
 * {@code rules-publish --set=<code> --reason=<reason> [--dry-run] [--confirm=<code>]}: publishes the current staged
 * drafts of a work-rule set as the local server owner ({@code delegated=0}, no {@code draft_rev} optimistic precondition).
 * Publishing a global ({@code all_projects}) set requires {@code --confirm=<code>} matching the set code exactly.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class RulesPublishCommand implements Command {

    static final String SET = "set";
    static final String REASON = "reason";
    static final String DRY_RUN = "dry-run";
    static final String CONFIRM = "confirm";

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<WorkRulePublishService> workRulePublish;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.RULES_PUBLISH;
    }

    @Override
    public Set<String> options() {
        return Set.of(SET, REASON, DRY_RUN, CONFIRM);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments, CommandCall call) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String setCode = CliOptions.required(arguments, SET);
        boolean dryRun = CliOptions.flag(arguments, DRY_RUN);
        String reason = dryRun ? CliOptions.valueOrNull(arguments, REASON) : CliOptions.required(arguments, REASON);
        String confirm = CliOptions.valueOrNull(arguments, CONFIRM);

        CliLedger target = DatabaseBeans.require(ledger);
        if (dryRun) {
            PublishPreview preview = target.call(() -> DatabaseBeans.require(workRulePublish).previewPublish(setCode));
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

        PublishResult published = target.call(() -> DatabaseBeans.require(workRulePublish).publishAsOwner(setCode, reason, null,
                target.actor(), () -> requireConfirmed(setCode, confirm)));
        output.info(messages.get("rules-publish.published", published.setCode(), Long.toString(published.setRevNo()),
                published.setSha256(), Integer.toString(published.newVersions().size())));
        for (AffectedProjectRev affected : published.affectedProjects()) {
            output.info(messages.get("rules-publish.affected", affected.projectId(),
                    Long.toString(affected.rulesRev()),
                    affected.rulesSha256()));
        }
    }

    /** What the publication of a set of every project asks for; the service asks when the locked set is one. */
    private static void requireConfirmed(String setCode, @Nullable String confirm) {
        if (!Objects.equals(confirm, setCode)) {
            throw new UsageException(ServerErrorCode.RULES_CONFIRM_REQUIRED, setCode);
        }
    }
}
