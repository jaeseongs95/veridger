// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.Configurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.core.ConsoleAppender;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Direct unit tests for {@link HookLoggingSystem} covering programmatic Logback console attachment,
 * {@link HookLoggingSystem.LogbackConfigurator}, relaxed env/property level resolution, precedence ordering, and
 * lazy pattern encoder initialization.
 */
@VeridgerKind("UNIT")
@Isolated("changes the root logger of the shared Logback context of the JVM")
class HookLoggingSystemUnitTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1921")
    @Test
    @DisplayName("HKS-LOG-01 LogbackConfigurator attaches lazy CONSOLE appender and encodes log events")
    void configuratorAttachesConsoleAndLazyEncoderFormatsEvent() {
        LoggerContext isolated = new LoggerContext();
        try {
            HookLoggingSystem.LogbackConfigurator configurator = new HookLoggingSystem.LogbackConfigurator();
            assertThat(configurator.configure(isolated))
                    .isEqualTo(Configurator.ExecutionStatus.DO_NOT_INVOKE_NEXT_IF_ANY);

            Logger root = isolated.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
            assertThat(root.getLevel()).isEqualTo(Level.WARN);
            assertThat(root.getAppender("CONSOLE")).isInstanceOf(ConsoleAppender.class);

            ConsoleAppender<ILoggingEvent> appender = (ConsoleAppender<ILoggingEvent>) root.getAppender("CONSOLE");
            assertThat(appender.getTarget()).as("the log never goes to stdout, the answer to the host").isEqualTo("System.err");
            assertThat(appender.getEncoder().headerBytes()).isNull();
            assertThat(appender.getEncoder().footerBytes()).isNull();

            LoggingEvent event = new LoggingEvent("fqcn", isolated.getLogger("org.veridger.hook.Test"),
                    Level.WARN, "lazy encoder probe", null, null);
            byte[] encoded = appender.getEncoder().encode(event);
            String rendered = StandardCharsets.UTF_8.decode(java.nio.ByteBuffer.wrap(encoded)).toString();
            assertThat(rendered).contains("WARN").contains("lazy encoder probe");
            // Second encode reuses initialized delegate
            assertThat(appender.getEncoder().encode(event)).isNotEmpty();
        } finally {
            isolated.stop();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1920")
    @Test
    @DisplayName("HKS-LOG-02 initialize attaches console if absent and applies logging.level.* and LOGGING_LEVEL_* in precedence order")
    void initializeAppliesLevelsAndPrecedence() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        Level savedRoot = root.getLevel();
        try {
            // Exercise both paths: when CONSOLE is missing and when CONSOLE already exists
            root.detachAppender("CONSOLE");

            Map<String, Object> highPrecedence = new LinkedHashMap<>();
            highPrecedence.put("logging.level.org.veridger.hook.sample", "ERROR");
            highPrecedence.put("unrelated.key", "ignored");

            Map<String, Object> lowPrecedence = new LinkedHashMap<>();
            lowPrecedence.put("logging.level.root", "INFO");
            lowPrecedence.put("logging.level.org.veridger.hook.sample", "TRACE");
            lowPrecedence.put("LOGGING_LEVEL_ORG_VERIDGER_HOOK_ENVTEST", "DEBUG");

            MutablePropertySources sources = new MutablePropertySources();
            sources.addLast(new PropertySource<>("nonEnumerable", new Object()) {
                @Override
                public @Nullable Object getProperty(String name) {
                    return null;
                }
            });
            // a listed setting without a value, which a map source cannot hold
            sources.addLast(new EnumerablePropertySource<>("nullValue", new Object()) {
                @Override
                public String[] getPropertyNames() {
                    return new String[] {"logging.level.org.veridger.hook.nullval"};
                }

                @Override
                public @Nullable Object getProperty(String name) {
                    return null;
                }
            });
            sources.addLast(new MapPropertySource("high", highPrecedence));
            sources.addLast(new MapPropertySource("low", lowPrecedence));

            HookLoggingSystem.initialize(sources);
            assertThat(root.getAppender("CONSOLE")).isNotNull();
            assertThat(root.getLevel()).isEqualTo(Level.INFO);
            assertThat(context.getLogger("org.veridger.hook.sample").getLevel()).isEqualTo(Level.ERROR);
            assertThat(context.getLogger("org.veridger.hook.envtest").getLevel()).isEqualTo(Level.DEBUG);

            // Second call takes the fast path (CONSOLE already attached); the level is matched in any case
            MutablePropertySources rootOnly = new MutablePropertySources();
            rootOnly.addLast(new MapPropertySource("rootOnly", Map.of("logging.level.root", " debug ")));
            HookLoggingSystem.initialize(rootOnly);
            assertThat(root.getLevel()).isEqualTo(Level.DEBUG);
        } finally {
            root.setLevel(savedRoot);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6799")
    @Test
    @DisplayName("HKS-LOG-03 the level of the environment variable LOGGING_LEVEL_<LOGGER>, as the system environment source holds it, applies to that logger")
    void levelFromTheEnvironmentApplies() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        Logger target = context.getLogger("org.veridger.hook.envsource");
        Level saved = target.getLevel();
        try {
            MutablePropertySources sources = new MutablePropertySources();
            sources.addLast(new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                    Map.of("LOGGING_LEVEL_ORG_VERIDGER_HOOK_ENVSOURCE", "TRACE", "PATH", "/bin")));

            HookLoggingSystem.initialize(sources);

            assertThat(target.getLevel()).isEqualTo(Level.TRACE);
        } finally {
            target.setLevel(saved);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6800")
    @ParameterizedTest
    @ValueSource(strings = {"VERBOSE", "", "WARNING", "FATAL"})
    @DisplayName("HKS-LOG-04 a level setting whose value is not a log level stops the start with an error that names the setting, its value and the accepted levels, and changes no level, not even the valid settings of the same start")
    void invalidLevelIsRefused(String value) {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        Logger valid = context.getLogger("org.veridger.hook.validsetting");
        Level saved = valid.getLevel();
        try {
            MutablePropertySources sources = new MutablePropertySources();
            sources.addLast(new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                    Map.of("LOGGING_LEVEL_ORG_VERIDGER_HOOK", value)));
            sources.addLast(new MapPropertySource("lower", Map.of("logging.level.org.veridger.hook.validsetting", "ERROR")));

            assertThatThrownBy(() -> HookLoggingSystem.initialize(sources))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("LOGGING_LEVEL_ORG_VERIDGER_HOOK")
                    .hasMessageContaining("'" + value + "'")
                    .hasMessageContaining("TRACE, DEBUG, INFO, WARN, ERROR, OFF, ALL");
            assertThat(valid.getLevel()).as("no level is applied when one setting is refused").isEqualTo(saved);
        } finally {
            valid.setLevel(saved);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6801")
    @Test
    @DisplayName("HKS-LOG-05 the console appender lays out a log line exactly by LOG_PATTERN of HookLoggingSystem, the one definition of the pattern")
    void lineLayoutComesFromThePatternConstant() {
        LoggerContext isolated = new LoggerContext();
        PatternLayoutEncoder reference = new PatternLayoutEncoder();
        try {
            new HookLoggingSystem.LogbackConfigurator().configure(isolated);
            ConsoleAppender<ILoggingEvent> appender = (ConsoleAppender<ILoggingEvent>) isolated
                    .getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).getAppender(HookLoggingSystem.CONSOLE_APPENDER);
            reference.setContext(isolated);
            reference.setPattern(HookLoggingSystem.LOG_PATTERN);
            reference.setCharset(StandardCharsets.UTF_8);
            reference.start();
            LoggingEvent event = new LoggingEvent("fqcn", isolated.getLogger("org.veridger.hook.layout"), Level.ERROR,
                    "layout probe ä", null, null);
            event.setTimeStamp(1_700_000_000_123L);

            assertThat(utf8(appender.getEncoder().encode(event)))
                    .isEqualTo(utf8(reference.encode(event)))
                    .contains("ERROR", "org.veridger.hook.layout", "layout probe ä");
        } finally {
            reference.stop();
            isolated.stop();
        }
    }

    private static String utf8(byte[] bytes) {
        return StandardCharsets.UTF_8.decode(java.nio.ByteBuffer.wrap(bytes)).toString();
    }
}
