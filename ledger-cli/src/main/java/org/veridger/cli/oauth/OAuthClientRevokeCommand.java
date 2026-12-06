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
import org.veridger.cli.database.LedgerRefusals;

/**
 * {@code oauth-client-revoke <client-id>}: revokes an OAuth 2.1 client and cascades revocation to every live token
 * family issued to it.
 */
@Component
public class OAuthClientRevokeCommand implements Command {

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    OAuthClientRevokeCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.OAUTH_CLIENT_REVOKE;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 1) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String clientId = operands.getFirst();
        CliLedger target = DatabaseBeans.require(ledger);
        int cascaded = target.call(LedgerRefusals.Context.OAUTH_CLIENT_REVOKE,
                () -> target.oauth().revokeClient(clientId, target.actor()));
        output.info(messages.get("oauth-client-revoke.revoked", clientId.strip(), Integer.toString(cascaded)));
    }
}
