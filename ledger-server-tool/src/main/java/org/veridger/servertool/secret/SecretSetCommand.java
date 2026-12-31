// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.secret;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.StandardInput;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.ServerErrorCode;

/**
 * {@code secret-set <name> [--stdin] [--if-absent]}: the value is typed on the terminal (or, with {@code --stdin}, taken from
 * the first line of standard input) and never appears in arguments, output or logs; with {@code --if-absent} an existing
 * secret is kept and nothing is asked. The secret goes into the folder its name belongs in ({@link SecretFolder}); a name
 * that is no secret of the product is refused before anything is asked.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class SecretSetCommand implements LedgerCommand {

    static final String STDIN = "stdin";
    static final String IF_ABSENT = "if-absent";

    // asked for when the command runs: making it binds and validates the settings of the secrets, for every command line else
    private final ObjectProvider<SecretVault> vault;
    private final SecretInput input;
    private final StandardInput standardInput;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.SECRET_SET;
    }

    @Override
    public Set<String> options() {
        return Set.of(STDIN, IF_ABSENT);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        String wanted = CliOptions.onlyOperand(operands);
        boolean fromStandardInput = CliOptions.flag(context, STDIN);
        SecretName name = new SecretName(wanted);
        SecretVault store = vault.getObject();
        store.check(name);
        // --if-absent: an installation that is run again asks for nothing it has (the secret is never replaced by it)
        if (CliOptions.flag(context, IF_ABSENT) && store.exists(name)) {
            output.info(messages.get("secret-set.kept", name.value()));
            return;
        }
        // --stdin is the one opt-in way to give the secret without a terminal: its first line, nothing from an argument.
        // Made here, not injected: the source is chosen per command line (the flag), both are SecretInput implementations
        // (so a bean of that type would be ambiguous), and the stdin one only wraps the stream of this run.
        SecretInput source = fromStandardInput ? new StdinSecretInput(standardInput.stream()) : input;
        char[] value = source.read(messages.get("secret-set.prompt", name.value()));
        try {
            if (value == null || value.length == 0) {
                throw new FailureException(ServerErrorCode.EMPTY_SECRET);
            }
            Path file = store.store(name, value);
            output.info(messages.get("secret-set.stored", name.value(), file.toString()));
        } finally {
            if (value != null) {
                Arrays.fill(value, '\0');
            }
        }
    }
}
