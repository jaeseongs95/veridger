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

/** {@code oauth-grant-revoke <family-id>}: revokes an active OAuth 2.1 token family immediately. */
@Component
public class OAuthGrantRevokeCommand implements Command {

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    OAuthGrantRevokeCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.OAUTH_GRANT_REVOKE;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 1) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String familyId = operands.getFirst();
        CliLedger target = DatabaseBeans.require(ledger);
        target.call(LedgerRefusals.Context.OAUTH_GRANT_REVOKE,
                () -> target.oauth().revokeTokenFamily(familyId, target.actor()));
        output.info(messages.get("oauth-grant-revoke.revoked", familyId.strip()));
    }
}
