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
 * {@code host-key-register <label> <public-key-or-block> <fingerprint>}: the owner registers the public key that the hook
 * command {@code host-key <server>} printed on a client PC (the keys are kept per server, so this is the key printed for the
 * server name of this ledger, for example {@code ledger}) under a label that names the PC. The third operand is the
 * fingerprint the PC showed: the command refuses when the key does not have it, so the key is registered only after the
 * owner compared the two. The same key under the same label again changes nothing; the same key under another label, and
 * another key under a live label, are refused (a key is never replaced silently: revoke the old one first). This is a
 * command of the owner tool; no MCP tool registers keys.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class HostKeyRegisterCommand implements LedgerCommand {

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<HostKeyService> hostKeys;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.HOST_KEY_REGISTER;
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (operands.size() < 3) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 3) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        CliLedger target = DatabaseBeans.require(ledger);
        HostKeyService.PresentedRegistration registered = target.call(LedgerRefusals.Context.HOST_KEY_REGISTER,
                () -> DatabaseBeans.require(hostKeys).registerPresented(new HostKeyService.PresentedCommand(operands.getFirst(),
                        operands.get(1), operands.get(2)), target.actor()));
        output.info(messages.get(registered.created() ? "host-key-register.registered" : "host-key-register.unchanged",
                registered.label(), registered.fingerprint()));
        if (registered.server() != null) {
            // the owner compares the server next to the fingerprint: the key was made for this server name
            output.info(messages.get("host-key-register.server", registered.server(), registered.fingerprint()));
        }
    }
}
