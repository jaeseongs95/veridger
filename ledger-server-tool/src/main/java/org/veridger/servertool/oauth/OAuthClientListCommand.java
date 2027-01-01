// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.oauth;

import java.util.List;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.domain.model.OAuthClient;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/** {@code oauth-client-list}: lists all live registered OAuth 2.1 clients. */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class OAuthClientListCommand implements LedgerCommand {

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<OAuthAdminService> oauth;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.OAUTH_CLIENT_LIST;
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        CliLedger target = DatabaseBeans.require(ledger);
        List<OAuthClient> live = target.call(() -> DatabaseBeans.require(oauth).listClients()).stream()
                .filter(OAuthClient::isLive)
                .toList();
        if (live.isEmpty()) {
            output.info(messages.get("oauth-client-list.none"));
            return;
        }
        for (OAuthClient client : live) {
            output.info(messages.get("oauth-client-list.line", client.clientId(), client.clientName(),
                    client.registrationKind().name(), client.authMethod().wireValue(),
                    client.createdAt().toString(), client.createdBy()));
        }
    }
}
