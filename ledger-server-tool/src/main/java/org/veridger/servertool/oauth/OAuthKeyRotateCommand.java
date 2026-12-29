// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.oauth;

import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.application.oauth.OAuthKeyAdminService;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.Command;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.domain.model.OAuthKeyRequest;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/**
 * {@code oauth-key-rotate [--note=<text>]}: queues an OAuth 2.1 signing-key rotation request so the MCP server
 * generates and activates a fresh Ed25519 key on its next startup.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class OAuthKeyRotateCommand implements Command {

    static final String NOTE = "note";

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<OAuthKeyAdminService> oauthKeys;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.OAUTH_KEY_ROTATE;
    }

    @Override
    public Set<String> options() {
        return Set.of(NOTE);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments, CommandCall call) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String note = CliOptions.valueOrNull(arguments, NOTE);
        CliLedger target = DatabaseBeans.require(ledger);
        OAuthKeyRequest created = target.call(() -> DatabaseBeans.require(oauthKeys).requestRotation(note, target.actor()));
        output.info(messages.get("oauth-key-rotate.requested", created.id(), created.requestedAt().toString()));
    }
}
