// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.slf4j.LoggerFactory;
import ch.qos.logback.classic.Logger;

/** The loggers of Logback that a test reads or changes. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Logs {

    public static Logger logger(Class<?> type) {
        return logger(type.getName());
    }

    /**
     * The logger of this name. While one thread starts the logging, SLF4J hands every other thread a stand-in that is no logger
     * of Logback. It starts the logging holding the lock of {@link LoggerFactory}, so taking that lock waits for the start.
     */
    public static Logger logger(String name) {
        synchronized (LoggerFactory.class) {
            return (Logger) LoggerFactory.getLogger(name);
        }
    }
}
