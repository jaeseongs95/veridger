// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.install;

import java.io.InputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.boot.ApplicationArguments;
import org.springframework.core.env.PropertyResolver;
import org.springframework.core.env.StandardEnvironment;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.Command;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.CommandName;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.StandardInput;
import org.veridger.commandline.UsageException;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.deploy.HostCommands;
import org.veridger.servertool.deploy.SystemHostCommands;
import org.veridger.servertool.deploy.SystemHostUpdateHealthProbe;
import org.veridger.servertool.secret.ConsoleSecretInput;
import org.veridger.servertool.secret.StdinSecretInput;

/**
 * {@code install --jars=<dir> --driver-jar=<file> --driver-class=<class> --owner-account=<account>
 * --app-account=<account> --jdbc-url=<url> [...]}.
 *
 * <p>Runs standalone without booting the Spring application context (via {@code StandaloneCommand.run(...)}) so
 * broken host configuration files never block installation or upgrade recovery. All child process invocations are
 * delegated through {@link HostCommands} with sanitized environments and secret-free command lines.
 */
public final class InstallCommand implements Command {

    private final InstallOptions.DefaultsSource defaults;
    private final InstallPrompts prompts;
    private final Function<InstallPlatform.Kind, InstallWorkflow> workflowFactory;

    /** The command on the tools, the standard input and the environment of this process. */
    public static InstallCommand create(CliOutput output) {
        HostCommands commands = new SystemHostCommands();
        PropertyResolver environment = new StandardEnvironment();
        Supplier<InputStream> standardInput = StandardInput::ofProcess;
        return new InstallCommand(InstallOptions.DefaultsSource.packaged(), InstallPrompts.interactive(output, standardInput),
                kind -> {
                    SystemInstallPlatform platform = SystemInstallPlatform.ofHost(kind, commands, environment);
                    SystemInstallStepRunner steps = new SystemInstallStepRunner(commands, platform,
                            stdin -> stdin ? new StdinSecretInput(standardInput.get()) : new ConsoleSecretInput(),
                            SystemHostUpdateHealthProbe::defaultProbe, Clock.systemUTC(),
                            SystemInstallStepRunner.DEFAULT_HEALTH_TIMEOUT);
                    return new InstallWorkflow(platform, steps, output, InstallBackup::capture, InstallFiles::readManifestVersion);
                });
    }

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
    public void run(List<String> operands, ApplicationArguments arguments, CommandCall call) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        Path probePath = Path.of(".").toAbsolutePath();
        InstallPlan plan = InstallOptions.parseAndResolve(arguments, defaults, prompts, probePath);
        workflowFactory.apply(plan.platformKind()).execute(plan);
    }
}
