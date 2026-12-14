// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.oauth;

import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.database.CliLedger;
import org.veridger.cli.database.DatabaseBeans;
import org.veridger.domain.model.OAuthKeyRequest;

/**
 * {@code oauth-key-rotate [--note=<text>]}: queues an OAuth 2.1 signing-key rotation request so the MCP server
 * generates and activates a fresh Ed25519 key on its next startup.
 */
@Component
public class OAuthKeyRotateCommand implements Command {

    static final String NOTE = "note";

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    OAuthKeyRotateCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.OAUTH_KEY_ROTATE;
    }

    @Override
    public Set<String> options() {
        return Set.of(NOTE);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String note = CliOptions.valueOrNull(arguments, NOTE);
        CliLedger target = DatabaseBeans.require(ledger);
        OAuthKeyRequest created = target.call(() -> target.oauthKeys().requestRotation(note, target.actor()));
        output.info(messages.get("oauth-key-rotate.requested", created.id(), created.requestedAt().toString()));
    }
}
