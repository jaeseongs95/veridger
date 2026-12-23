// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.database;

import java.util.List;
import org.veridger.cli.CliCommand;
import org.veridger.database.driver.DriverRegisteredCondition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.CommandLinePropertySource;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;

/**
 * {@link DriverRegisteredCondition} for the command line tool: the database beans exist only for a command that uses the
 * database. The first operand is the command (Boot's command line property source names the operands this way), and the ones
 * after it are given to the command, which may use the database for some of them only. The source joins the operands with commas,
 * so an operand that holds a comma arrives here in parts.
 */
public final class CliDatabaseCondition extends DriverRegisteredCondition {

    @Override
    protected boolean needsDatabase(ConditionContext context) {
        List<String> words = List.of(operands(context).split(",", -1));
        List<String> operands = words.subList(1, words.size());
        return CliCommand.parse(words.getFirst()).filter(command -> !command.usesDatabase(operands)).isEmpty();
    }

    /**
     * The operands as they were given: read from the property sources without resolving placeholders, because an operand may
     * hold {@code ${...}} as text (a name or a description of a code) and {@code Environment#getProperty} would refuse it as an
     * unresolvable placeholder.
     */
    private static String operands(ConditionContext context) {
        if (context.getEnvironment() instanceof ConfigurableEnvironment environment) {
            for (PropertySource<?> source : environment.getPropertySources()) {
                Object operands = source.getProperty(CommandLinePropertySource.DEFAULT_NON_OPTION_ARGS_PROPERTY_NAME);
                if (operands != null) {
                    return operands.toString();
                }
            }
        }
        return "";
    }
}
