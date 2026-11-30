// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.passkey;

import java.util.List;
import java.util.Set;
import org.veridger.application.admin.PasskeyService.IssuedCode;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOptions;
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
public class PasskeyCodeCommand implements Command {

    static final String REMOVE_EXISTING = "remove-existing";

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    PasskeyCodeCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.PASSKEY_CODE;
    }

    @Override
    public Set<String> options() {
        return Set.of(REMOVE_EXISTING);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        boolean removeExisting = CliOptions.flag(arguments, REMOVE_EXISTING);
        CliLedger target = DatabaseBeans.require(ledger);
        IssuedCode issued = target.call(LedgerRefusals.Context.PASSKEY_CODE,
                () -> target.passkeys().issueCode(target.actor(), removeExisting));
        if (removeExisting) {
            output.info(messages.get("passkey-code.removed", String.valueOf(issued.closedPasskeys())));
        }
        output.info(messages.get("passkey-code.issued", issued.code(), issued.expiresAt().toString()));
    }
}
