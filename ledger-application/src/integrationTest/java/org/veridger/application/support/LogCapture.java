// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

/** The lines that a class logs at INFO and above while this is open; closing it gives the logger its level back. */
public final class LogCapture implements AutoCloseable {

    private final Logger logger;
    private final @Nullable Level previous;
    private final ListAppender<ILoggingEvent> events = new ListAppender<>();

    private LogCapture(Class<?> logged) {
        logger = (Logger) LoggerFactory.getLogger(logged);
        previous = logger.getLevel();
        events.start();
        logger.addAppender(events);
        logger.setLevel(Level.INFO);
    }

    /** Starts to keep what {@code logged} writes. */
    public static LogCapture of(Class<?> logged) {
        return new LogCapture(logged);
    }

    /** The lines written since the start or the last {@link #clear()}. */
    public List<String> lines() {
        return events.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    /** Forgets the lines written until now. */
    public void clear() {
        events.list.clear();
    }

    @Override
    public void close() {
        logger.detachAppender(events);
        logger.setLevel(previous);
        events.stop();
    }
}
