// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.Command;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.CommandName;
import org.veridger.commandline.StandaloneCommand;

/**
 * A command whose beans come from a small context of its own, run by {@link StandaloneCommand}: the context is made when the
 * command runs, so a secret or an unknown option on the command line is refused before anything exists. It is no Spring Boot
 * application: it reads no settings file of the installation and no setting from the variables of the process.
 */
@RequiredArgsConstructor
final class SmallContextCommand implements Command {

    /** The log goes to the standard error, so that the standard output holds the answer of the command only. */
    private static final String LOGGING = "classpath:commandline-logback.xml";

    private final ServerCommand name;
    private final Set<String> options;
    private final Class<?> configuration;
    private final Class<? extends Command> command;

    @Override
    public CommandName name() {
        return name;
    }

    @Override
    public Set<String> options() {
        return options;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments, CommandCall call) {
        // the logging of Logback without a configuration writes everything, debug included, to the standard output
        LoggingSystem.get(SmallContextCommand.class.getClassLoader())
                .initialize(new LoggingInitializationContext(new StandardEnvironment()), LOGGING, null);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(CliOutput.class, call::output);
            context.register(configuration);
            context.refresh();
            context.getBean(command).run(operands, arguments, call);
        }
    }
}
