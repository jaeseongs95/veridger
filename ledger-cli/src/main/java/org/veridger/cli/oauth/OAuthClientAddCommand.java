// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.oauth;

import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthAdminService.RegisteredClient;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.database.CliLedger;
import org.veridger.cli.database.DatabaseBeans;
import org.veridger.domain.rule.OAuthClientAuthMethod;

/**
 * {@code oauth-client-add <name> <redirect-uri>... [--auth-method=<method>]}: registers an OAuth 2.1 MCP client as the
 * owner and prints its generated {@code client_id} (plus the one-time {@code client_secret} when a confidential
 * authentication method is selected).
 */
@Component
public class OAuthClientAddCommand implements Command {

    private static final Set<String> OPTIONS = Set.of("auth-method");

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    OAuthClientAddCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.OAUTH_CLIENT_ADD;
    }

    @Override
    public Set<String> options() {
        return OPTIONS;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (operands.size() < 2) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        OAuthClientAuthMethod authMethod = CliOptions.value(arguments, "auth-method")
                .map(raw -> OAuthClientAuthMethod.fromWireValue(raw.strip())
                        .orElseThrow(() -> new UsageException(ErrorCode.INVALID_OPTION_VALUE)))
                .orElse(OAuthClientAuthMethod.NONE);
        String clientName = operands.getFirst();
        List<String> redirectUris = operands.subList(1, operands.size());

        CliLedger target = DatabaseBeans.require(ledger);
        RegisteredClient created = target.call(() -> target.oauth().registerManualClient(
                new ManualClientCommand(clientName, redirectUris, authMethod), target.actor()));
        output.info(messages.get("oauth-client-add.added", created.client().clientId(), created.client().clientName(),
                created.client().authMethod().wireValue()));
        if (created.clientSecret() != null) {
            output.info(messages.get("oauth-client-add.secret", created.client().clientId(), created.clientSecret()));
        }
    }
}
