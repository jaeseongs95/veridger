// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.database;

import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.CommandLinePropertySource;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;
import org.veridger.database.driver.DriverRegisteredCondition;
import org.veridger.servertool.ServerCommand;

/**
 * {@link DriverRegisteredCondition} for the commands of the server side: the database beans exist only for a command that uses the
 * database. The first operand is the command (Boot's command line property source names the operands this way and joins them with
 * commas).
 */
public final class CliDatabaseCondition extends DriverRegisteredCondition {

    @Override
    protected boolean needsDatabase(ConditionContext context) {
        String word = operands(context).split(",", 2)[0];
        return ServerCommand.parse(word).filter(command -> !command.usesDatabase()).isEmpty();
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
