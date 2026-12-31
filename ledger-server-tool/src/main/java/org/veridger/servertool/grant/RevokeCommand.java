// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.grant;

import java.util.List;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.GrantService;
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
 * {@code revoke <author> [<project> [<scope>]]}: revokes the live grants of an author through {@code GrantService}: all of
 * them, those of one project, or the one of a project and scope (a scope needs its project; the ledger refuses it
 * otherwise). Rows are never deleted. It prints how many grants were revoked, which may be none, and records
 * {@code cli:<process user>} in the owner's audit trail.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class RevokeCommand implements LedgerCommand {

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<GrantService> grants;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.REVOKE;
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 3) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        CliLedger target = DatabaseBeans.require(ledger);
        String author = operands.get(0);
        String project = operands.size() > 1 ? operands.get(1) : null;
        String scope = operands.size() > 2 ? operands.get(2) : null;
        int revoked = target.call(() -> DatabaseBeans.require(grants)
                .revoke(new GrantService.RevokeCommand(author, project, scope), target.actor()));
        output.info(messages.get("revoke.revoked", String.valueOf(revoked), author));
    }
}
