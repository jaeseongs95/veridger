// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;

/** The call of a program that runs its command itself: what the command takes comes from the process of the program. */
@Configuration(proxyBeanMethods = false)
public class OwnCallConfiguration {

    @Bean
    CommandCall ownCall(ConfigurableEnvironment settings, StandardInput input, CliOutput output, CliMessages messages) {
        return CommandCall.ofThisProcess(settings, input.stream(), output, messages);
    }

    /** Boot runs it when the program has started. */
    @Bean
    ApplicationRunner ownCommand(CliRunner runner, CommandCall ownCall) {
        return arguments -> runner.run(arguments, ownCall);
    }
}
