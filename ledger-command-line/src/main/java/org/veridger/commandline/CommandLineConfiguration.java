// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.util.Comparator;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.veridger.domain.rule.Deprecations;

/** The machinery of a command line in a program with an application context; {@link StandaloneCommand} makes it without one. */
@Configuration(proxyBeanMethods = false)
class CommandLineConfiguration {

    /** The messages in the language of the process and its thread. */
    @Bean
    CliMessages cliMessages(MessageSource messageSource) {
        return new CliMessages(messageSource, null);
    }

    /** The commands are not asked for here, but when a usage text is made (see {@link CliErrorTranslator}). */
    @Bean
    CliErrorTranslator cliErrorTranslator(CliMessages messages, ObjectProvider<LedgerCommand> available) {
        return new CliErrorTranslator(messages, () -> inOrder(available));
    }

    @Bean
    CliRunner cliRunner(List<LedgerCommand> available) {
        return new CliRunner(available, Deprecations.PRODUCT);
    }

    /** The names of the commands of the program, in the order of their enum (the order of the usage text). */
    private static List<CommandName> inOrder(ObjectProvider<LedgerCommand> available) {
        return available.orderedStream().map(LedgerCommand::name)
                .sorted(Comparator.comparingInt((CommandName name) -> name instanceof Enum<?> constant ? constant.ordinal() : 0))
                .toList();
    }
}
