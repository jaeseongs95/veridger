// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.settings;

import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringBootExceptionReporter;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.StandardEnvironment;

/**
 * Reports a start that a settings file stopped: the file, the line and the reason, on the standard error, without a stack trace.
 * The settings are read before Spring Boot configures the logging ({@code logging.config} is one of them), and the logging of
 * that moment writes to the standard output, where a script takes the answer of a command. So the reporter configures the
 * logging itself. Registered in META-INF/spring.factories.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class UnreadableSettingsReporter implements SpringBootExceptionReporter {

    private static final String LOGGING = "classpath:settings-failure-logback.xml";

    @Override
    public boolean reportException(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof UnreadableSettingsException unreadable) {
                LoggingSystem logging = LoggingSystem.get(getClass().getClassLoader());
                logging.initialize(new LoggingInitializationContext(new StandardEnvironment()), LOGGING, null);
                Logger log = LoggerFactory.getLogger(getClass());
                log.error("{}", text(unreadable, LocaleContextHolder.getLocale()));
                return true;
            }
        }
        return false;
    }

    private static String text(UnreadableSettingsException unreadable, Locale locale) {
        // made with new: the start failed before there is a container to take a MessageSource from
        ResourceBundleMessageSource bundles = new ResourceBundleMessageSource();
        bundles.setBasename("messages/settings-file");
        bundles.setDefaultEncoding("UTF-8");
        bundles.setFallbackToSystemLocale(false);
        String why = bundles.getMessage("settings.file.problem." + unreadable.getProblem(), null, locale);
        int line = unreadable.getLine();
        int start = unreadable.getStartLine();
        String key = line == 0 ? "settings.file.unreadable"
                : start == 0 || start == line ? "settings.file.unreadable.line" : "settings.file.unreadable.lines";
        return bundles.getMessage(key,
                new Object[] { unreadable.getFile(), why, Integer.toString(line), Integer.toString(start) }, locale);
    }
}
