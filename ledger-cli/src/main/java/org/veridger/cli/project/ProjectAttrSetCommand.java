// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.project;

import java.util.List;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.database.CliLedger;
import org.veridger.cli.database.DatabaseBeans;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;

/**
 * {@code project-attr-set <project> <name>=<value>[,<value>...] ...}: sets the values of attributes of a project as the owner.
 * Each named attribute is replaced as a whole; {@code <name>=} clears it, so its default is in effect again. The attributes that
 * are not named keep their values.
 */
@Component
public class ProjectAttrSetCommand implements Command {

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    ProjectAttrSetCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.PROJECT_ATTR_SET;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (operands.size() < 2) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        String project = operands.getFirst();
        var inputs = AttributeArguments.parse(operands.subList(1, operands.size()));
        CliLedger target = DatabaseBeans.require(ledger);
        boolean changed = target.call(() -> target.attributes().set(project, inputs, null, target.actor()));
        output.info(messages.get(changed ? "project-attr-set.set" : "project-attr-set.unchanged", project));
    }
}
