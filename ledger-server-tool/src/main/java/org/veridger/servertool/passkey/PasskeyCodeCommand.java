// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.passkey;

import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.PasskeyService;
import org.veridger.application.admin.PasskeyService.IssuedCode;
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
 * {@code passkey-code [--remove-existing]}: issues the one-time code that enrols a passkey of the owner in the admin web (the
 * first passkey of an installation, another one, or the first after a reset). The owner runs it on the server, as the service
 * account; that the owner can run it there is the proof that the owner is the owner. The code is printed once, lives fifteen
 * minutes and is stored only as its hash; asking again ends the earlier unused code. Only one passkey may be registered, so a
 * live passkey refuses the code (PASSKEY_ALREADY_REGISTERED, which the owner is told how to get past) and none is issued.
 * {@code --remove-existing} closes every live passkey first (the replacement of the one passkey, or the owner lost it) and then
 * issues the code: without the flag no passkey is touched. Both are recorded in the owner's audit trail
 * with {@code cli:<process user>}, through {@code PasskeyService}, the service the admin web uses.
 *
 * <p>The tool is a Java program because the product is: the code is made with {@code SecureRandom} by the same service that
 * checks it.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class PasskeyCodeCommand implements LedgerCommand {

    static final String REMOVE_EXISTING = "remove-existing";

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<PasskeyService> passkeys;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.PASSKEY_CODE;
    }

    @Override
    public Set<String> options() {
        return Set.of(REMOVE_EXISTING);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        boolean removeExisting = CliOptions.flag(context, REMOVE_EXISTING);
        CliLedger target = DatabaseBeans.require(ledger);
        IssuedCode issued = target.call(LedgerRefusals.Context.PASSKEY_CODE,
                () -> DatabaseBeans.require(passkeys).issueCode(target.actor(), removeExisting));
        if (removeExisting) {
            output.info(messages.get("passkey-code.removed", String.valueOf(issued.closedPasskeys())));
        }
        output.info(messages.get("passkey-code.issued", issued.code(), issued.expiresAt().toString()));
    }
}
