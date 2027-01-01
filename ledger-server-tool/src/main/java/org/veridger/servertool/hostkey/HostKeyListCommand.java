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
import org.veridger.domain.model.HostKey;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/**
 * {@code host-key-list}: lists the live host keys, ordered by label: one line each with the label, the fingerprint, the time
 * of the registration (UTC, ending in {@code Z}) and who registered it. A closed key is not listed (its row stays in the
 * database). The public key itself is not printed: the fingerprint is what the owner compares.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class HostKeyListCommand implements LedgerCommand {

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<HostKeyService> hostKeys;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.HOST_KEY_LIST;
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        CliLedger target = DatabaseBeans.require(ledger);
        List<HostKey> live = target.call(() -> DatabaseBeans.require(hostKeys).liveKeys());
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
