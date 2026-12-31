// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.grant;

import java.util.List;
import java.util.Set;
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
 * {@code grant <author> <project> <scope>... [--note=<text>] [--expires=<ISO-8601 with Z or an offset>]}: issues one grant
 * per scope through {@code GrantService}, the service the admin web uses, and records {@code cli:<process user>} in the
 * owner's audit trail. The scopes are the tokens of {@code Scope}, one permission each. Grants can be issued directly for
 * any valid {@code <vendor>:<session_id>} author. An expiry without a zone is refused by the ledger.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class GrantCommand implements LedgerCommand {

    static final String NOTE = "note";
    static final String EXPIRES = "expires";

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<GrantService> grants;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.GRANT;
    }

    @Override
    public Set<String> options() {
        return Set.of(NOTE, EXPIRES);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (operands.size() < 3) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        String note = CliOptions.valueOrNull(context, NOTE);
        String expires = CliOptions.valueOrNull(context, EXPIRES);
        CliLedger target = DatabaseBeans.require(ledger);
        String author = operands.get(0);
        String project = operands.get(1);
        List<String> scopes = operands.subList(2, operands.size());
        List<Long> issued = target.call(() -> DatabaseBeans.require(grants)
                .grant(new GrantService.GrantCommand(author, project, scopes, expires, note), target.actor()));
        output.info(messages.get("grant.issued", author, project, String.join(",", scopes),
                expires == null ? messages.get("grant.never") : expires,
                String.join(",", issued.stream().map(String::valueOf).toList())));
    }
}
