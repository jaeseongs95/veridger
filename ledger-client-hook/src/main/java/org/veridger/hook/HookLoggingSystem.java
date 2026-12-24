// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.Configurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.encoder.EncoderBase;
import ch.qos.logback.core.spi.ContextAwareBase;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;

/**
 * The one logging configuration of the resident hook program: a stderr {@code ConsoleAppender} with {@link #LOG_PATTERN} in
 * UTF-8 and the root level {@code WARN}. There is no Logback or Spring Boot configuration file: {@code Main} starts the
 * program without the logging listener of Spring Boot and, in the packaged jar, without {@code SpringApplication}, so a
 * {@code logback-spring.xml} would never be read, and Joran XML, the {@code java.xml} SAX parsers and Logback's pattern
 * compiler are not loaded unless a log record is actually emitted.
 *
 * <p>The levels come from {@code logging.level.<logger>} and, because the program is started by the light client, which
 * cannot hand it system properties, from the environment variables {@code LOGGING_LEVEL_<LOGGER>}. A value that is not a
 * level of Logback ({@code TRACE}, {@code DEBUG}, {@code INFO}, {@code WARN}, {@code ERROR}, {@code OFF}, {@code ALL}, in any
 * case) stops the start with an {@link IllegalStateException} that names the setting, before any level is changed.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class HookLoggingSystem {

    /** The layout of every log line of the resident program; nothing else defines it. */
    static final String LOG_PATTERN = "%d{yyyy-MM-dd'T'HH:mm:ss.SSSXXX} %-5level %logger{36} - %msg%n";
    static final String CONSOLE_APPENDER = "CONSOLE";
    static final String STDERR_TARGET = "System.err";
    private static final String LEVEL_PREFIX = "logging.level.";
    private static final String ROOT_SUFFIX = "root";
    private static final String LEVEL_VARIABLE_PREFIX = "LOGGING_LEVEL_";
    private static final String ACCEPTED_LEVELS = "TRACE, DEBUG, INFO, WARN, ERROR, OFF, ALL";

    /**
     * Attaches the console appender when the context has none and applies the levels of {@code sources}.
     *
     * @throws IllegalStateException when a level setting holds a value that is not a level; no level is changed then
     */
    static void initialize(MutablePropertySources sources) {
        List<LevelSetting> settings = levelSettings(sources);
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        if (root.getAppender(CONSOLE_APPENDER) == null) {
            context.stop();
            context.reset();
            attachConsole(context);
        }
        for (LevelSetting setting : settings) {
            Logger target = ROOT_SUFFIX.equalsIgnoreCase(setting.logger()) ? root : context.getLogger(setting.logger());
            target.setLevel(setting.level());
        }
    }

    private static void attachConsole(LoggerContext context) {
        LazyPatternEncoder encoder = new LazyPatternEncoder(context);
        encoder.start();
        ConsoleAppender<ILoggingEvent> appender = new ConsoleAppender<>();
        appender.setContext(context);
        appender.setName(CONSOLE_APPENDER);
        appender.setTarget(STDERR_TARGET);
        appender.setEncoder(encoder);
        appender.start();
        Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        root.setLevel(Level.WARN);
        root.addAppender(appender);
    }

    /**
     * Logback {@link Configurator} registered inside the packaged AOT jar so first-touch logging setup installs the
     * lazy stderr appender directly instead of scanning every nested jar for XML files and running BasicConfigurator.
     */
    @NoArgsConstructor
    public static final class LogbackConfigurator extends ContextAwareBase implements Configurator {

        @Override
        public ExecutionStatus configure(LoggerContext context) {
            attachConsole(context);
            return ExecutionStatus.DO_NOT_INVOKE_NEXT_IF_ANY;
        }
    }

    /** One level setting of one logger, as read from a property source. */
    private record LevelSetting(String logger, Level level) {}

    /**
     * The level settings of {@code sources}, from the lowest precedence to the highest, so that applying them in order lets a
     * {@code -D} system property win; every value is checked before any is applied.
     */
    private static List<LevelSetting> levelSettings(MutablePropertySources sources) {
        List<PropertySource<?>> ordered = new ArrayList<>();
        for (PropertySource<?> source : sources) {
            ordered.add(source);
        }
        List<LevelSetting> settings = new ArrayList<>();
        for (int i = ordered.size() - 1; i >= 0; i--) {
            if (!(ordered.get(i) instanceof EnumerablePropertySource<?> enumerable)) {
                continue;
            }
            for (String name : enumerable.getPropertyNames()) {
                String loggerName = loggerOf(name);
                if (loggerName == null) {
                    continue;
                }
                Object raw = enumerable.getProperty(name);
                if (raw == null) {
                    continue;
                }
                settings.add(new LevelSetting(loggerName, levelOf(name, enumerable.getName(), raw.toString())));
            }
        }
        return settings;
    }

    /** The Logback level that {@code value} names; anything else is refused with the setting and the accepted values. */
    private static Level levelOf(String setting, String source, String value) {
        Level level = Level.toLevel(value, null);
        if (level == null) {
            throw new IllegalStateException("The logging setting " + setting + " (" + source + ") has the value '" + value
                    + "', which is not a log level; accepted (in any case): " + ACCEPTED_LEVELS);
        }
        return level;
    }

    /**
     * The logger a setting names: {@code logging.level.<logger>}, or the environment variable {@code LOGGING_LEVEL_<LOGGER>}
     * (relaxed binding: upper case, dots as underscores; package names have no underscore), or {@code null}.
     */
    private static @Nullable String loggerOf(String name) {
        if (name.startsWith(LEVEL_PREFIX)) {
            return name.substring(LEVEL_PREFIX.length());
        }
        if (name.startsWith(LEVEL_VARIABLE_PREFIX)) {
            return name.substring(LEVEL_VARIABLE_PREFIX.length()).toLowerCase(Locale.ROOT).replace('_', '.');
        }
        return null;
    }

    @RequiredArgsConstructor
    private static final class LazyPatternEncoder extends EncoderBase<ILoggingEvent> {

        private final LoggerContext loggerContext;
        private @Nullable PatternLayoutEncoder delegate;

        @Override
        public byte @Nullable [] headerBytes() {
            return null;
        }

        @Override
        public byte[] encode(ILoggingEvent event) {
            return initialized().encode(event);
        }

        @Override
        public byte @Nullable [] footerBytes() {
            return null;
        }

        private synchronized PatternLayoutEncoder initialized() {
            if (delegate == null) {
                PatternLayoutEncoder created = new PatternLayoutEncoder();
                created.setContext(loggerContext);
                created.setPattern(LOG_PATTERN);
                created.setCharset(StandardCharsets.UTF_8);
                created.start();
                delegate = created;
            }
            return delegate;
        }
    }
}
