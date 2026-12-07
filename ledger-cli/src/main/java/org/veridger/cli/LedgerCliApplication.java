// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.util.List;

import org.veridger.cli.deploy.HostDatabaseUpdate;
import org.veridger.database.time.JvmZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;

/**
 * The command line tool of the owner. The ledger database exists only when a usable JDBC driver is registered (see
 * {@code org.veridger.cli.database}); {@code secret-set} and {@code driver-register} run without it.
 *
 * <p>Spring Boot's {@code DataSourceAutoConfiguration} is excluded because the DataSource of the product comes from the
 * registered driver and must not be guessed when there is none. A request for help or for the version is answered before the
 * application starts ({@link CliHelp}).
 */
@SpringBootApplication(exclude = DataSourceAutoConfiguration.class)
@ConfigurationPropertiesScan
public class LedgerCliApplication {

    public static void main(String[] args) {
        JvmZone.pinUtc();
        if (args.length > 0 && "host-update".equals(args[0])) {
            System.exit(HostDatabaseUpdate.run(args));
        }
        if (CliHelp.answer(args, program(), StreamCliOutput::help)) {
            return; // nothing has started a thread: the JVM ends with exit code 0
        }
        System.exit(SpringApplication.exit(SpringApplication.run(LedgerCliApplication.class, args)));
    }

    /** This program for its help: its commands and the base names of {@code spring.messages.basename}. */
    static CliHelp.Program program() {
        return new CliHelp.Program("ledger-cli", LedgerCliApplication.class.getPackage().getImplementationVersion(),
                List.of(CliCommand.values()), List.of("messages"));
    }
}
