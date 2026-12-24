// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.util.List;
import java.util.Objects;

import org.veridger.application.ServiceAccountProperties;
import org.veridger.cli.deploy.HostUpdateCommand;
import org.veridger.cli.install.InstallCommand;
import org.veridger.database.time.JvmZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;

/**
 * The command line tool of the owner. The ledger database exists only when a usable JDBC driver is registered (see
 * {@code org.veridger.cli.database}); {@code secret-set} and {@code driver-register} run without it.
 *
 * <p>Spring Boot's {@code DataSourceAutoConfiguration} is excluded because the DataSource of the product comes from the
 * registered driver and must not be guessed when there is none. A request for help or for the version is answered before the
 * application starts ({@link CliHelp}).
 *
 * <p>{@code host-update} runs without the application context ({@link StandaloneCommand}), on the same commands, options,
 * messages and exit codes. The context imports the settings files of the installation ({@code spring.config.import} in
 * application.properties: application.yaml, local.yaml, the driver registration and the secret folders), and a file that Spring
 * Boot cannot read stops the start before any command runs. {@code host-update} reads those files itself, refuses the forms it
 * cannot trust and reports them as the reason of a failed step, which the host updater shows; it needs no bean and no secret
 * of the context.
 */
@SpringBootApplication(exclude = DataSourceAutoConfiguration.class)
@ConfigurationPropertiesScan
@EnableConfigurationProperties(ServiceAccountProperties.class)
public class LedgerCliApplication {

    static void main(String[] args) {
        JvmZone.pinUtc();
        if (CliHelp.answer(args, program(), StreamCliOutput::help)) {
            return; // nothing has started a thread: the JVM ends with exit code 0
        }
        if (args.length > 0 && Objects.equals(CliCommand.INSTALL.cliName(), args[0])) {
            StreamCliOutput output = new StreamCliOutput();
            System.exit(StandaloneCommand.run(new InstallCommand(output), args, program().basenames(), output));
        }
        if (args.length > 0 && Objects.equals(CliCommand.HOST_UPDATE.cliName(), args[0])) {
            StreamCliOutput output = new StreamCliOutput();
            System.exit(StandaloneCommand.run(new HostUpdateCommand(output), args, program().basenames(), output));
        }
        System.exit(SpringApplication.exit(SpringApplication.run(LedgerCliApplication.class, args)));
    }

    /** This program for its help: its commands and the base names of {@code spring.messages.basename}. */
    static CliHelp.Program program() {
        return new CliHelp.Program("ledger-cli", LedgerCliApplication.class.getPackage().getImplementationVersion(),
                List.of(CliCommand.values()), List.of("messages"));
    }
}
