// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.seed;

import java.util.List;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;

/**
 * {@code install-default <name>}: prints one default of the installation ({@link InstallDefaults#NAMES}) on one line and
 * nothing else, so that an installer script can take it (the scripts do not hold the defaults themselves). It needs no
 * database and no driver.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class InstallDefaultCommand implements Command {

    private final InstallDefaults defaults;
    private final CliOutput output;

    @Override
    public CliCommand name() {
        return CliCommand.INSTALL_DEFAULT;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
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
