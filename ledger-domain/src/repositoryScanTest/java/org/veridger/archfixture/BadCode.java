// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archfixture;

import java.io.IOException;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.TimeZone;
import java.util.concurrent.Callable;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Deliberately bad code (negative control): each nested class does one thing that an architecture rule must refuse, so a test
 * can show for every sample that its rule finds it. {@link ClockNow} is the one that is as it should be.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class BadCode {

    public static final class MutableCounter implements IntSupplier {

        private static int counter;

        @Override
        public int getAsInt() {
            counter++;
            return counter;
        }
    }

    public static final class AmbientNow implements Supplier<Instant> {
        @Override
        public Instant get() {
            return Instant.now();
        }
    }

    public static final class AmbientLocal implements Supplier<LocalDateTime> {
        @Override
        public LocalDateTime get() {
            return LocalDateTime.now();
        }
    }

    public static final class AmbientOffset implements Supplier<LocalDateTime> {
        @Override
        public LocalDateTime get() {
            return LocalDateTime.now(ZoneOffset.UTC);
        }
    }

    /** The time of the clock it is given: no rule refuses it. */
    public static final class ClockNow implements Function<Clock, Instant> {
        @Override
        public Instant apply(Clock clock) {
            return Instant.now(clock);
        }
    }

    public static final class DefaultZone implements Supplier<ZoneId> {
        @Override
        public ZoneId get() {
            return ZoneId.systemDefault();
        }
    }

    public static final class DefaultTimeZone implements Supplier<TimeZone> {
        @Override
        public TimeZone get() {
            return TimeZone.getDefault();
        }
    }

    public static final class OldDate implements Supplier<Date> {
        @Override
        public Date get() {
            return new Date();
        }
    }

    public static final class Millis implements LongSupplier {
        @Override
        public long getAsLong() {
            return System.currentTimeMillis();
        }
    }

    public static final class Shout implements Runnable {
        @Override
        public void run() {
            System.out.println("x");
        }
    }

    /** Prints a stack trace past the logger, without a standard stream of its own. */
    public static final class Trace implements BiConsumer<Exception, PrintWriter> {
        @Override
        public void accept(Exception failure, PrintWriter target) {
            failure.printStackTrace(target);
        }
    }

    /** Hands the printing of a stack trace on as a method reference. */
    public static final class TraceReference implements Supplier<Consumer<Exception>> {
        @Override
        public Consumer<Exception> get() {
            return Exception::printStackTrace;
        }
    }

    public static final class Load implements Callable<Class<?>> {
        @Override
        public Class<?> call() throws ClassNotFoundException {
            return Class.forName("java.lang.String");
        }
    }

    public static final class Open implements Consumer<Field> {
        @Override
        public void accept(Field field) {
            field.setAccessible(true);
        }
    }

    public static final class Env implements Supplier<@Nullable String> {
        @Override
        public @Nullable String get() {
            return System.getenv("HOME");
        }
    }

    public static final class Local implements Supplier<ThreadLocal<@Nullable String>> {
        @Override
        public ThreadLocal<@Nullable String> get() {
            return new ThreadLocal<>();
        }
    }

    public static final class Run implements Callable<Process> {
        @Override
        public Process call() throws IOException {
            return new ProcessBuilder("ls").start();
        }
    }

    public static final class ExecTwoArg implements Callable<Process> {
        @Override
        public Process call() throws IOException {
            return Runtime.getRuntime().exec(new String[] {"ls"}, new String[0]);
        }
    }

    public static final class ExecThreeArg implements Callable<Process> {
        @Override
        public Process call() throws IOException {
            return Runtime.getRuntime().exec(new String[] {"ls"}, new String[0], null);
        }
    }
}
