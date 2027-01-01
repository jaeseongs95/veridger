// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.install;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.CommandName;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.deploy.HostCommands;

/**
 * {@code install --jars=<dir> --driver-jar=<file> --driver-class=<class> --owner-account=<account>
 * --app-account=<account> --jdbc-url=<url> [...]}.
 *
 * <p>Runs in a context of its own ({@link InstallCommandConfiguration}), without the application of the server tool, so that
 * broken host configuration files never block installation or upgrade recovery. All child process invocations are
 * delegated through {@link HostCommands} with sanitized environments and secret-free command lines.
 */
@Component
public final class InstallCommand implements LedgerCommand {

    private final InstallOptions.DefaultsSource defaults;
    private final InstallPrompts prompts;
    private final Function<InstallPlatform.Kind, InstallWorkflow> workflowFactory;

    InstallCommand(InstallOptions.DefaultsSource defaults, InstallPrompts prompts,
            Function<InstallPlatform.Kind, InstallWorkflow> workflowFactory) {
        this.defaults = Objects.requireNonNull(defaults, "defaults");
        this.prompts = Objects.requireNonNull(prompts, "prompts");
        this.workflowFactory = Objects.requireNonNull(workflowFactory, "workflowFactory");
    }

    @Override
    public CommandName name() {
        return ServerCommand.INSTALL;
    }

    @Override
    public Set<String> options() {
        return InstallOptions.NAMES;
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        Path probePath = Path.of(".").toAbsolutePath();
        InstallPlan plan = InstallOptions.parseAndResolve(context, defaults, prompts, probePath);
        workflowFactory.apply(plan.platformKind()).execute(plan);
    }
}
