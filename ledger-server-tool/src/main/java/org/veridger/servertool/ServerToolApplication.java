// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import java.util.List;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.veridger.application.ServiceAccountProperties;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.Command;
import org.veridger.commandline.ProcessUser;
import org.veridger.commandline.StandaloneCommand;
import org.veridger.commandline.SystemProcessUser;
import org.veridger.servertool.deploy.HostUpdateCommand;
import org.veridger.servertool.install.InstallCommand;

/**
 * The commands of the server side ({@link ServerCommand}), one of which each run of the program carries out. The ledger database
 * exists only when a usable JDBC driver is registered (see {@code org.veridger.servertool.database}); {@code secret-set} and
 * {@code driver-register} run without it.
 *
 * <p>Spring Boot's {@code DataSourceAutoConfiguration} is excluded because the DataSource of the product comes from the
 * registered driver and must not be guessed when there is none.
 *
 * <p>{@code install} and {@code host-update} run without the application context ({@link StandaloneCommand}), on the same commands,
 * options, messages and exit codes. The context imports the settings files of the installation ({@code spring.config.import} in
 * application.properties: application.yaml, local.yaml, the driver registration and the secret folders), and a file that Spring
 * Boot cannot read stops the start before any command runs. {@code host-update} reads those files itself, refuses the forms it
 * cannot trust and reports them as the reason of a failed step, which the host updater shows; it needs no bean and no secret
 * of the context.
 */
@SpringBootApplication(scanBasePackages = { "org.veridger.commandline", "org.veridger.servertool" },
        exclude = DataSourceAutoConfiguration.class)
@ConfigurationPropertiesScan
@EnableConfigurationProperties(ServiceAccountProperties.class)
public class ServerToolApplication {

    /** The base names of the messages of the server side ({@code spring.messages.basename}). */
    public static final List<String> BASENAMES = List.of("commandline-messages", "server-messages");

    /** Runs the command line and returns the exit code of the program. */
    public static int run(String[] args, CliOutput output) {
        // a command that stands alone comes first on its line, as the installers and the updaters write it
        return switch (args.length == 0 ? null : ServerCommand.parse(args[0]).orElse(null)) {
            case INSTALL -> standalone(new InstallCommand(output), args, output);
            case HOST_UPDATE -> standalone(new HostUpdateCommand(output), args, output);
            case null, default -> SpringApplication.exit(SpringApplication.run(ServerToolApplication.class, args));
        };
    }

    private static int standalone(Command command, String[] args, CliOutput output) {
        return StandaloneCommand.run(command, args, BASENAMES, output);
    }

    /** The account of this process, and the account of the services that the settings of the installation name. */
    @Bean
    ProcessUser processUser(ServiceAccountProperties service) {
        return new SystemProcessUser(service.account());
    }
}
