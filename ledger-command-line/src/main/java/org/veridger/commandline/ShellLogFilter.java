// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.springframework.shell.core.NonInteractiveShellRunner;
import org.springframework.shell.core.command.DefaultCommandParser;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;

/**
 * Keeps off the loggers of Spring Shell that write the command line with its values, at every level and whatever the settings of
 * the logging say. A level cannot do this: a user can set the level of any logger by its name.
 */
final class ShellLogFilter extends TurboFilter {

    private static final Set<String> WRITE_THE_LINE =
            Set.of(DefaultCommandParser.class.getName(), NonInteractiveShellRunner.class.getName());

    /** Adds the filter to the logging of this process unless it is there; a new start of the logging removes it. */
    static void install() {
        if (LoggerFactory.getILoggerFactory() instanceof LoggerContext context
                && context.getTurboFilterList().stream().noneMatch(ShellLogFilter.class::isInstance)) {
            var filter = new ShellLogFilter();
            filter.start();
            context.addTurboFilter(filter);
        }
    }

    @Override
    public FilterReply decide(@Nullable Marker marker, Logger logger, @Nullable Level level, @Nullable String format,
            Object @Nullable [] params, @Nullable Throwable thrown) {
        return WRITE_THE_LINE.contains(logger.getName()) ? FilterReply.DENY : FilterReply.NEUTRAL;
    }
}
