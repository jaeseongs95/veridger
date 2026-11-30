// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.hostkey;

import java.util.List;
import org.veridger.application.admin.HostKeyService;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.database.CliLedger;
import org.veridger.cli.database.DatabaseBeans;
import org.veridger.cli.database.LedgerRefusals;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;

/**
 * {@code host-key-revoke <fingerprint-or-label>}: the owner closes the live host key that the fingerprint (any letter case) or
 * the label names. A session that signs with the key is refused from then on (ATTESTATION_SIGNATURE_INVALID); the grants of
 * its authors stay, so the PC writes again as soon as a key of it is registered. The row stays, closed, and the operation is
 * recorded in the audit trail of the owner as {@code cli:<process user>}. This is a command of the owner tool; no MCP tool
 * revokes keys.
 */
@Component
public class HostKeyRevokeCommand implements Command {

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    HostKeyRevokeCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.HOST_KEY_REVOKE;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 1) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        CliLedger target = DatabaseBeans.require(ledger);
        HostKeyService.Revoked revoked = target.call(LedgerRefusals.Context.HOST_KEY_REVOKE,
                () -> target.hostKeys().revoke(operands.getFirst(), target.actor()));
        output.info(messages.get("host-key-revoke.revoked", revoked.label(), revoked.fingerprint()));
    }
}
