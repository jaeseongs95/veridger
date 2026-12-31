// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.oauth;

import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthAdminService.RegisteredClient;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/**
 * {@code oauth-client-add <name> <redirect-uri>... [--auth-method=<method>]}: registers an OAuth 2.1 MCP client as the
 * owner and prints its generated {@code client_id} (plus the one-time {@code client_secret} when a confidential
 * authentication method is selected).
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class OAuthClientAddCommand implements LedgerCommand {

    private static final Set<String> OPTIONS = Set.of("auth-method");

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<OAuthAdminService> oauth;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.OAUTH_CLIENT_ADD;
    }

    @Override
    public Set<String> options() {
        return OPTIONS;
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (operands.size() < 2) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        OAuthClientAuthMethod authMethod = CliOptions.value(context, "auth-method")
                .map(raw -> OAuthClientAuthMethod.fromWireValue(raw.strip())
                        .orElseThrow(() -> new UsageException(ErrorCode.INVALID_OPTION_VALUE)))
                .orElse(OAuthClientAuthMethod.NONE);
        String clientName = operands.getFirst();
        List<String> redirectUris = operands.subList(1, operands.size());

        CliLedger target = DatabaseBeans.require(ledger);
        RegisteredClient created = target.call(() -> DatabaseBeans.require(oauth).registerManualClient(
                new ManualClientCommand(clientName, redirectUris, authMethod), target.actor()));
        output.info(messages.get("oauth-client-add.added", created.client().clientId(), created.client().clientName(),
                created.client().authMethod().wireValue()));
        if (created.clientSecret() != null) {
            output.info(messages.get("oauth-client-add.secret", created.client().clientId(), created.clientSecret()));
        }
    }
}
