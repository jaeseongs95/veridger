// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.oauth;

import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.application.oauth.OAuthKeyAdminService.RetireOutcome;
import org.veridger.application.oauth.OAuthKeyAdminService.Retired;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.database.CliLedger;
import org.veridger.cli.database.DatabaseBeans;

/**
 * {@code oauth-key-retire <key-id>}: retires an OAuth 2.1 signing key that no longer signs, so that it leaves the JWKS
 * and the verification once the access tokens it issued expired; the active key is refused.
 */
@Component
public class OAuthKeyRetireCommand implements Command {

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    OAuthKeyRetireCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.OAUTH_KEY_RETIRE;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 1) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String keyId = operands.getFirst();
        CliLedger target = DatabaseBeans.require(ledger);
        Retired retired = target.call(() -> target.oauthKeys().retire(keyId, target.actor()));
        String key = retired.outcome() == RetireOutcome.RETIRED ? "oauth-key-retire.retired" : "oauth-key-retire.already";
        output.info(messages.get(key, retired.keyId(), String.valueOf(retired.retiredAt())));
    }
}
