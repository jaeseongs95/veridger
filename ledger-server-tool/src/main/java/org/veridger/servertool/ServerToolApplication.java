// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.MapPropertySource;
import org.veridger.application.ServiceAccountProperties;
import org.veridger.commandline.CliHelp;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommandParser;
import org.veridger.commandline.ProcessUser;
import org.veridger.commandline.StandaloneCommand;
import org.veridger.commandline.StreamCliOutput;
import org.veridger.commandline.SystemProcessUser;
import org.veridger.database.time.JvmZone;
import org.veridger.servertool.deploy.HostUpdateCommand;
import org.veridger.servertool.deploy.HostUpdateConfiguration;
import org.veridger.servertool.install.InstallCommand;
import org.veridger.servertool.install.InstallCommandConfiguration;
import org.veridger.servertool.install.InstallOptions;

/**
 * The program {@code ledger-server-tool} and the commands of the server side ({@link ServerCommand}), one of which each run of the
 * program carries out. {@code ledger-cli} hands its command lines to the same commands ({@link #run}). The ledger database
 * exists only when a usable JDBC driver is registered (see {@code org.veridger.servertool.database}); {@code secret-set} and
 * {@code driver-register} run without it.
 *
 * <p>Spring Boot's {@code DataSourceAutoConfiguration} is excluded because the DataSource of the product comes from the
 * registered driver and must not be guessed when there is none.
 *
 * <p>{@code install} and {@code host-update} run without this application context, each on the beans of a small context of its own
 * ({@link SmallContextCommand}), with the same options, messages and exit codes. This context imports the settings files of the
 * installation ({@code spring.config.import} in application.properties: application.yaml, local.yaml, the driver registration and
 * the secret folders), and a file that Spring Boot cannot read stops the start before any command runs. {@code host-update} reads
 * those files itself, refuses the forms it cannot trust and reports them as the reason of a failed step, which the host updater
 * shows; it needs no bean and no secret of this context.
 */
@SpringBootApplication(scanBasePackages = { "org.veridger.commandline", "org.veridger.servertool" },
        exclude = DataSourceAutoConfiguration.class)
@ConfigurationPropertiesScan
@EnableConfigurationProperties(ServiceAccountProperties.class)
public class ServerToolApplication {

    /** The base names of the messages of the server side ({@code spring.messages.basename}). */
    public static final List<String> BASENAMES = List.of("commandline-messages", "server-messages");

    /** The messages of {@code ledger-server-tool}: the ones of the server side, below the few that name this program. */
    private static final List<String> PROGRAM_BASENAMES =
            Stream.concat(Stream.of("server-tool-messages"), BASENAMES.stream()).toList();

    static void main(String[] args) {
        JvmZone.pinUtc();
        if (CliHelp.answer(args, program(), StreamCliOutput::help)) {
            return; // nothing has started a thread: the JVM ends with exit code 0
        }
        System.exit(runProgram(args, new StreamCliOutput()));
    }

    /** This program for its help. */
    static CliHelp.Program program() {
        return new CliHelp.Program("ledger-server-tool", ServerToolApplication.class.getPackage().getImplementationVersion(),
                List.of(ServerCommand.values()), PROGRAM_BASENAMES);
    }

    /** Runs a command line of {@code ledger-server-tool} and returns its exit code. */
    static int runProgram(String[] args, CliOutput output) {
        return LedgerCommandParser.commandWord(args).flatMap(ServerCommand::parse)
                .map(_ -> run(args, PROGRAM_BASENAMES, output))
                .orElseGet(() -> StandaloneCommand.refuse(program(), args, output));
    }

    /** Runs a command line of {@code ledger-cli} and returns the exit code of the program. */
    public static int run(String[] args, CliOutput output) {
        return run(args, BASENAMES, output);
    }

    private static int run(String[] args, List<String> basenames, CliOutput output) {
        // a command that stands alone comes first on its line, as the installers and the updaters write it
        return switch (args.length == 0 ? null : ServerCommand.parse(args[0]).orElse(null)) {
            case INSTALL -> StandaloneCommand.run(new SmallContextCommand(ServerCommand.INSTALL, InstallOptions.NAMES,
                    InstallCommandConfiguration.class, InstallCommand.class), args, basenames, output);
            case HOST_UPDATE -> StandaloneCommand.run(new SmallContextCommand(ServerCommand.HOST_UPDATE, HostUpdateCommand.EVERY_OPTION,
                    HostUpdateConfiguration.class, HostUpdateCommand.class), args, basenames, output);
            // Spring Boot would refuse an option without a name with the word, and so its value, in the message
            case null, default -> LedgerCommandParser.hasUnnamedOption(args) ? StandaloneCommand.refuse(program(), args, output)
                    : SpringApplication.exit(application(basenames, args).run(args));
        };
    }

    /** The application with these messages: application.properties names the ones of {@code ledger-cli}. */
    private static SpringApplication application(List<String> basenames, String[] args) {
        SpringApplication application = new SpringApplication(ServerToolApplication.class);
        application.setDefaultProperties(
                defaultProperties(LedgerCommandParser.commandWord(args).flatMap(ServerCommand::parse).orElse(null)));
        application.addInitializers(context -> context.getEnvironment().getPropertySources().addFirst(
                new MapPropertySource("program", Map.of("spring.messages.basename", String.join(",", basenames)))));
        return application;
    }

    /**
     * The commands that run as an administrator without an operator typing a secret or a driver into them read nothing that
     * another account writes: their driver registration folder is one that is not there.
     */
    static Map<String, Object> defaultProperties(@Nullable ServerCommand command) {
        boolean administrators = command == ServerCommand.INSTALL || command == ServerCommand.PREPARE_HOST
                || command == ServerCommand.RENDER_DEPLOY || command == ServerCommand.HOST_UPDATE;
        return administrators
                ? Map.of("ledger.secrets.driver-state", "${ledger.secrets.home:${ledger.host.settings-prefix}"
                        + "${ledger.secrets.instance}${ledger.host.settings-suffix}}/.no-driver-state")
                : Map.of();
    }

    /** The account of this process, and the account of the services that the settings of the installation name. */
    @Bean
    ProcessUser processUser(ServiceAccountProperties service) {
        return new SystemProcessUser(service.services());
    }
}
