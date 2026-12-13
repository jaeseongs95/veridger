// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Finds and runs the headless Chrome, Chromium or Edge of the script tests of the admin web.
 *
 * <p>The browser is looked up in a fixed list of the operating system the tests run on: absolute local paths only (a drive
 * letter and backslashes on Windows, a slash first elsewhere), so that no entry is resolved against the current drive or
 * folder. A run always ends with the whole process tree of the browser stopped and its profile removed, also when it
 * fails, times out or is interrupted; the first failure is the one reported.
 *
 * <p>On Windows a child keeps the id of its parent after the parent has ended, so the processes of the tree are found by
 * reading the children of each stopped one once it has ended. Elsewhere a child whose parent ends is handed to another
 * process and is no longer a child of anything the run knows; there the browser is started in a process group of its own
 * (a new session, through {@code setsid}, or through {@code perl} where there is no {@code setsid}), every process it
 * starts is in that group unless it leaves it, and every process of the group is stopped until none is left in it.
 */
public final class HeadlessBrowser {

    private static final List<String> WINDOWS = List.of(
            "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
            "C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe",
            "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe",
            "C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe");
    private static final List<String> POSIX = List.of("/usr/bin/google-chrome", "/usr/bin/google-chrome-stable",
            "/usr/bin/chromium", "/usr/bin/chromium-browser", "/snap/bin/chromium",
            "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome");
    private static final Set<String> RESERVED_WINDOWS_NAMES = Set.of("CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3",
            "COM4", "COM5", "COM6", "COM7", "COM8", "COM9", "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8",
            "LPT9");
    private static final String WINDOWS_NAME_REFUSED = "<>:\"/\\|?*";
    private static final Duration GRACE = Duration.ofSeconds(30);
    private static final int STOP_ROUNDS = 100;
    /** The programs that start a command as the first process of a new process group, in the order they are tried. */
    private static final List<List<String>> GROUP_STARTERS = List.of(
            List.of("/usr/bin/setsid", "--"),
            List.of("/bin/setsid", "--"),
            List.of("/usr/bin/perl", "-e", "setpgrp(0, 0) or die \"setpgrp: $!\\n\"; exec { $ARGV[0] } @ARGV; "
                    + "die \"exec $ARGV[0]: $!\\n\";", "--"));
    private static final Duration GROUP_POLL = Duration.ofMillis(50);

    private HeadlessBrowser() {}

    /** The browser of this machine; fails (the tests are not skipped) when there is none. */
    public static String executable() {
        boolean windows = windowsPaths();
        return choose(windows, candidates(windows), candidate -> Files.isExecutable(Path.of(candidate)))
                .orElseThrow(() -> new AssertionError("no Chrome, Chromium or Edge at " + candidates(windows)
                        + ": the script tests of the admin web need one"));
    }

    /**
     * Whether paths of this machine are written as on Windows (a backslash between names), which picks the list of
     * candidates and the way they are read; the default file system says it, no name of the system is read.
     */
    static boolean windowsPaths() {
        return "\\".equals(FileSystems.getDefault().getSeparator());
    }

    static List<String> candidates(boolean windows) {
        return windows ? WINDOWS : POSIX;
    }

    /** The first candidate that can be run; a candidate that is not an absolute local path of the system is an error. */
    static Optional<String> choose(boolean windows, List<String> candidates, Predicate<String> executable) {
        for (String candidate : candidates) {
            if (!isAbsoluteFor(windows, candidate)) {
                throw new IllegalArgumentException("not an absolute local path: " + candidate);
            }
        }
        return candidates.stream().filter(executable).findFirst();
    }

    /**
     * Whether the text is an absolute local path of the system, read as text (not resolved): on Windows a drive letter, a
     * colon, a backslash and names separated by single backslashes; elsewhere a slash and names separated by single slashes.
     * A name is never empty, {@code .} or {@code ..}; on Windows it holds no character a file name cannot hold and is no
     * reserved device name, so shares, device paths, drive-relative and folder-relative paths are all refused.
     */
    static boolean isAbsoluteFor(boolean windows, String candidate) {
        if (candidate == null || candidate.indexOf('\0') >= 0) {
            return false;
        }
        if (windows) {
            if (candidate.length() < 4 || !isAsciiLetter(candidate.charAt(0)) || candidate.charAt(1) != ':'
                    || candidate.charAt(2) != '\\') {
                return false;
            }
            for (String name : candidate.substring(3).split("\\\\", -1)) {
                if (!isWindowsName(name)) {
                    return false;
                }
            }
            return true;
        }
        if (candidate.length() < 2 || candidate.charAt(0) != '/' || candidate.indexOf('\\') >= 0) {
            return false;
        }
        for (String name : candidate.substring(1).split("/", -1)) {
            if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    private static boolean isWindowsName(String name) {
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < ' ' || WINDOWS_NAME_REFUSED.indexOf(c) >= 0) {
                return false;
            }
        }
        int dot = name.indexOf('.');
        String stem = (dot < 0 ? name : name.substring(0, dot)).strip().toUpperCase(Locale.ROOT);
        return !RESERVED_WINDOWS_NAMES.contains(stem);
    }

    /**
     * Runs the browser (no shell: the command is a list) with its output in {@code out} and {@code err}, and waits at most
     * {@code timeout}. Whatever the outcome, every process of its tree is stopped and waited for, then {@code profile} is
     * removed; a failure of that clean-up is added to the failure of the run, or thrown when the run passed. Outside Windows
     * the browser is the first process of a process group of its own, and the whole group is stopped as well.
     */
    public static void run(List<String> command, Path out, Path err, Path profile, Duration timeout)
            throws IOException, InterruptedException {
        boolean windows = windowsPaths();
        List<String> started = windows ? command
                : inGroupOfItsOwn(command, candidate -> Files.isExecutable(Path.of(candidate)));
        run(started, !windows, out, err, profile, timeout);
    }

    /**
     * The command that starts {@code command} as the first process of a new process group, whose id is then the id of that
     * process: the first starter that can be run, followed by the command. Neither starter makes a new process to run the
     * command in when the process it is started as does not lead a group already, which no child of the JVM does.
     */
    static List<String> inGroupOfItsOwn(List<String> command, Predicate<String> executable) {
        for (List<String> starter : GROUP_STARTERS) {
            if (executable.test(starter.getFirst())) {
                List<String> started = new ArrayList<>(starter);
                started.addAll(command);
                return List.copyOf(started);
            }
        }
        throw new AssertionError("neither setsid nor perl at " + GROUP_STARTERS.stream().map(List::getFirst).toList()
                + ": the browser of the script tests is started in a process group of its own, so that the processes it "
                + "leaves behind can be stopped");
    }

    static List<List<String>> groupStarters() {
        return GROUP_STARTERS;
    }

    /**
     * Runs {@code started}; when {@code ownGroup} is true it starts its command as the first process of a process group of
     * its own (see {@link #inGroupOfItsOwn}), and the group whose id is the id of the started process is stopped after the
     * tree.
     */
    static void run(List<String> started, boolean ownGroup, Path out, Path err, Path profile, Duration timeout)
            throws IOException, InterruptedException {
        Tree tree = new Tree(Instant::now);
        long group = 0;
        Throwable failure = null;
        try {
            Process process = new ProcessBuilder(started).redirectOutput(out.toFile()).redirectError(err.toFile()).start();
            tree.add(process.toHandle());
            group = ownGroup ? process.pid() : 0;
            long deadline = System.nanoTime() + timeout.toNanos();
            while (!process.waitFor(50, TimeUnit.MILLISECONDS)) {
                process.descendants().forEach(tree::add);
                if (System.nanoTime() > deadline) {
                    throw new AssertionError("the browser did not finish within " + timeout.toSeconds() + " seconds");
                }
            }
            // The helpers of the browser outlive it for a moment and close the files of the profile; they may end on their own.
            for (ProcessHandle helper : tree.handles()) {
                if (isLive(helper)) {
                    helper.onExit().completeOnTimeout(helper, GRACE.toSeconds(), TimeUnit.SECONDS).join();
                }
            }
        } catch (IOException | InterruptedException | AssertionError thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            IOException cleanUpFailure = null;
            if (group > 0) {
                try {
                    stopGroup(group);
                } catch (IOException e) {
                    cleanUpFailure = recordCleanup(cleanUpFailure, e);
                }
            }
            try {
                stop(tree, GRACE);
            } catch (IOException e) {
                cleanUpFailure = recordCleanup(cleanUpFailure, e);
            }
            try {
                if (Files.exists(profile, LinkOption.NOFOLLOW_LINKS)) {
                    deleteTree(profile);
                }
            } catch (IOException e) {
                cleanUpFailure = recordCleanup(cleanUpFailure, e);
            }
            if (cleanUpFailure != null) {
                if (failure == null) {
                    throw cleanUpFailure;
                }
                failure.addSuppressed(cleanUpFailure);
            }
        }
    }

    /**
     * Stops every process of the process group {@code group}: sends the kill signal to every process the group holds, and
     * again after a moment while the group still holds one, until it holds none or {@link #GRACE} has passed. The group
     * holds every process of the run that did not leave it, also one whose parent has ended and that no longer is a child
     * of the run. A process may start a child after it was listed and before the signal reached it; the child is in the
     * group and the next signal reaches it, and a process that was stopped starts no other, so the group empties. A
     * process that has ended is left in the group until its new parent collects it, which the system does at once. Waiting
     * is not interrupted: the group is stopped also when the run was interrupted.
     */
    static void stopGroup(long group) throws IOException {
        boolean interrupted = false;
        long deadline = System.nanoTime() + GRACE.toNanos();
        try {
            while (Signals.groupHasProcesses(group)) {
                if (System.nanoTime() > deadline) {
                    throw new IOException("the process group " + group + " of the browser still held processes "
                            + GRACE.toSeconds() + " seconds after it was first stopped");
                }
                Signals.killGroup(group);
                // A pause is skipped while the thread is interrupted, so the interruption is taken off first.
                interrupted |= Thread.interrupted();
                LockSupport.parkNanos(GROUP_POLL.toNanos());
                interrupted |= Thread.interrupted();
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Stops every process of the tree and waits, for at most {@code grace} in each round, until each is seen to end; then
     * reads which children each process that ended has and stops those too, until a round finds none. A process may start
     * a child after the tree was read and before it is stopped itself, and on Windows such a child outlives its stopped
     * parent and keeps open what it inherited, the output files of the run among them; a process that has ended starts no
     * other, so reading its children once, after it ended, finds the last ones. The children of a process are read only
     * once, and only against the moment that process itself was seen to end: a child whose start comes after that moment
     * belongs to another process that was given the same id, and is left alone. A process still alive when the grace has
     * passed is not stopped: the stop fails and names it.
     */
    static void stop(Tree tree, Duration grace) throws IOException {
        List<ProcessHandle> found = tree.handles();
        List<ProcessHandle> alive = new ArrayList<>();
        for (int round = 0; !found.isEmpty(); round++) {
            if (round == STOP_ROUNDS) {
                throw new IOException("the browser still started processes after " + STOP_ROUNDS + " rounds of stopping its "
                        + "tree: " + found);
            }
            found.forEach(ProcessHandle::destroyForcibly);
            long deadline = System.nanoTime() + grace.toNanos();
            List<ProcessHandle> next = new ArrayList<>();
            for (ProcessHandle handle : found) {
                long left = Math.max(0, deadline - System.nanoTime());
                Instant ended = tree.end(handle).completeOnTimeout(null, left, TimeUnit.NANOSECONDS).join();
                if (ended == null) {
                    if (isZombieOrDead(handle.pid())) {
                        ended = Instant.now();
                    } else {
                        alive.add(handle);
                        continue;
                    }
                }
                Instant endedAt = ended;
                handle.descendants().filter(child -> !tree.contains(child))
                        .filter(child -> child.info().startInstant().map(start -> !start.isAfter(endedAt)).orElse(false))
                        .forEach(child -> {
                            tree.add(child);
                            next.add(child);
                        });
            }
            found = next;
        }
        if (!alive.isEmpty()) {
            throw new IOException("processes of the browser were still alive " + grace.toSeconds() + " seconds after they "
                    + "were stopped: " + alive);
        }
    }

    /**
     * The processes of a run, each with the moment it was seen to end: the clock is read when the process ends (when the
     * system reports it, not when the run looks), so the moment is not later than needed, also for a process that ends
     * while the run waits for another. A process added after it ended is seen to end when it is added. Used by the thread of
     * the run only; the clock is read by the thread that reports an end.
     */
    static final class Tree {

        private final Supplier<Instant> clock;
        private final Map<ProcessHandle, CompletableFuture<Instant>> ends = new LinkedHashMap<>();

        Tree(Supplier<Instant> clock) {
            this.clock = clock;
        }

        /** Adds the process (once) and starts watching for its end. */
        void add(ProcessHandle handle) {
            ends.computeIfAbsent(handle, added -> added.onExit().thenApply(ended -> clock.get()));
        }

        boolean contains(ProcessHandle handle) {
            return ends.containsKey(handle);
        }

        /** The processes in the order they were added. */
        List<ProcessHandle> handles() {
            return List.copyOf(ends.keySet());
        }

        /** The moment the process was seen to end, once it has. */
        private CompletableFuture<Instant> end(ProcessHandle handle) {
            return ends.get(handle);
        }
    }

    /**
     * Removes a folder of the browser and what it holds. A link (a symbolic link, or on Windows any other reparse point such
     * as an NTFS junction, which the file system reports as "other") is removed as a link: never followed, its target and
     * its access list are left as they are. On Windows the browser gives its cache folders an access list for its sandboxed
     * network process only, without the user; the owner of a file may still change its access list, so the owner takes full
     * control back before it lists and deletes the folder.
     */
    static void deleteTree(Path path) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attributes.isSymbolicLink() || attributes.isOther()) {
            Files.delete(path);
            return;
        }
        AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (acl != null) {
            acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
        }
        if (attributes.isDirectory()) {
            try (DirectoryStream<Path> children = Files.newDirectoryStream(path)) {
                for (Path child : children) {
                    deleteTree(child);
                }
            }
        }
        Files.delete(path);
    }

    private static IOException recordCleanup(IOException first, IOException next) {
        if (first == null) {
            return next;
        }
        first.addSuppressed(next);
        return first;
    }

    /** Whether {@code handle} is alive and not a Linux zombie ({@code Z}) or dead ({@code X}) process. */
    static boolean isLive(ProcessHandle handle) {
        return handle.isAlive() && !isZombieOrDead(handle.pid());
    }

    private static boolean isZombieOrDead(long pid) {
        return isZombieOrDead(pid, false);
    }

    private static boolean isZombieOrDead(long pid, boolean missingMeansDead) {
        return isZombieOrDead(Path.of("/proc"), pid, missingMeansDead);
    }

    static boolean isZombieOrDead(Path procRoot, long pid, boolean missingMeansDead) {
        if (pid <= 0 || !Files.isRegularFile(procRoot.resolve("self").resolve("stat"))) {
            return false;
        }
        try {
            return isZombieOrDeadStat(Files.readString(procRoot.resolve(Long.toString(pid)).resolve("stat"),
                    StandardCharsets.ISO_8859_1));
        } catch (NoSuchFileException vanished) {
            return missingMeansDead;
        } catch (IOException unreadable) {
            return false;
        }
    }

    static boolean isZombieOrDeadStat(String statContent) {
        if (statContent == null) {
            return false;
        }
        int close = statContent.lastIndexOf(')');
        if (close < 0) {
            return false;
        }
        for (int i = close + 1; i < statContent.length(); i++) {
            char c = statContent.charAt(i);
            if (!Character.isWhitespace(c)) {
                return c == 'Z' || c == 'X' || c == 'x';
            }
        }
        return false;
    }

    /** Whether a live process is in the process group. */
    static boolean groupHasProcesses(long group) throws IOException {
        return Signals.groupHasProcesses(group);
    }

    /**
     * The process group, read and signalled through {@code pgrep -g} and {@code pkill -g} of the system (the arguments are a
     * list, no shell reads them). Not used on Windows.
     */
    private static final class Signals {

        private static final String PGREP = "/usr/bin/pgrep";
        private static final String PKILL = "/usr/bin/pkill";
        private static final int MATCHED = 0;
        private static final int NONE_MATCHED = 1;

        private Signals() {}

        /** Sends the kill signal to every process of the group; a group that holds no process is left as it is. */
        static void killGroup(long group) throws IOException {
            call(List.of(PKILL, "-KILL", "-g", idOf(group)));
        }

        /** Whether a live (non-zombie, non-dead) process is in the group. */
        static boolean groupHasProcesses(long group) throws IOException {
            List<Long> pids = listGroup(group);
            for (long pid : pids) {
                if (!isZombieOrDead(pid, true)) {
                    return true;
                }
            }
            return false;
        }

        private static List<Long> listGroup(long group) throws IOException {
            List<String> command = List.of(PGREP, "-g", idOf(group));
            if (!Files.isExecutable(Path.of(command.getFirst()))) {
                throw new IOException("no " + command.getFirst() + ": the process group of the browser cannot be stopped");
            }
            Process tool = new ProcessBuilder(command).redirectErrorStream(false).start();
            boolean interrupted = false;
            try {
                tool.getOutputStream().close();
                List<String> lines = tool.inputReader(StandardCharsets.UTF_8).lines().toList();
                String errors = tool.errorReader(StandardCharsets.UTF_8).lines().collect(Collectors.joining("\n"));
                while (true) {
                    try {
                        int exit = tool.waitFor();
                        if (exit == NONE_MATCHED) {
                            return List.of();
                        }
                        if (exit == MATCHED) {
                            List<Long> result = new ArrayList<>();
                            for (String line : lines) {
                                String trimmed = line.strip();
                                if (!trimmed.isEmpty()) {
                                    result.add(Long.parseLong(trimmed));
                                }
                            }
                            return result;
                        }
                        throw new IOException(command + " failed with " + exit + ": " + errors.strip());
                    } catch (InterruptedException again) {
                        interrupted = true;
                    }
                }
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        private static String idOf(long group) {
            if (group <= 1) {
                throw new IllegalArgumentException("not the id of a process group of the run: " + group);
            }
            return Long.toString(group);
        }

        /** Runs the tool and waits for it, also when interrupted: true when it matched a process, false when none. */
        private static boolean call(List<String> command) throws IOException {
            if (!Files.isExecutable(Path.of(command.getFirst()))) {
                throw new IOException("no " + command.getFirst() + ": the process group of the browser cannot be stopped");
            }
            Process tool = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectErrorStream(false).start();
            boolean interrupted = false;
            try {
                tool.getOutputStream().close();
                String errors = tool.errorReader(StandardCharsets.UTF_8).lines().collect(Collectors.joining("\n"));
                while (true) {
                    try {
                        int exit = tool.waitFor();
                        if (exit == MATCHED || exit == NONE_MATCHED) {
                            return exit == MATCHED;
                        }
                        throw new IOException(command + " failed with " + exit + ": " + errors.strip());
                    } catch (InterruptedException again) {
                        interrupted = true;
                    }
                }
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
