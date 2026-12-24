// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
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
import java.util.HashMap;
import java.util.HashSet;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.files.ProcStat;

/**
 * Finds and runs the headless Chrome, Chromium or Edge of the script tests of the admin web.
 *
 * <p>The browser is looked up in a fixed list of the operating system the tests run on: absolute local paths only (a drive
 * letter and backslashes on Windows, a slash first elsewhere), so that no entry is resolved against the current drive or
 * folder. A run always ends with the whole process tree of the browser stopped and its profile removed, also when it
 * fails, times out or is interrupted; the first failure is the one reported.
 *
 * <p>On Windows a child keeps the id of its parent after the parent has ended, so the processes of the tree are found by
 * reading the children of each stopped one once it has ended. On other systems, a child whose parent ends is handed to another
 * process and is no longer a child of anything the run knows; there the browser is started in a process group of its own
 * (a new session, through {@code setsid}, or through {@code perl} where there is no {@code setsid}), every process it
 * starts is in that group unless it leaves it, and every process of the group is stopped until none is left in it.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class HeadlessBrowser {

    private static final List<String> ALL_CANDIDATES = List.of(
            "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
            "C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe",
            "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe",
            "C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe",
            "/usr/bin/google-chrome",
            "/usr/bin/google-chrome-stable",
            "/usr/bin/chromium",
            "/usr/bin/chromium-browser",
            "/snap/bin/chromium",
            "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome");
    private static final Set<String> RESERVED_WINDOWS_NAMES = Set.of("CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3",
            "COM4", "COM5", "COM6", "COM7", "COM8", "COM9", "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8",
            "LPT9");
    private static final String INVALID_SEGMENT_CHARS = "<>:\"/\\|?*";
    private static final Duration GRACE = Duration.ofSeconds(30);
    private static final int STOP_ROUNDS = 100;
    /** The programs that start a command as the first process of a new process group, in the order they are tried. */
    private static final List<List<String>> GROUP_STARTERS = List.of(
            List.of("/usr/bin/setsid", "--"),
            List.of("/bin/setsid", "--"),
            List.of("/usr/bin/perl", "-e", "setpgrp(0, 0) or die \"setpgrp: $!\\n\"; exec { $ARGV[0] } @ARGV; "
                    + "die \"exec $ARGV[0]: $!\\n\";", "--"));
    private static final Duration GROUP_POLL = Duration.ofMillis(50);

    /** The browser of this machine; fails (the tests are not skipped) when there is none. */
    public static String executable() {
        List<String> hostCandidates = candidates();
        return choose(hostCandidates, candidate -> Files.isExecutable(Path.of(candidate)))
                .orElseThrow(() -> new AssertionError("no Chrome, Chromium or Edge at " + hostCandidates
                        + ": the script tests of the admin web need one"));
    }

    /** Candidates that are valid absolute local paths on the host file system (decided by {@link Path#isAbsolute()}). */
    static List<String> candidates() {
        return ALL_CANDIDATES.stream().filter(HeadlessBrowser::isAbsoluteLocalPath).toList();
    }

    /** The first candidate that can be run; a candidate that is not an absolute local path of this host is an error. */
    static Optional<String> choose(List<String> candidates, Predicate<String> executable) {
        for (String candidate : candidates) {
            if (!isAbsoluteLocalPath(candidate)) {
                throw new IllegalArgumentException("not an absolute local path: " + candidate);
            }
        }
        return candidates.stream().filter(executable).findFirst();
    }

    /**
     * Validates that {@code candidate} is a clean absolute local path on the current file system using {@link Path#of} and
     * {@link Path#isAbsolute()}, rejecting network shares, device paths, mixed or duplicate separators, dot segments, and
     * reserved Windows device names without sniffing path separators.
     */
    static boolean isAbsoluteLocalPath(String candidate) {
        if (candidate.isEmpty() || candidate.indexOf('\0') >= 0) {
            return false;
        }
        if (candidate.startsWith("\\\\") || candidate.startsWith("//") || candidate.startsWith("\\/")
                || candidate.startsWith("/\\")) {
            return false;
        }
        if (candidate.contains("/") && candidate.contains("\\")) {
            return false;
        }
        if (candidate.contains("//") || candidate.contains("\\\\")
                || candidate.endsWith("/") || candidate.endsWith("\\")) {
            return false;
        }
        Path parsed;
        try {
            parsed = Path.of(candidate);
        } catch (InvalidPathException invalid) {
            return false;
        }
        if (!parsed.isAbsolute() || parsed.getNameCount() == 0 || !parsed.toString().equals(candidate)) {
            return false;
        }
        for (Path segment : parsed) {
            if (!isSafeSegment(segment.toString())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSafeSegment(String name) {
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < ' ' || INVALID_SEGMENT_CHARS.indexOf(c) >= 0) {
                return false;
            }
        }
        int dot = name.indexOf('.');
        String stem = (dot < 0 ? name : name.substring(0, dot)).strip().toUpperCase(Locale.ROOT);
        return !RESERVED_WINDOWS_NAMES.contains(stem);
    }

    /** What a headless browser rendered: the DOM after the scripts of the page ran, and the log of the browser. */
    public record Dump(String dom, String log) {

        /**
         * The first group that {@code pattern} finds in the DOM, with the entities that the dump writes turned back into
         * characters; a DOM without it fails with {@code what} and the log of the browser.
         */
        public String results(Pattern pattern, String what) {
            Matcher matcher = pattern.matcher(dom);
            if (!matcher.find()) {
                throw new AssertionError("no results of " + what + " in the page (log: " + log + ")");
            }
            return matcher.group(1).replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&");
        }
    }

    /**
     * Opens {@code page} (an address of a file of the test) in a headless browser, lets its scripts run for
     * {@code virtualTimeMillis} of virtual time and answers the DOM and the log of the browser. The window is
     * {@code windowSize} ({@code width,height}; the default window when null). The DOM, the log and the profile are in
     * {@code dir}; the profile is removed and every process of the browser stopped whatever the outcome ({@link #run(List,
     * Path, Path, Path, Duration)}). {@code --no-sandbox}: the page is the test's own file, and the sandbox of a headless
     * browser is not available on every runner (unprivileged user namespaces); nothing from the network is loaded.
     * {@code --allow-file-access-from-files}: the script of the pages is a tree of modules, which a browser fetches with
     * the rules of a request to another origin and refuses to load from files otherwise; the files are the test's own.
     */
    public static Dump dumpDom(Path dir, String page, @Nullable String windowSize, int virtualTimeMillis)
            throws IOException, InterruptedException {
        return dumpDom(dir, page, windowSize, virtualTimeMillis, List.of());
    }

    /**
     * {@link #dumpDom(Path, String, String, int)} with more {@code switches} for the browser, such as
     * {@code --force-high-contrast}: the page is drawn in the forced colors of a high contrast theme.
     */
    public static Dump dumpDom(Path dir, String page, @Nullable String windowSize, int virtualTimeMillis,
            List<String> switches) throws IOException, InterruptedException {
        Path out = dir.resolve("dom.html");
        Path err = dir.resolve("browser.log");
        Path profile = dir.resolve("profile");
        List<String> command = new ArrayList<>(List.of(executable(), "--headless=new", "--no-sandbox", "--disable-gpu",
                "--no-first-run", "--no-default-browser-check", "--disable-extensions", "--disable-background-networking",
                "--allow-file-access-from-files"));
        if (windowSize != null) {
            command.add("--window-size=" + windowSize);
        }
        command.addAll(switches);
        command.addAll(List.of("--user-data-dir=" + profile, "--virtual-time-budget=" + virtualTimeMillis, "--dump-dom",
                page));
        run(List.copyOf(command), out, err, profile, Duration.ofSeconds(120));
        return new Dump(Files.readString(out, StandardCharsets.UTF_8), Files.readString(err, StandardCharsets.UTF_8));
    }

    /**
     * Runs the browser (no shell: the command is a list) with its output in {@code out} and {@code err}, and waits at most
     * {@code timeout}. Whatever the outcome, every process of its tree is stopped and waited for, then {@code profile} is
     * removed. When a POSIX process-group starter ({@code setsid} or {@code perl}) is executable on this host, the browser
     * runs as the leader of a new process group so orphaned helpers are stopped too.
     */
    public static void run(List<String> command, Path out, Path err, Path profile, Duration timeout)
            throws IOException, InterruptedException {
        Optional<List<String>> starter = findGroupStarter(candidate -> Files.isExecutable(Path.of(candidate)));
        if (starter.isPresent()) {
            List<String> started = new ArrayList<>(starter.orElseThrow());
            started.addAll(command);
            run(List.copyOf(started), true, out, err, profile, timeout);
            return;
        }
        run(command, false, out, err, profile, timeout);
    }

    static Optional<List<String>> findGroupStarter(Predicate<String> executable) {
        for (List<String> starter : GROUP_STARTERS) {
            if (executable.test(starter.getFirst())) {
                return Optional.of(starter);
            }
        }
        return Optional.empty();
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
        Set<Long> protectedPids = currentAndAncestors();
        long group = 0;
        Throwable failure = null;
        try {
            Process process = new ProcessBuilder(started).redirectOutput(out.toFile()).redirectError(err.toFile()).start();
            ProcessHandle root = process.toHandle();
            tree.add(root);
            Optional<Instant> rootStart = tree.start(root);
            group = ownGroup ? process.pid() : 0;
            long deadline = System.nanoTime() + timeout.toNanos();
            while (!process.waitFor(50, TimeUnit.MILLISECONDS)) {
                rootStart.ifPresent(start -> process.descendants()
                        .filter(child -> !tree.contains(child))
                        .filter(child -> isOwnedDescendant(root, start, null, child, protectedPids))
                        .forEach(tree::add));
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
                    cleanUpFailure = e;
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
     * once, and only within the lifetime of that process itself: a candidate whose start comes before that process started
     * (for instance an older unrelated process whose exited parent id was reused on Windows) or after that process was seen
     * to end, or that belongs to the current process or its ancestors, is left alone. A process still alive when the grace
     * has passed is not stopped: the stop fails and names it.
     */
    static void stop(Tree tree, Duration grace) throws IOException {
        stop(tree, grace, currentAndAncestors());
    }

    static void stop(Tree tree, Duration grace, Set<Long> protectedPids) throws IOException {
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
                Optional<Instant> seenEnd = tree.end(handle).thenApply(Optional::of)
                        .completeOnTimeout(Optional.empty(), left, TimeUnit.NANOSECONDS).join();
                Instant ended;
                if (seenEnd.isPresent()) {
                    ended = seenEnd.get();
                } else if (isZombieOrDead(handle.pid())) {
                    ended = Instant.now();
                } else {
                    alive.add(handle);
                    continue;
                }
                Optional<Instant> startedAt = tree.start(handle);
                if (startedAt.isEmpty()) {
                    continue;
                }
                Instant parentStart = startedAt.get();
                Instant endedAt = ended;
                handle.descendants().filter(child -> !tree.contains(child))
                        .filter(child -> isOwnedDescendant(handle, parentStart, endedAt, child, protectedPids))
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

    /** The current JVM and every live ancestor process id, never to be stopped as a browser descendant. */
    static Set<Long> currentAndAncestors() {
        Set<Long> protectedPids = new HashSet<>();
        Optional<ProcessHandle> current = Optional.of(ProcessHandle.current());
        while (current.isPresent() && protectedPids.add(current.get().pid())) {
            current = current.get().parent();
        }
        return Set.copyOf(protectedPids);
    }

    /**
     * Checks that {@code candidate} is not protected, started within {@code [ownerStart, ownerEnd]} (or at/after
     * {@code ownerStart} when {@code ownerEnd} is null), and has no live intermediate ancestor that is protected or older
     * than {@code ownerStart}.
     */
    private static boolean isOwnedDescendant(
            ProcessHandle owner,
            Instant ownerStart,
            @Nullable Instant ownerEnd,
            ProcessHandle candidate,
            Set<Long> protectedPids) {
        if (protectedPids.contains(candidate.pid())) {
            return false;
        }
        Optional<Instant> candidateStart = candidate.info().startInstant();
        if (candidateStart.isEmpty() || candidateStart.get().isBefore(ownerStart)) {
            return false;
        }
        if (ownerEnd != null && candidateStart.get().isAfter(ownerEnd)) {
            return false;
        }
        Set<Long> seen = new HashSet<>();
        seen.add(candidate.pid());
        Optional<ProcessHandle> ancestor = candidate.parent();
        while (ancestor.isPresent()) {
            ProcessHandle current = ancestor.get();
            if (current.pid() == owner.pid()) {
                return true;
            }
            if (!seen.add(current.pid()) || protectedPids.contains(current.pid())) {
                return false;
            }
            Optional<Instant> ancestorStart = current.info().startInstant();
            if (ancestorStart.isPresent() && ancestorStart.get().isBefore(ownerStart)) {
                return false;
            }
            ancestor = current.parent();
        }
        return true;
    }

    /**
     * The processes of a run, each with the moment it started and the moment it was seen to end: the clock is read when the
     * process ends (when the system reports it, not when the run looks), so the moment is not later than needed, also for a
     * process that ends while the run waits for another. A process added after it ended is seen to end when it is added.
     * Used by the thread of the run only; the clock is read by the thread that reports an end.
     */
    @RequiredArgsConstructor
    static final class Tree {

        private final Supplier<Instant> clock;
        private final Map<ProcessHandle, CompletableFuture<Instant>> ends = new LinkedHashMap<>();
        private final Map<ProcessHandle, Optional<Instant>> starts = new HashMap<>();

        /** Adds the process (once), records its start time while known, and starts watching for its end. */
        void add(ProcessHandle handle) {
            ends.computeIfAbsent(handle, added -> {
                starts.put(added, added.info().startInstant());
                return added.onExit().thenApply(_ -> clock.get());
            });
        }

        boolean contains(ProcessHandle handle) {
            return ends.containsKey(handle);
        }

        /** The processes in the order they were added. */
        List<ProcessHandle> handles() {
            return List.copyOf(ends.keySet());
        }

        /** The start time recorded when the process was added, if known. */
        Optional<Instant> start(ProcessHandle handle) {
            return starts.getOrDefault(handle, Optional.empty());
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
        if (path.getFileSystem().supportedFileAttributeViews().contains("acl")) {
            AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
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

    private static IOException recordCleanup(@Nullable IOException first, IOException next) {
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
        return ProcStat.isZombieOrDead(pid, false);
    }

    /** As {@link #isZombieOrDead(long)}, with a process that is no longer listed counted as dead. */
    private static boolean isZombieOrDeadOrGone(long pid) {
        return ProcStat.isZombieOrDead(pid, true);
    }

    static boolean isZombieOrDead(Path procRoot, long pid, boolean missingMeansDead) {
        return ProcStat.isZombieOrDead(procRoot, pid, missingMeansDead);
    }

    static boolean isZombieOrDeadStat(String statContent) {
        return ProcStat.isZombieOrDeadStat(statContent);
    }

    /** Whether a live process is in the process group. */
    static boolean groupHasProcesses(long group) throws IOException {
        return Signals.groupHasProcesses(group);
    }

    /**
     * The process group, read and signaled through {@code pgrep -g} and {@code pkill -g} of the system (the arguments are a
     * list, no shell reads them). Not used on Windows.
     */
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class Signals {

        private static final String PGREP = "/usr/bin/pgrep";
        private static final String PKILL = "/usr/bin/pkill";
        private static final int MATCHED = 0;
        private static final int NONE_MATCHED = 1;
        private static volatile @Nullable String groupFlag;

        /** Sends the kill signal to every process of the group; a group that holds no process is left as it is. */
        static void killGroup(long group) throws IOException {
            String flag = resolveGroupFlag();
            call(List.of(PKILL, "-KILL", flag, idOf(group)));
        }

        /** Whether a live (non-zombie, non-dead) process is in the group. */
        static boolean groupHasProcesses(long group) throws IOException {
            List<Long> pids = listGroup(group);
            for (long pid : pids) {
                if (!isZombieOrDeadOrGone(pid)) {
                    return true;
                }
            }
            return false;
        }

        /**
         * Probes whether the installed {@code pgrep}/{@code pkill} supports {@code -g} (procps-ng/BSD process group) or falls
         * back to {@code -s} (BusyBox session ID, matching {@code setsid} sessions where SID equals PGID).
         */
        private static String resolveGroupFlag() throws IOException {
            String cached = groupFlag;
            if (cached != null) {
                return cached;
            }
            if (!Files.isExecutable(Path.of(PGREP))) {
                throw new IOException("no " + PGREP + ": the process group of the browser cannot be stopped");
            }
            ProcessResult probe = exec(List.of(PGREP, "-g", Long.toString(ProcessHandle.current().pid())));
            String flag = ((probe.exit == MATCHED || probe.exit == NONE_MATCHED) && probe.errors.isBlank()) ? "-g" : "-s";
            groupFlag = flag;
            return flag;
        }

        private static List<Long> listGroup(long group) throws IOException {
            String flag = resolveGroupFlag();
            List<String> command = List.of(PGREP, flag, idOf(group));
            if (!Files.isExecutable(Path.of(command.getFirst()))) {
                throw new IOException("no " + command.getFirst() + ": the process group of the browser cannot be stopped");
            }
            ProcessResult result = exec(command);
            if (result.exit == NONE_MATCHED && result.errors.isBlank()) {
                return List.of();
            }
            if (result.exit == MATCHED) {
                List<Long> pids = new ArrayList<>();
                for (String line : result.lines) {
                    String trimmed = line.strip();
                    if (!trimmed.isEmpty()) {
                        pids.add(Long.parseLong(trimmed));
                    }
                }
                return pids;
            }
            throw new IOException(command + " failed with " + result.exit + ": " + result.errors.strip());
        }

        private static String idOf(long group) {
            if (group <= 1) {
                throw new IllegalArgumentException("not the id of a process group of the run: " + group);
            }
            return Long.toString(group);
        }

        /** Runs the tool and waits for it, also when interrupted; it may match a process or none, anything else fails. */
        private static void call(List<String> command) throws IOException {
            if (!Files.isExecutable(Path.of(command.getFirst()))) {
                throw new IOException("no " + command.getFirst() + ": the process group of the browser cannot be stopped");
            }
            ProcessResult result = exec(command);
            if (result.exit == MATCHED || (result.exit == NONE_MATCHED && result.errors.isBlank())) {
                return;
            }
            throw new IOException(command + " failed with " + result.exit + ": " + result.errors.strip());
        }

        private record ProcessResult(int exit, List<String> lines, String errors) {
        }

        private static ProcessResult exec(List<String> command) throws IOException {
            Process tool = new ProcessBuilder(command).redirectErrorStream(false).start();
            boolean interrupted = false;
            try {
                tool.getOutputStream().close();
                List<String> lines;
                String errors;
                try (BufferedReader output = tool.inputReader(StandardCharsets.UTF_8);
                        BufferedReader errorOutput = tool.errorReader(StandardCharsets.UTF_8)) {
                    lines = output.lines().toList();
                    errors = errorOutput.lines().collect(Collectors.joining("\n"));
                }
                while (true) {
                    try {
                        int exit = tool.waitFor();
                        return new ProcessResult(exit, lines, errors);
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
