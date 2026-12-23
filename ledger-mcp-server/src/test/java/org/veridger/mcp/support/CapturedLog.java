// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.junit.jupiter.api.parallel.Isolated;
import org.slf4j.LoggerFactory;

/**
 * What the classes named by {@link Of} log while a test runs, for a test that takes this type as a parameter. Only a test
 * class with that annotation gets one, and the annotation isolates the class.
 */
public final class CapturedLog {

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Map<Logger, @Nullable Level> levelsBefore = new LinkedHashMap<>();

    private CapturedLog(Of request) {
        appender.start();
        for (Class<?> source : request.value()) {
            Logger logger = (Logger) LoggerFactory.getLogger(source);
            levelsBefore.put(logger, logger.getLevel());
            logger.setLevel(Level.toLevel(request.level().name()));
            logger.addAppender(appender);
        }
    }

    /** The events so far, oldest first. */
    public List<ILoggingEvent> events() {
        return List.copyOf(appender.list);
    }

    /** The formatted messages so far, oldest first. */
    public List<String> messages() {
        return events().stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    private void end() {
        levelsBefore.forEach((logger, before) -> {
            logger.detachAppender(appender);
            logger.setLevel(before);
        });
        appender.stop();
    }

    /**
     * Captures the log of the given classes from the level on, for each test of the class, and puts their loggers back after
     * it. The class runs isolated, because the loggers are shared by the whole JVM.
     */
    @Isolated("changes the level and the appenders of loggers that the whole JVM shares")
    @ExtendWith(Capture.class)
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    public @interface Of {

        /** The classes whose loggers are captured. */
        Class<?>[] value();

        org.slf4j.event.Level level();
    }

    /** Starts and ends the capture around each test. */
    static final class Capture implements BeforeEachCallback, AfterEachCallback, ParameterResolver {

        private static final ExtensionContext.Namespace NAMESPACE = ExtensionContext.Namespace.create(Capture.class);

        @Override
        public void beforeEach(ExtensionContext context) {
            Of request = Objects.requireNonNull(context.getRequiredTestClass().getAnnotation(Of.class));
            context.getStore(NAMESPACE).put(CapturedLog.class, new CapturedLog(request));
        }

        @Override
        public void afterEach(ExtensionContext context) {
            capturedIn(context).end();
        }

        @Override
        public boolean supportsParameter(ParameterContext parameter, ExtensionContext context) {
            return parameter.getParameter().getType() == CapturedLog.class;
        }

        @Override
        public Object resolveParameter(ParameterContext parameter, ExtensionContext context) {
            return capturedIn(context);
        }

        private static CapturedLog capturedIn(ExtensionContext context) {
            return Objects.requireNonNull(context.getStore(NAMESPACE).get(CapturedLog.class, CapturedLog.class));
        }
    }
}
