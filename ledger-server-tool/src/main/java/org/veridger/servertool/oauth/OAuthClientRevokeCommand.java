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
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;
import org.veridger.servertool.database.LedgerRefusals;

/**
 * {@code oauth-client-revoke <client-id>}: revokes an OAuth 2.1 client and cascades revocation to every live token
 * family issued to it.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class OAuthClientRevokeCommand implements LedgerCommand {

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<OAuthAdminService> oauth;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.OAUTH_CLIENT_REVOKE;
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        String clientId = CliOptions.onlyOperand(operands);
        CliLedger target = DatabaseBeans.require(ledger);
        int cascaded = target.call(LedgerRefusals.Context.OAUTH_CLIENT_REVOKE,
                () -> DatabaseBeans.require(oauth).revokeClient(clientId, target.actor()));
        output.info(messages.get("oauth-client-revoke.revoked", clientId.strip(), Integer.toString(cascaded)));
    }
}
