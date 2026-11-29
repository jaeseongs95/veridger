// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.hostkey;

import java.util.List;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.database.CliLedger;
import org.veridger.cli.database.DatabaseBeans;
import org.veridger.domain.model.HostKey;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;

/**
 * {@code host-key-list}: lists the live host keys, ordered by label: one line each with the label, the fingerprint, the time
 * of the registration (UTC, ending in {@code Z}) and who registered it. A closed key is not listed (its row stays in the
 * database). The public key itself is not printed: the fingerprint is what the owner compares.
 */
@Component
public class HostKeyListCommand implements Command {

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    HostKeyListCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.HOST_KEY_LIST;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        CliLedger target = DatabaseBeans.require(ledger);
        List<HostKey> live = target.call(() -> target.hostKeys().liveKeys());
        if (live.isEmpty()) {
            output.info(messages.get("host-key-list.none"));
            return;
        }
        for (HostKey key : live) {
            output.info(messages.get("host-key-list.line", key.label(), key.fingerprint(), key.registeredAt().toString(),
                    key.registeredBy()));
        }
    }
}
