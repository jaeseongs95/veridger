// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.oauth;

import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.database.CliLedger;
import org.veridger.cli.database.DatabaseBeans;
import org.veridger.domain.model.OAuthClient;

/** {@code oauth-client-list}: lists all live registered OAuth 2.1 clients. */
@Component
public class OAuthClientListCommand implements Command {

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    OAuthClientListCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.OAUTH_CLIENT_LIST;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        CliLedger target = DatabaseBeans.require(ledger);
        List<OAuthClient> live = target.call(() -> target.oauth().listClients()).stream()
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
