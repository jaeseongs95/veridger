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
import org.veridger.domain.model.SessionGrant;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/**
 * {@code grants [<author>]}: lists the live grants (not revoked, not expired) of one author or of every author, ordered by
 * author, project and scope: one line each with the author, the project, the scope, the expiry (UTC, ending in
 * {@code Z}, or "never") and the note.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class GrantsCommand implements LedgerCommand {

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<GrantService> grants;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.GRANTS;
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (operands.size() > 1) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        CliLedger target = DatabaseBeans.require(ledger);
        List<SessionGrant> live = target.call(() -> operands.isEmpty() ? DatabaseBeans.require(grants).liveAll()
                : DatabaseBeans.require(grants).live(operands.getFirst()));
        if (live.isEmpty()) {
            output.info(messages.get("grants.none"));
            return;
        }
        for (SessionGrant grant : live) {
            output.info(messages.get("grants.line", grant.authorId().value(), grant.projectId().value(),
                    grant.scope().token(), grant.expiresAt() == null ? messages.get("grant.never")
                            : grant.expiresAt().toString(),
                    grant.note() == null ? "" : grant.note()));
        }
    }
}
