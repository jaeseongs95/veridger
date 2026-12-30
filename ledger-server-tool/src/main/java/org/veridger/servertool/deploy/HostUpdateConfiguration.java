// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.InputStream;
import java.util.function.Supplier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.veridger.commandline.CliClockConfiguration;
import org.veridger.commandline.StandardInput;
import org.veridger.database.driver.DatabaseVersionFailureAnalyzer;
import org.veridger.database.driver.DriverLoader;
import org.veridger.servertool.secret.ConsoleSecretInput;

/**
 * The beans of {@code host-update}, which the command takes from a context of these alone: none of them reads a setting of the
 * installation, so a settings file that no program can start with does not stop an update.
 */
@Configuration(proxyBeanMethods = false)
@Import({ HostUpdateCommand.class, HostDatabaseUpdate.class, HostUpdateApplier.class, AttachmentKeyRelocation.class,
        HostUpdateHealthProbes.class, SystemHostAccounts.class, SystemHostCommands.class, ConsoleSecretInput.class,
        DriverLoader.class, DatabaseVersionFailureAnalyzer.class, CliClockConfiguration.class })
public class HostUpdateConfiguration {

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
}
