// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.veridger.files.ProcessTree;

/**
 * The processes that a test started, with what they started themselves. Closing it ends every one of them and waits until it is
 * gone, and fails the test with the id and the command of one that still runs. A test holds it in a try-with-resources block, or
 * closes it after each test, so that it is closed before the temporary folder of the test is deleted.
 *
 * <p>Where the system hands the child of an ended process to another one, such a child can only be found while its parent runs.
 * So the trees of the started processes are read again and again while they run.
 */
public final class ChildProcesses implements AutoCloseable {

    /** The pause between two readings of the trees, in milliseconds. */
    private static final long SAMPLE_MILLIS = 50;

    private final ProcessTree tree = ProcessTree.empty();
    private final Map<Long, List<String>> commands = new HashMap<>();
    private @Nullable ScheduledExecutorService sampler;

    /**
     * For a program whose children are meant to go on after it, as a client that starts the resident program: nothing when it
     * has ended, and everything it started as well when it still runs.
     */
    public static void endIfRunning(Process process) {
        if (process.isAlive()) {
            try (ChildProcesses hung = new ChildProcesses()) {
                hung.track(process);
            }
        }
    }

    /** Starts the process of {@code builder} and ends it with this. */
    public Process start(ProcessBuilder builder) throws IOException {
        Process process = builder.start();
        synchronized (tree) {
            commands.put(process.pid(), List.copyOf(builder.command()));
        }
        return track(process);
    }

    /** Ends a process that the test started in another way with this. */
    public <P extends Process> P track(P process) {
        synchronized (tree) {
            tree.add(process);
        }
        sample();
        return process;
    }

    /** Ends a process that the test knows of, such as one that wrote its id into a file, with this. */
    public void track(ProcessHandle handle) {
        synchronized (tree) {
            tree.add(handle);
        }
        sample();
    }

    /** As {@link #track(ProcessHandle)} for the process of an id; a process that has ended already needs nothing. */
    public void track(long pid) {
        ProcessHandle.of(pid).ifPresent(this::track);
    }

    /** Starts the readings with the first process; a test may track one from a thread of its own. */
    private synchronized void sample() {
        if (sampler == null) {
            sampler = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("child-processes").factory());
            sampler.scheduleWithFixedDelay(() -> {
                synchronized (tree) {
                    tree.look();
                }
            }, 0, SAMPLE_MILLIS, TimeUnit.MILLISECONDS);
        }
    }

    /**
     * Ends the processes and then deletes the files and folders, trying again while something is still held: where an open file
     * cannot be deleted, that is how a test sees that an ended process has let it go. A link is deleted, not followed.
     */
    public void release(Path... paths) throws IOException, InterruptedException {
        close();
        for (Path path : paths) {
            AtomicReference<@Nullable IOException> refused = new AtomicReference<>();
            if (!Waits.until(Waits.STUCK, () -> {
                try {
                    delete(path);
                    return true;
                } catch (NoSuchFileException gone) {
                    return true;
                } catch (IOException held) {
                    refused.set(held);
                    return false;
                }
            })) {
                throw new AssertionError("still cannot be deleted: " + path, refused.get());
            }
        }
    }

    private static void delete(Path path) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attributes.isDirectory() && !attributes.isOther()) {
            try (DirectoryStream<Path> children = Files.newDirectoryStream(path)) {
                for (Path child : children) {
                    delete(child);
                }
            }
        }
        Files.delete(path);
    }

    /** Ends every process and waits until it is gone; a process that still runs fails the test. */
    @Override
    public synchronized void close() {
        if (sampler != null) {
            sampler.close();
            sampler = null;
        }
        List<ProcessHandle> left;
        synchronized (tree) {
            left = tree.end(Duration.ZERO, Waits.STUCK);
        }
        if (!left.isEmpty()) {
            throw new AssertionError("processes of the test are still running:\n"
                    + left.stream().map(this::describe).collect(Collectors.joining("\n")));
        }
    }

    /** The id of the process, its program, its command line where the host tells it, and the command the test started it with. */
    private String describe(ProcessHandle process) {
        StringBuilder text = new StringBuilder(ProcessTree.describe(List.of(process)));
        process.info().commandLine().or(() -> Optional.ofNullable(commandLineOfJvm(process.pid())))
                .ifPresent(line -> text.append(", command line: ").append(line));
        List<String> command = commands.get(process.pid());
        if (command != null) {
            text.append(", started as ").append(command);
        }
        return text.toString();
    }

    /** What the JDK's {@code jcmd} tells of a running JVM, for hosts that give no command line; null for another program. */
    private static @Nullable String commandLineOfJvm(long pid) {
        try {
            Path out = Files.createTempFile("jcmd-", ".txt");
            try (ChildProcesses jcmd = new ChildProcesses()) {
                Process asked = jcmd.start(new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "jcmd").toString(),
                        Long.toString(pid), "VM.command_line").redirectErrorStream(true).redirectOutput(out.toFile()));
                if (!asked.waitFor(Waits.STUCK) || asked.exitValue() != 0) {
                    return null;
                }
                String told = Files.readString(out, Charset.forName(System.getProperty("native.encoding"))).lines()
                        .filter(line -> line.startsWith("jvm_args:") || line.startsWith("java_command:"))
                        .collect(Collectors.joining("; "));
                return told.isEmpty() ? null : told;
            } finally {
                Files.deleteIfExists(out);
            }
        } catch (IOException unknown) {
            return null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }
    }
}
