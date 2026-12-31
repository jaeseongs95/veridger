// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.seed;

import java.util.List;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.UsageException;
import org.veridger.servertool.ServerCommand;

/**
 * {@code install-default <name>}: prints one default of the installation ({@link InstallDefaults#NAMES}) on one line and
 * nothing else, so that an installer script can take it (the scripts do not hold the defaults themselves). It needs no
 * database and no driver.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class InstallDefaultCommand implements LedgerCommand {

    private final InstallDefaults defaults;
    private final CliOutput output;

    @Override
    public ServerCommand name() {
        return ServerCommand.INSTALL_DEFAULT;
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
        String name = operands.getFirst();
        if (!InstallDefaults.NAMES.contains(name)) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        output.info(defaults.value(name));
    }
}
