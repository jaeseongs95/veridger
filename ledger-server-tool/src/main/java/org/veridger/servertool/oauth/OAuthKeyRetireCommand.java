// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.oauth;

import java.util.List;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.application.oauth.OAuthKeyAdminService;
import org.veridger.application.oauth.OAuthKeyAdminService.RetireOutcome;
import org.veridger.application.oauth.OAuthKeyAdminService.Retired;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.Command;
import org.veridger.commandline.CommandCall;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/**
 * {@code oauth-key-retire <key-id>}: retires an OAuth 2.1 signing key that no longer signs, so that it leaves the JWKS
 * and the verification once the access tokens it issued expired; the active key is refused.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class OAuthKeyRetireCommand implements Command {

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<OAuthKeyAdminService> oauthKeys;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.OAUTH_KEY_RETIRE;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments, CommandCall call) {
        String keyId = CliOptions.onlyOperand(operands);
        CliLedger target = DatabaseBeans.require(ledger);
        Retired retired = target.call(() -> DatabaseBeans.require(oauthKeys).retire(keyId, target.actor()));
        String key = retired.outcome() == RetireOutcome.RETIRED ? "oauth-key-retire.retired" : "oauth-key-retire.already";
        output.info(messages.get(key, retired.keyId(), String.valueOf(retired.retiredAt())));
    }
}
