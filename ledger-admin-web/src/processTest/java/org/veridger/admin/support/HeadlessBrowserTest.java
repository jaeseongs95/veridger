// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.HostShells;
import org.veridger.testing.Waits;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The helper that finds and runs the headless browser of the script tests, without a browser. */
@VeridgerKind("CLI")
@Isolated("takes every process that the JVM starts meanwhile for one of the run under test")
class HeadlessBrowserTest {

    private static final List<String> COMMON_REFUSED = List.of("", "chrome.exe", "chromium", "usr/bin/chromium",
            "./chromium", "usr\\bin\\chromium", "\\usr\\bin\\chromium", "C:chrome.exe", "C:/Program Files/chrome.exe",
            "C:\\Program Files/chrome.exe", "\\\\host\\share\\chrome.exe", "\\/host/share/chrome.exe",
            "//host/share/chrome.exe", "\\\\?\\C:\\chrome.exe", "\\\\.\\C:\\chrome.exe", "C:\\a\\..\\chrome.exe",
            "C:\\.\\chrome.exe", "C:\\a\\\\chrome.exe", "C:\\chrome.exe\\", "C:\\", "1:\\chrome.exe",
            "C:\\CON\\chrome.exe", "C:\\Tools\\nul.exe", "C:\\Tools\\chrome\u0000.exe", "C:\\Tools\\chr*me.exe",
            "/usr/../bin/chromium", "/usr/./bin/chromium", "/usr//bin/chromium", "/usr/bin/", "/",
            "/usr/bin\\chromium", "/usr/bin/chrom\u0000ium");

    @TempDir
    Path dir;

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1331")
    @Test
    @DisplayName("AWM-16: browser candidates are absolute local paths for the current host file system and the first executable candidate is chosen")
    void awm16_eachSystemHasItsOwnAbsoluteCandidates() {
        List<String> hostCandidates = HeadlessBrowser.candidates();
        assertThat(hostCandidates).isNotEmpty()
                .allSatisfy(candidate -> assertThat(HeadlessBrowser.isAbsoluteLocalPath(candidate)).as(candidate).isTrue());
        String first = hostCandidates.getFirst();
        String second = hostCandidates.get(1);
        assertThat(HeadlessBrowser.choose(List.of(first, second), candidate -> candidate.equals(second))).contains(second);
        assertThat(HeadlessBrowser.choose(hostCandidates, _ -> false)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1332")
    @Test
    @DisplayName("AWM-17: relative paths, shares, device paths, mixed or duplicate separators, dot segments, and reserved names are refused")
    void awm17_aPathThatIsNotAbsoluteIsRefused() {
        assertThat(COMMON_REFUSED).allSatisfy(candidate -> {
            assertThat(HeadlessBrowser.isAbsoluteLocalPath(candidate)).as(candidate).isFalse();
            assertThatThrownBy(() -> HeadlessBrowser.choose(List.of(candidate), _ -> true))
                    .as(candidate).isInstanceOf(IllegalArgumentException.class);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1333")
    @Test
    @DisplayName("AWM-18: a browser that does not finish in time: the run fails with the time-out, and afterwards no process of "
            + "its tree is alive and its profile is removed")
    void awm18_aTimeOutLeavesNoProcessAndNoProfile() throws Exception {
        Path profile = profile();
        AtomicReference<@Nullable Throwable> failure = new AtomicReference<>();
        Set<ProcessHandle> before = descendants();
        Instant start = Instant.now();
        Thread runner = runner(profile, Duration.ofSeconds(3), failure);
        Set<ProcessHandle> tree = treeOf(runner, before);
        runner.join(TimeUnit.SECONDS.toMillis(90));

        assertThat(runner.isAlive()).isFalse();
        assertThat(failure.get()).isInstanceOf(AssertionError.class).hasMessageContaining("did not finish");
        assertGone(tree);
        assertThat(profile).doesNotExist();
        assertReleased(start, dir.resolve("out.txt"), dir.resolve("err.txt"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1334")
    @Test
    @DisplayName("AWM-18: a run that is interrupted: the interruption is passed on, and afterwards no process of the tree of the "
            + "browser is alive and its profile is removed")
    void awm18_anInterruptionLeavesNoProcessAndNoProfile() throws Exception {
        Path profile = profile();
        AtomicReference<@Nullable Throwable> failure = new AtomicReference<>();
        Set<ProcessHandle> before = descendants();
        Instant start = Instant.now();
        Thread runner = runner(profile, Duration.ofSeconds(120), failure);
        Set<ProcessHandle> tree = treeOf(runner, before);
        runner.interrupt();
        runner.join(TimeUnit.SECONDS.toMillis(90));

        assertThat(runner.isAlive()).isFalse();
        assertThat(failure.get()).isInstanceOf(InterruptedException.class);
        assertGone(tree);
        assertThat(profile).doesNotExist();
        assertReleased(start, dir.resolve("out.txt"), dir.resolve("err.txt"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1335")
    @Test
    @DisplayName("AWM-18: a browser that keeps starting helpers while it is stopped: a helper started after the tree was read, "
            + "and still starting as its parent is stopped, is stopped too, so no helper keeps the output files of the run open")
    void awm18_helpersStartedWhileTheTreeIsStoppedAreStoppedToo() throws Exception {
        // The check is that the output files can be deleted, which shows a stray child only where an open file cannot be
        // deleted; the capability of the file system decides, as for the shell of the stand-in its separator does.
        assumeTrue(HostShells.hasCmdExe() && anOpenFileCannotBeDeleted(),
                "needs cmd.exe and mandatory open-file delete locks");
        Path profile = profile();
        AtomicReference<@Nullable Throwable> failure = new AtomicReference<>();
        Set<ProcessHandle> before = descendants();
        Instant start = Instant.now();
        // Until it is stopped, the shell starts a child that lives for a minute in the background, pauses briefly, and
        // starts the next one, so children are still being spawned while the tree is read and stopped. The loop ends
        // after 30 rounds with a pause of one second (ping -n 2), so it can never flood the host with processes.
        List<String> command = List.of(systemTool("cmd.exe"), "/d", "/c", "for", "/l", "%i", "in", "(1,1,30)", "do", "@(",
                "start", "/b", systemTool("PING.EXE"), "-n", "60", "127.0.0.1", "&", systemTool("PING.EXE"), "-n", "2",
                "127.0.0.1", "1>nul", ")");
        Thread runner = runner(command, profile, Duration.ofSeconds(120), failure);
        awaitChildren(runner, before, failure);
        runner.interrupt();
        runner.join(TimeUnit.SECONDS.toMillis(90));

        assertThat(runner.isAlive()).isFalse();
        assertThat(failure.get()).isInstanceOf(InterruptedException.class);
        assertThat(profile).doesNotExist();
        assertReleased(start, dir.resolve("out.txt"), dir.resolve("err.txt"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1336")
    @Test
    @DisplayName("FUP-02: outside Windows the browser is started as the first process of a process group of its own: the first "
            + "starter that can be run (setsid, or perl where there is no setsid) is put before the command, and a run fails "
            + "when there is none")
    void fup02_theBrowserIsStartedInAProcessGroupOfItsOwn() {
        List<String> command = List.of("/usr/bin/chromium", "--headless=new", "-x");
        List<List<String>> starters = HeadlessBrowser.groupStarters();
        assertThat(starters).extracting(List::getFirst)
                .containsExactly("/usr/bin/setsid", "/bin/setsid", "/usr/bin/perl");
        assertThat(starters).allSatisfy(starter -> assertThat(starter.getLast()).as("the options of %s end", starter)
                .isEqualTo("--"));
        for (List<String> starter : starters) {
            List<String> started = HeadlessBrowser.inGroupOfItsOwn(command,
                    candidate -> candidate.equals(starter.getFirst()));
            assertThat(started).as("with %s only", starter.getFirst()).startsWith(starter.toArray(String[]::new))
                    .endsWith(command.toArray(String[]::new)).hasSize(starter.size() + command.size());
        }
        assertThat(HeadlessBrowser.inGroupOfItsOwn(command, _ -> true)).startsWith("/usr/bin/setsid", "--",
                "/usr/bin/chromium");
        assertThatThrownBy(() -> HeadlessBrowser.inGroupOfItsOwn(command, _ -> false))
                .isInstanceOf(AssertionError.class).hasMessageContaining("setsid").hasMessageContaining("perl");
    }

    /** The programs of the starters of a process group this machine has; when none are executable, returns the list so the test skips. */
    static List<String> startersHere() {
        List<String> available = HeadlessBrowser.groupStarters().stream().map(List::getFirst)
                .filter(program -> Files.isExecutable(Path.of(program))).toList();
        return available.isEmpty() ? HeadlessBrowser.groupStarters().stream().map(List::getFirst).toList() : available;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1337")
    @ParameterizedTest(name = "FUP-03 started by {0}")
    @MethodSource("startersHere")
    @DisplayName("FUP-03: where a process-group starter exists, helpers whose parent ended are stopped with the group")
    void fup03_helpersWhoseParentEndedAreStoppedWithTheGroup(String starter) throws Exception {
        assumeTrue(HostShells.hasPosixShell() && Files.isExecutable(Path.of(starter)),
                "host lacks /bin/sh or process-group starter " + starter);
        Path profile = profile();
        Path group = dir.resolve("group.txt");
        Path orphans = dir.resolve("orphans.txt");
        AtomicReference<@Nullable Throwable> failure = new AtomicReference<>();
        Instant start = Instant.now();
        // The shell writes its id, then, until it is stopped, starts a subshell that starts a sleep in the background, writes
        // the id of the sleep and ends: the sleep has lost its parent at once.
        List<String> command = HeadlessBrowser.inGroupOfItsOwn(List.of("/bin/sh", "-c", "cd \"$1\" || exit 1; "
                + "echo $$ > group.txt; while :; do ( sleep 60 & echo $! >> orphans.txt ); sleep 0.05; done", "sh",
                dir.toString()), candidate -> candidate.equals(starter));
        Thread runner = new Thread(() -> {
            try {
                HeadlessBrowser.run(command, true, dir.resolve("out.txt"), dir.resolve("err.txt"), profile,
                        Duration.ofSeconds(120));
            } catch (IOException | InterruptedException | AssertionError thrown) {
                failure.set(thrown);
            }
        }, "headless-browser-test");
        runner.start();
        Set<Long> seen = new HashSet<>();
        try {
            long shell = awaitOrphans(runner, group, orphans, seen, failure);
            runner.interrupt();
            runner.join(TimeUnit.SECONDS.toMillis(90));

            assertThat(runner.isAlive()).isFalse();
            assertThat(failure.get()).isInstanceOf(InterruptedException.class);
            assertThat(profile).doesNotExist();
            seen.addAll(pids(orphans));
            assertThat(seen.stream().filter(pid -> aliveSince(pid, start)).toList())
                    .as("helpers of the run left alive").isEmpty();
            assertThat(HeadlessBrowser.groupHasProcesses(shell)).as("the process group %d is empty", shell).isFalse();
        } finally {
            seen.addAll(pids(orphans));
            seen.forEach(pid -> ProcessHandle.of(pid).filter(handle -> startedSince(handle, start))
                    .ifPresent(ProcessHandle::destroyForcibly));
        }
    }

    /**
     * Waits until the stand-in of FUP-03 has written its id and the ids of at least {@link #STAND_IN_CHILDREN} live helpers that are no
     * longer its children; answers the id of the shell, the id of its process group.
     */
    private static long awaitOrphans(Thread runner, Path group, Path orphans, Set<Long> seen,
            AtomicReference<@Nullable Throwable> failure) throws Exception {
        AtomicLong found = new AtomicLong(-1);
        Waits.until(Duration.ofSeconds(30), () -> {
            if (!runner.isAlive()) {
                return true;
            }
            List<Long> shell = pids(group);
            List<Long> helpers = pids(orphans);
            seen.addAll(helpers);
            if (!shell.isEmpty()) {
                long id = shell.getFirst();
                long lost = helpers.stream().map(ProcessHandle::of).flatMap(Optional::stream)
                        .filter(ProcessHandle::isAlive)
                        .filter(handle -> handle.parent().map(parent -> parent.pid() != id).orElse(true)).count();
                if (lost >= STAND_IN_CHILDREN) {
                    found.set(id);
                    return true;
                }
            }
            return false;
        });
        if (found.get() >= 0) {
            return found.get();
        }
        throw new AssertionError("the stand-in did not start " + STAND_IN_CHILDREN + " helpers that lost their parent: " + seen,
                failure.get());
    }

    /** The process ids written to the file, one per line, of the lines that are complete. */
    private static List<Long> pids(Path file) throws IOException {
        if (!Files.exists(file)) {
            return List.of();
        }
        String text = Files.readString(file);
        int end = text.lastIndexOf('\n');
        return end < 0 ? List.of() : text.substring(0, end).lines().map(String::strip).filter(line -> !line.isEmpty())
                .map(Long::valueOf).toList();
    }

    private static boolean aliveSince(long pid, Instant start) {
        return ProcessHandle.of(pid).filter(HeadlessBrowser::isLive).filter(handle -> startedSince(handle, start)).isPresent();
    }

    /** Whether the process started after the run began (and is not another process that was given the same id earlier). */
    private static boolean startedSince(ProcessHandle handle, Instant start) {
        return handle.info().startInstant().map(started -> !started.isBefore(start.minusSeconds(1))).orElse(true);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1338")
    @Test
    @DisplayName("AWM-19: removing a profile that holds a link to a folder outside it (an NTFS junction on Windows, a symbolic "
            + "link elsewhere) removes the link only: the folder it points to and its file are kept")
    void awm19_aLinkInTheProfileIsRemovedNotFollowed() throws Exception {
        Path outside = Files.createDirectories(dir.resolve("outside"));
        Files.writeString(outside.resolve("keep.txt"), "keep");
        Path profile = profile();
        Path link = profile.resolve("Default");
        DirectoryLinks.createDirectoryLink(link, outside);
        BasicFileAttributes attributes = Files.readAttributes(link, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        assertThat(attributes.isSymbolicLink() || attributes.isOther()).as("the link is a link").isTrue();

        HeadlessBrowser.deleteTree(profile);

        assertThat(profile).doesNotExist();
        assertThat(outside.resolve("keep.txt")).hasContent("keep");
    }

    /** Whether a file open for writing (as the run opens its output files) cannot be deleted until it is closed. */
    private boolean anOpenFileCannotBeDeleted() throws IOException {
        Path probe = dir.resolve("open.txt");
        try (FileOutputStream open = new FileOutputStream(probe.toFile())) {
            open.write('x');
            try {
                Files.delete(probe);
                return false;
            } catch (IOException held) {
                return true;
            }
        } finally {
            Files.deleteIfExists(probe);
        }
    }

    private Path profile() throws Exception {
        Path profile = Files.createDirectories(dir.resolve("profile"));
        Files.writeString(profile.resolve("Cookies"), "x");
        return profile;
    }

    /** Runs a stand-in for the browser: a shell that starts a child which lives for a minute. */
    private Thread runner(Path profile, Duration timeout, AtomicReference<@Nullable Throwable> failure) {
        List<String> command = HostShells.hasCmdExe()
                ? List.of(systemTool("cmd.exe"), "/d", "/c", systemTool("PING.EXE"), "-n", "60", "127.0.0.1")
                : List.of("/bin/sh", "-c", "sleep 60; true");
        return runner(command, profile, timeout, failure);
    }

    private Thread runner(List<String> command, Path profile, Duration timeout, AtomicReference<@Nullable Throwable> failure) {
        Thread runner = new Thread(() -> {
            try {
                HeadlessBrowser.run(command, dir.resolve("out.txt"), dir.resolve("err.txt"), profile, timeout);
            } catch (IOException | InterruptedException | AssertionError thrown) {
                failure.set(thrown);
            }
        }, "headless-browser-test");
        runner.start();
        return runner;
    }

    /**
     * The processes the run started: waits until the shell and the program it runs are both there. Any child does not do:
     * on Windows a console host joins the shell before the shell starts its program.
     */
    private static Set<ProcessHandle> treeOf(Thread runner, Set<ProcessHandle> before) throws InterruptedException {
        Set<ProcessHandle> tree = new HashSet<>();
        AtomicBoolean started = new AtomicBoolean();
        Waits.until(Duration.ofSeconds(30), () -> {
            if (!runner.isAlive()) {
                return true;
            }
            descendants().stream().filter(handle -> !before.contains(handle)).forEach(tree::add);
            started.set(tree.stream()
                    .anyMatch(handle -> isStandInChild(handle) && handle.parent().map(tree::contains).orElse(false)));
            return started.get();
        });
        if (started.get()) {
            return tree;
        }
        throw new AssertionError("the stand-in and its child did not start: " + tree);
    }

    /** The programs that the stand-in shell starts. */
    private static final int STAND_IN_CHILDREN = 5;

    /** Waits until the shell of the run has started at least {@link #STAND_IN_CHILDREN} of its programs. */
    private static void awaitChildren(Thread runner, Set<ProcessHandle> before, AtomicReference<@Nullable Throwable> failure)
            throws InterruptedException {
        Set<String> seen = new HashSet<>();
        AtomicBoolean enough = new AtomicBoolean();
        Waits.until(Duration.ofSeconds(30), () -> {
            if (!runner.isAlive()) {
                return true;
            }
            Set<ProcessHandle> started = descendants().stream().filter(handle -> !before.contains(handle))
                    .collect(Collectors.toSet());
            started.forEach(handle -> seen.add(handle.pid() + " " + handle.info().command().orElse("?")));
            enough.set(started.stream().filter(HeadlessBrowserTest::isStandInChild).count() >= STAND_IN_CHILDREN);
            return enough.get();
        });
        if (enough.get()) {
            return;
        }
        throw new AssertionError("the stand-in did not start " + STAND_IN_CHILDREN + " children: " + seen, failure.get());
    }

    /** Whether the process runs the program the shell of the stand-in starts (not the shell, not a console host). */
    private static boolean isStandInChild(ProcessHandle handle) {
        ProcessHandle.Info info = handle.info();
        return isStandInChild(HostShells.hasCmdExe(), info.command().orElse(null), info.arguments().orElse(null),
                info.commandLine().orElse(null));
    }

    static boolean isStandInChild(boolean windows, @Nullable String command, String @Nullable [] arguments,
            @Nullable String commandLine) {
        String lowerCommand = command == null ? "" : command.toLowerCase(Locale.ROOT);
        if (windows) {
            return lowerCommand.endsWith("\\ping.exe");
        }
        if (lowerCommand.endsWith("/sleep")) {
            return true;
        }
        // On Alpine/BusyBox or single-binary coreutils, OpenJDK resolves the executable symlink for /bin/sleep to /bin/busybox
        // or /bin/coreutils and omits argv[0] from arguments(): `/bin/sleep 60` reports arguments=["60"], whereas
        // `/bin/sh -c "sleep 60"` reports arguments=["-c", "sleep 60"]. Match only the sleep duration invocation and never a `-c` shell.
        if (lowerCommand.endsWith("/busybox") || lowerCommand.endsWith("/coreutils")) {
            if (arguments != null) {
                return (arguments.length == 1 && isSleepDuration(arguments[0]))
                        || (arguments.length == 2 && ("sleep".equals(arguments[0])
                                || "--coreutils-prog=sleep".equals(arguments[0])) && isSleepDuration(arguments[1]));
            }
            if (commandLine == null) {
                return false;
            }
            String[] tokens = commandLine.strip().split("\\s+");
            if (tokens.length == 2) {
                String head = tokens[0].toLowerCase(Locale.ROOT);
                return ("sleep".equals(head) || head.endsWith("/sleep") || head.endsWith("/busybox")
                        || head.endsWith("/coreutils"))
                        && isSleepDuration(tokens[1]);
            }
            return tokens.length == 3
                    && (tokens[0].toLowerCase(Locale.ROOT).endsWith("/busybox")
                            || tokens[0].toLowerCase(Locale.ROOT).endsWith("/coreutils"))
                    && ("sleep".equals(tokens[1]) || "--coreutils-prog=sleep".equals(tokens[1]))
                    && isSleepDuration(tokens[2]);
        }
        return false;
    }

    private static boolean isSleepDuration(String arg) {
        if (arg.isEmpty()) {
            return false;
        }
        boolean hasDigit = false;
        boolean hasDot = false;
        for (int i = 0; i < arg.length(); i++) {
            char ch = arg.charAt(i);
            if (ch >= '0' && ch <= '9') {
                hasDigit = true;
            } else if (ch == '.' && !hasDot) {
                hasDot = true;
            } else {
                return false;
            }
        }
        return hasDigit;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1339")
    @Test
    @DisplayName("isStandInChild matches standalone sleep, BusyBox sleep on Alpine, and Windows ping.exe while ignoring shells")
    void isStandInChildMatchesBusyBoxSleepAndIgnoresShell() {
        assertThat(isStandInChild(false, "/usr/bin/sleep", null, null)).isTrue();
        assertThat(isStandInChild(false, "/bin/busybox", new String[] {"60"},
                "/bin/busybox 60")).isTrue();
        assertThat(isStandInChild(false, "/bin/busybox", new String[] {"sleep", "60"},
                null)).isTrue();
        assertThat(isStandInChild(false, "/bin/busybox", null,
                "/bin/sleep 60")).isTrue();
        assertThat(isStandInChild(false, "/bin/busybox", null,
                "/bin/busybox 60")).isTrue();
        assertThat(isStandInChild(false, "/bin/coreutils", new String[] {"60"},
                "/bin/coreutils 60")).isTrue();
        assertThat(isStandInChild(false, "/bin/coreutils",
                new String[] {"--coreutils-prog=sleep", "60"}, null)).isTrue();
        assertThat(isStandInChild(false, "/bin/coreutils", null,
                "/bin/coreutils 60")).isTrue();
        assertThat(isStandInChild(false, "/bin/busybox",
                new String[] {"-c", "/bin/sleep 60"},
                "/bin/busybox -c /bin/sleep 60")).isFalse();
        assertThat(isStandInChild(false, "/bin/busybox", new String[] {"sh", "-c", "sleep 60"},
                "/bin/sh -c sleep 60")).isFalse();
        assertThat(isStandInChild(false, "/bin/sh", null, null)).isFalse();
        assertThat(isStandInChild(true, "C:\\Windows\\System32\\PING.EXE", null,
                null)).isTrue();
        assertThat(isStandInChild(true, "C:\\Windows\\System32\\cmd.exe", null,
                null)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1340")
    @Test
    @DisplayName("isZombieOrDeadStat detects Linux Z/X/x states even with spaces or parentheses in comm and treats live or malformed entries as alive")
    void isZombieOrDeadStatDetectsZombieAndDeadStatesSafely() {
        assertThat(HeadlessBrowser.isZombieOrDeadStat("1234 (chrome) Z 1 1234 1234 0 -1")).isTrue();
        assertThat(HeadlessBrowser.isZombieOrDeadStat("1234 (chrome (gpu) helper) Z 1 1234")).isTrue();
        assertThat(HeadlessBrowser.isZombieOrDeadStat("1234 (a)b) X 1 1234")).isTrue();
        assertThat(HeadlessBrowser.isZombieOrDeadStat("1234 (a)b) x 1 1234")).isTrue();
        assertThat(HeadlessBrowser.isZombieOrDeadStat("1234 (chrome (Z) helper) S 1 1234")).isFalse();
        assertThat(HeadlessBrowser.isZombieOrDeadStat("1234 (chrome) R 1 1234")).isFalse();
        assertThat(HeadlessBrowser.isZombieOrDeadStat("1234 (chrome) D 1 1234")).isFalse();
        assertThat(HeadlessBrowser.isZombieOrDeadStat("1234 (chrome) T 1 1234")).isFalse();
        assertThat(HeadlessBrowser.isZombieOrDeadStat("")).isFalse();
        assertThat(HeadlessBrowser.isZombieOrDeadStat("1234 (unclosed")).isFalse();
        assertThat(HeadlessBrowser.isZombieOrDeadStat("1234 (trailing-only)   ")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1341")
    @Test
    @DisplayName("isZombieOrDead checks procfs validity (self/stat), handles non-ASCII comm bytes, and honors missingMeansDead")
    void isZombieOrDeadReadsProcFsSafely() throws IOException {
        Path proc = Files.createDirectory(dir.resolve("proc"));
        assertThat(HeadlessBrowser.isZombieOrDead(dir.resolve("absent"), 1234, true)).isFalse();
        assertThat(HeadlessBrowser.isZombieOrDead(proc, 1234, true))
                .as("directory without self/stat is not procfs").isFalse();

        Files.createDirectories(proc.resolve("self"));
        Files.writeString(proc.resolve("self").resolve("stat"), "1 (self) R 0 1", StandardCharsets.ISO_8859_1);
        assertThat(HeadlessBrowser.isZombieOrDead(proc, 0, true)).isFalse();
        assertThat(HeadlessBrowser.isZombieOrDead(proc, 1234, false)).isFalse();
        assertThat(HeadlessBrowser.isZombieOrDead(proc, 1234, true)).isTrue();

        Path zombie = Files.createDirectory(proc.resolve("9999"));
        Files.writeString(zombie.resolve("stat"), "9999 (한글chrome) Z 1 9999", StandardCharsets.UTF_8);
        assertThat(HeadlessBrowser.isZombieOrDead(proc, 9999, false)).isTrue();

        Path alive = Files.createDirectory(proc.resolve("9998"));
        Files.writeString(alive.resolve("stat"), "9998 (한글chrome) S 1 9998", StandardCharsets.UTF_8);
        assertThat(HeadlessBrowser.isZombieOrDead(proc, 9998, true)).isFalse();
    }

    private static void assertGone(Set<ProcessHandle> tree) {
        for (ProcessHandle handle : tree) {
            if (HeadlessBrowser.isLive(handle)) {
                handle.onExit().completeOnTimeout(handle, 5, TimeUnit.SECONDS).join();
            }
        }
        assertThat(tree.stream().filter(HeadlessBrowser::isLive).collect(Collectors.toSet())).as("processes left").isEmpty();
    }

    /**
     * The output files of a stopped run are let go: each can be deleted within a few seconds. Windows may close the handles
     * of a process that was stopped by force a moment after the process itself is reported as ended (and a file scanner may
     * hold a new file for a moment), so the deletion is retried; a file still held after that is a handle left open.
     */
    private static void assertReleased(Instant start, Path... files) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        for (Path file : files) {
            AtomicReference<@Nullable IOException> lastHold = new AtomicReference<>();
            boolean deleted = Waits.until(Duration.ofNanos(Math.max(0, deadline - System.nanoTime())), () -> {
                try {
                    Files.deleteIfExists(file);
                    return true;
                } catch (IOException held) {
                    lastHold.set(held);
                    return false;
                }
            });
            if (!deleted) {
                throw new AssertionError("the output file is still held after the run stopped: " + file
                        + "; programs of the stand-in started since the run began and still alive: " + strays(start),
                        lastHold.get());
            }
        }
    }

    /**
     * What may hold a file of the run, to tell in a failure: every live process of the program the stand-in starts that began
     * after the run did, with its process id and the id of the parent it names (a stopped parent is not shown).
     */
    private static List<String> strays(Instant start) {
        return ProcessHandle.allProcesses().filter(HeadlessBrowserTest::isStandInChild)
                .filter(handle -> handle.info().startInstant().map(started -> !started.isBefore(start)).orElse(false))
                .map(handle -> handle.pid() + " " + handle.info().command().orElse("?") + " started "
                        + handle.info().startInstant().map(Instant::toString).orElse("?") + " parent "
                        + handle.parent().map(parent -> Long.toString(parent.pid())).orElse("gone"))
                .toList();
    }

    private static Set<ProcessHandle> descendants() {
        return ProcessHandle.current().descendants().collect(Collectors.toSet());
    }

    private static String systemTool(String name) {
        return Path.of(System.getenv("SystemRoot"), "System32", name).toString();
    }
}
