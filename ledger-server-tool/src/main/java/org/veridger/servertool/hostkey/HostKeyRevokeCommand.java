// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.hostkey;

import java.util.List;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.HostKeyService;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;
import org.veridger.servertool.database.LedgerRefusals;

/**
 * {@code host-key-revoke <fingerprint-or-label>}: the owner closes the live host key that the fingerprint (any letter case) or
 * the label names. A session that signs with the key is refused from then on (ATTESTATION_SIGNATURE_INVALID); the grants of
 * its authors stay, so the PC writes again as soon as a key of it is registered. The row stays, closed, and the operation is
 * recorded in the audit trail of the owner as {@code cli:<process user>}. This is a command of the owner tool; no MCP tool
 * revokes keys.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class HostKeyRevokeCommand implements LedgerCommand {

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<HostKeyService> hostKeys;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.HOST_KEY_REVOKE;
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 1) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        CliLedger target = DatabaseBeans.require(ledger);
        HostKeyService.Revoked revoked = target.call(LedgerRefusals.Context.HOST_KEY_REVOKE,
                () -> DatabaseBeans.require(hostKeys).revoke(operands.getFirst(), target.actor()));
        output.info(messages.get("host-key-revoke.revoked", revoked.label(), revoked.fingerprint()));
    }
}
