// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.install;

import java.time.Clock;
import java.util.function.Function;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.veridger.commandline.CliClockConfiguration;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.StandardInput;
import org.veridger.servertool.deploy.AttachmentKeyRelocation;
import org.veridger.servertool.deploy.HealthPolling;
import org.veridger.servertool.deploy.HostCommandThreads;
import org.veridger.servertool.deploy.HostCommands;
import org.veridger.servertool.deploy.HostUpdateHealthProbes;
import org.veridger.servertool.deploy.ServiceAccess;
import org.veridger.servertool.deploy.SystemHostAccounts;
import org.veridger.servertool.deploy.SystemHostCommands;
import org.veridger.servertool.deploy.WindowsServiceAccess;
import org.veridger.servertool.deploy.WindowsTools;
import org.veridger.servertool.secret.ConsoleSecretInput;
import org.veridger.servertool.secret.StdinSecretInput;

/**
 * The beans of {@code install}, which the command takes from a context of these alone: it runs on a host that has no settings
 * of the product yet, and none of them reads one.
 */
@Configuration(proxyBeanMethods = false)
@Import({ InstallCommand.class, InstallOptions.PackagedDefaultsSource.class, SystemHostCommands.class, HostCommandThreads.class,
        HostUpdateHealthProbes.class, AttachmentKeyRelocation.class, SystemHostAccounts.class, WindowsServiceAccess.class,
        WindowsTools.class, ConsoleSecretInput.class, CliClockConfiguration.class })
public class InstallCommandConfiguration {

    /** A {@code @Bean} method because the input and the terminal are those of the process. */
    @Bean
    InstallPrompts installPrompts(CliOutput output) {
        return new InstallPrompts(output, StandardInput::ofProcess, InstallPrompts::hasInteractiveTerminal);
    }

    /** A {@code @Bean} method because the platform, and with it the workflow, is known only from the command line. */
    @Bean
    Function<InstallPlatform.Kind, InstallWorkflow> installWorkflows(CliOutput output, HostCommands commands,
            Environment environment, ConsoleSecretInput console, HostUpdateHealthProbes probes, Clock clock,
            AttachmentKeyRelocation keys, ServiceAccess serviceAccess) {
        return kind -> {
            SystemInstallPlatform platform = SystemInstallPlatform.ofHost(kind, commands, environment, serviceAccess);
            SystemInstallStepRunner steps = new SystemInstallStepRunner(commands, platform,
                    stdin -> stdin ? new StdinSecretInput(StandardInput.ofProcess()) : console,
                    probes::open, HealthPolling::waits, clock, SystemInstallStepRunner.DEFAULT_HEALTH_TIMEOUT);
            return new InstallWorkflow(platform, steps, output, InstallBackup::capture, InstallFiles::readManifestVersion, keys);
        };
    }
}
