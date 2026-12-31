// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.project;

import java.util.List;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/**
 * {@code project-attr-set <project> <name>=<value>[,<value>...] ...}: sets the values of attributes of a project as the owner.
 * Each named attribute is replaced as a whole; {@code <name>=} clears it, so its default is in effect again. The attributes that
 * are not named keep their values.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class ProjectAttrSetCommand implements LedgerCommand {

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<ProjectAttributeService> attributes;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.PROJECT_ATTR_SET;
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (operands.size() < 2) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        String project = operands.getFirst();
        var inputs = AttributeArguments.parse(operands.subList(1, operands.size()));
        CliLedger target = DatabaseBeans.require(ledger);
        boolean changed = target.call(() -> DatabaseBeans.require(attributes).set(project, inputs, null, target.actor()));
        output.info(messages.get(changed ? "project-attr-set.set" : "project-attr-set.unchanged", project));
    }
}
