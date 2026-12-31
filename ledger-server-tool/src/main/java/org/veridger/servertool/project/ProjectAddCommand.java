// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.project;

import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.domain.model.Project;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/**
 * {@code project-add <id> <code> <title>}: adds a project through {@code ProjectService}, the service the admin web uses; the
 * row is stamped {@code user:owner} and the owner's audit trail records {@code cli:<process user>}. The ledger validates the
 * id, the code and the title and refuses a duplicate.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class ProjectAddCommand implements LedgerCommand {

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<ProjectService> projects;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.PROJECT_ADD;
    }

    static final String ATTR = "attr";

    @Override
    public Set<String> options() {
        return Set.of(ATTR);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (operands.size() < 3) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 3) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        CliLedger target = DatabaseBeans.require(ledger);
        Project added = target.call(() -> DatabaseBeans.require(projects)
                .add(new ProjectCommand(operands.getFirst(), operands.get(1), operands.get(2), null,
                        AttributeArguments.parse(CliOptions.values(context, ATTR))), target.actor()));
        output.info(messages.get("project-add.added", added.id().value(), added.code().value(), added.title()));
    }
}
