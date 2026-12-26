// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archfixture;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.JvmZone;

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

    public static final class Local implements Supplier<ThreadLocal<@Nullable String>> {
        @Override
        public ThreadLocal<@Nullable String> get() {
            return new ThreadLocal<>();
        }
    }

    public static final class Virtual implements Supplier<Thread> {
        @Override
        public Thread get() {
            return Thread.ofVirtual().unstarted(() -> { });
        }
    }

    public static final class VirtualPool implements Supplier<ExecutorService> {
        @Override
        public ExecutorService get() {
            return Executors.newVirtualThreadPerTaskExecutor();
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

    /** Names a class of Lombok, which no runtime class path has. */
    public static final class NeedsLombok implements Supplier<Class<?>> {
        @Override
        public Class<?> get() {
            return NoArgsConstructor.class;
        }
    }

    public static final class AsksForViews implements Function<FileSystem, Set<String>> {
        @Override
        public Set<String> apply(FileSystem files) {
            return files.supportedFileAttributeViews();
        }
    }

    public static final class WritesAMode implements Supplier<Set<PosixFilePermission>> {
        @Override
        public Set<PosixFilePermission> get() {
            return PosixFilePermissions.fromString("rw-------");
        }
    }

    public static final class ReadsPermissions implements ThrowingFunction<Path, Set<PosixFilePermission>> {
        @Override
        public Set<PosixFilePermission> apply(Path file) throws IOException {
            return Files.getPosixFilePermissions(file);
        }
    }

    /** What a file operation is to a sample. */
    @FunctionalInterface
    interface ThrowingFunction<T, R> {
        R apply(T given) throws IOException;
    }

    /** A program that starts in the zone of the host. */
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class HostZoneProgram {
        static void main(String[] arguments) {
            throw new UnsupportedOperationException(String.join(" ", arguments));
        }
    }

    /** A program that starts in UTC. */
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class UtcProgram {
        static void main(String[] arguments) {
            JvmZone.pinUtc();
            throw new UnsupportedOperationException(String.join(" ", arguments));
        }
    }
}
