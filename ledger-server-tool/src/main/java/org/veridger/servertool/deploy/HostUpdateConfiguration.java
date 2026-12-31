// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.InputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.veridger.commandline.CliClockConfiguration;
import org.veridger.commandline.StandardInput;
import org.veridger.database.driver.DatabaseVersionFailureAnalyzer;
import org.veridger.database.driver.DriverLoader;
import org.veridger.release.ChecksumVerifier;
import org.veridger.release.ReleaseDownloader;
import org.veridger.servertool.secret.ConsoleSecretInput;

/**
 * The beans of {@code host-update}, which the command takes from a context of these alone: none of them reads a setting of the
 * installation, so a settings file that no program can start with does not stop an update.
 */
@Configuration(proxyBeanMethods = false)
@Import({ HostUpdateCommand.class, HostDatabaseUpdate.class, AttachmentKeyRelocation.class,
        HostUpdateHealthProbes.class, SystemHostAccounts.class, SystemHostCommands.class, HostCommandThreads.class,
        ConsoleSecretInput.class,
        DriverLoader.class, DatabaseVersionFailureAnalyzer.class, CliClockConfiguration.class })
public class HostUpdateConfiguration {

    /** {@code sc.exe} of the Windows folder that the environment names; null on a host that names none. */
    private static @Nullable Path serviceControlTool(Environment environment) {
        String systemRoot = environment.getProperty("SystemRoot");
        return systemRoot == null ? null : Path.of(systemRoot, "System32", "sc.exe");
    }

    /** A {@code @Bean} method because it is a method of another class: the input of the process, read when a command asks. */
    @Bean
    Supplier<InputStream> processInput() {
        return StandardInput::ofProcess;
    }

    /** A {@code @Bean} method because the writer is a method of {@link HostDatabaseUpdate}. */
    @Bean
    HostDatabaseUpdate.PosixFileWriter posixFileWriter() {
        return HostDatabaseUpdate::writePinned;
    }

    /** A {@code @Bean} method because the downloader and the health probe of a run live as long as the run. */
    @Bean
    HostUpdateApplier hostUpdateApplier(HostUpdateDatabaseOperations database, AttachmentKeyRelocation keys,
            HostCommands commands, HostUpdateHealthProbes probes, Clock clock, Environment environment) {
        return (options, output) -> {
            try (ReleaseDownloader downloader = ReleaseDownloader.defaultDownloader();
                    SystemHostUpdateHealthProbe healthProbe = probes.open()) {
                HostUpdateServiceControl serviceControl = new SystemHostUpdateServiceControl(
                        commands, options.lib(), SystemHostUpdateServiceControl.DEFAULT_SYSTEMCTL_PATHS,
                        serviceControlTool(environment));
                return new HostUpdateApplyService(
                        downloader,
                        new ChecksumVerifier(),
                        database,
                        serviceControl,
                        healthProbe,
                        clock,
                        HealthPolling::waits,
                        HostUpdateApplyService::createPrivateDirectory,
                        keys::relocateOnUpdate,
                        commands,
                        output).apply(options);
            }
        };
    }
}
