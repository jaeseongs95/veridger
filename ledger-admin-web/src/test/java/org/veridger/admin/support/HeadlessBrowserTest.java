// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The helper that finds and runs the headless browser of the script tests, without a browser. */
class HeadlessBrowserTest {

    private static final List<String> WINDOWS_REFUSED = List.of("", "chrome.exe", "usr\\bin\\chromium",
            "\\usr\\bin\\chromium", "/usr/bin/chromium", "C:chrome.exe", "C:/Program Files/chrome.exe",
            "C:\\Program Files/chrome.exe", "\\\\host\\share\\chrome.exe", "\\/host/share/chrome.exe",
            "//host/share/chrome.exe", "\\\\?\\C:\\chrome.exe", "\\\\.\\C:\\chrome.exe", "C:\\a\\..\\chrome.exe",
            "C:\\.\\chrome.exe", "C:\\a\\\\chrome.exe", "C:\\chrome.exe\\", "C:\\", "1:\\chrome.exe",
            "C:\\CON\\chrome.exe", "C:\\Tools\\nul.exe", "C:\\Tools\\chrome\u0000.exe", "C:\\Tools\\chr*me.exe");
    private static final List<String> POSIX_REFUSED = List.of("", "chromium", "usr/bin/chromium", "./chromium",
            "//host/share/chromium", "/usr/../bin/chromium", "/usr/./bin/chromium", "/usr//bin/chromium", "/usr/bin/",
            "/", "C:\\Program Files\\chrome.exe", "/usr/bin\\chromium", "/usr/bin/chrom\u0000ium");

    @TempDir
    Path dir;

    @Test
    @DisplayName("AWM-16: the browser is looked up in the list of the operating system only, every entry is an absolute path of "
            + "that system (a drive and backslashes on Windows, a slash first elsewhere), and the first one that can be run is taken")
    void awm16_eachSystemHasItsOwnAbsoluteCandidates() {
        assertThat(HeadlessBrowser.candidates(true)).isNotEmpty()
                .allSatisfy(candidate -> assertThat(HeadlessBrowser.isAbsoluteFor(true, candidate)).as(candidate).isTrue())
                .noneMatch(candidate -> candidate.startsWith("/"));
        assertThat(HeadlessBrowser.candidates(false)).isNotEmpty()
                .allSatisfy(candidate -> assertThat(HeadlessBrowser.isAbsoluteFor(false, candidate)).as(candidate).isTrue())
                .noneMatch(candidate -> candidate.contains("\\"));
        assertThat(HeadlessBrowser.choose(true, List.of("C:\\Tools\\one.exe", "C:\\Program Files (x86)\\Two\\two.exe"),
                candidate -> candidate.endsWith("two.exe"))).contains("C:\\Program Files (x86)\\Two\\two.exe");
        assertThat(HeadlessBrowser.choose(false, List.of("/opt/one", "/opt/google/chrome/chrome"), candidate -> true))
                .contains("/opt/one");
        assertThat(HeadlessBrowser.choose(true, HeadlessBrowser.candidates(true), candidate -> false)).isEmpty();
    }

    @Test
    @DisplayName("AWM-17: a candidate that is not an absolute local path of the system (relative, rooted on the current drive, "
            + "drive-relative, mixed slashes, a share or a device path, a dot segment, an empty segment, a reserved device "
            + "name, a character a name cannot hold, a path of the other system) is refused, also when it could be run")
    void awm17_aPathThatIsNotAbsoluteIsRefused() {
        assertThat(WINDOWS_REFUSED).allSatisfy(candidate -> {
            assertThat(HeadlessBrowser.isAbsoluteFor(true, candidate)).as("windows: %s", candidate).isFalse();
            assertThatThrownBy(() -> HeadlessBrowser.choose(true, List.of(candidate), any -> true))
                    .as("windows: %s", candidate).isInstanceOf(IllegalArgumentException.class);
        });
        assertThat(POSIX_REFUSED).allSatisfy(candidate -> {
            assertThat(HeadlessBrowser.isAbsoluteFor(false, candidate)).as("posix: %s", candidate).isFalse();
            assertThatThrownBy(() -> HeadlessBrowser.choose(false, List.of(candidate), any -> true))
                    .as("posix: %s", candidate).isInstanceOf(IllegalArgumentException.class);
        });
        assertThat(HeadlessBrowser.isAbsoluteFor(true, "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe"))
                .isTrue();
        assertThat(HeadlessBrowser.isAbsoluteFor(false, "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"))
                .isTrue();
    }

    @Test
    @DisplayName("AWM-18: a browser that does not finish in time: the run fails with the time-out, and afterwards no process of "
            + "its tree is alive and its profile is removed")
    void awm18_aTimeOutLeavesNoProcessAndNoProfile() throws Exception {
        Path profile = profile();
        AtomicReference<Throwable> failure = new AtomicReference<>();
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

    @Test
    @DisplayName("AWM-18: a run that is interrupted: the interruption is passed on, and afterwards no process of the tree of the "
            + "browser is alive and its profile is removed")
    void awm18_anInterruptionLeavesNoProcessAndNoProfile() throws Exception {
        Path profile = profile();
        AtomicReference<Throwable> failure = new AtomicReference<>();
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

    @Test
    @DisplayName("AWM-18: a browser that keeps starting helpers while it is stopped: a helper started after the tree was read, "
            + "and still starting as its parent is stopped, is stopped too, so no helper keeps the output files of the run open")
    void awm18_helpersStartedWhileTheTreeIsStoppedAreStoppedToo() throws Exception {
        // The check is that the output files can be deleted, which shows a stray child only where an open file cannot be
        // deleted; the capability of the file system decides, as for the shell of the stand-in its separator does.
        assumeTrue(HeadlessBrowser.windowsPaths() && anOpenFileCannotBeDeleted(),
                "an open file can be deleted here, so a child left holding an output file would go unseen");
        Path profile = profile();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Set<ProcessHandle> before = descendants();
        Instant start = Instant.now();
        // Until it is stopped, the shell starts a child that lives for a minute in the background, waits for a short ping and
        // starts the next one, so a child is being started while the tree is read and stopped.
        List<String> command = List.of(systemTool("cmd.exe"), "/d", "/c", "for", "/l", "%i", "in", "(1,0,2)", "do", "@(",
                "start", "/b", systemTool("PING.EXE"), "-n", "60", "127.0.0.1", "&", systemTool("PING.EXE"), "-n", "1",
                "127.0.0.1", "1>nul", ")");
        Thread runner = runner(command, profile, Duration.ofSeconds(120), failure);
        awaitChildren(runner, before, 5, failure);
        runner.interrupt();
        runner.join(TimeUnit.SECONDS.toMillis(90));

        assertThat(runner.isAlive()).isFalse();
        assertThat(failure.get()).isInstanceOf(InterruptedException.class);
        assertThat(profile).doesNotExist();
        assertReleased(start, dir.resolve("out.txt"), dir.resolve("err.txt"));
    }

    @Test
    @DisplayName("AWM-19: removing a profile that holds a link to a folder outside it (an NTFS junction on Windows, a symbolic "
            + "link elsewhere) removes the link only: the folder it points to and its file are kept")
    void awm19_aLinkInTheProfileIsRemovedNotFollowed() throws Exception {
        Path outside = Files.createDirectories(dir.resolve("outside"));
        Files.writeString(outside.resolve("keep.txt"), "keep");
        Path profile = profile();
        Path link = profile.resolve("Default");
        if (HeadlessBrowser.windowsPaths()) {
            Process mklink = new ProcessBuilder(systemTool("cmd.exe"), "/d", "/c", "mklink", "/J", link.toString(),
                    outside.toString()).redirectErrorStream(true).start();
            mklink.getInputStream().readAllBytes();
            assertThat(mklink.waitFor(30, TimeUnit.SECONDS)).isTrue();
            assertThat(mklink.exitValue()).isZero();
        } else {
            Files.createSymbolicLink(link, outside);
        }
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
    private Thread runner(Path profile, Duration timeout, AtomicReference<Throwable> failure) {
        List<String> command = HeadlessBrowser.windowsPaths()
                ? List.of(systemTool("cmd.exe"), "/d", "/c", systemTool("PING.EXE"), "-n", "60", "127.0.0.1")
                : List.of("/bin/sh", "-c", "sleep 60; true");
        return runner(command, profile, timeout, failure);
    }

    private Thread runner(List<String> command, Path profile, Duration timeout, AtomicReference<Throwable> failure) {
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
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        Set<ProcessHandle> tree = new HashSet<>();
        while (System.nanoTime() < deadline && runner.isAlive()) {
            descendants().stream().filter(handle -> !before.contains(handle)).forEach(tree::add);
            if (tree.stream().anyMatch(handle -> isStandInChild(handle) && handle.parent().map(tree::contains).orElse(false))) {
                return tree;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("the stand-in and its child did not start: " + tree);
    }

    /** Waits until the shell of the run has started at least {@code count} of its programs. */
    private static void awaitChildren(Thread runner, Set<ProcessHandle> before, int count, AtomicReference<Throwable> failure)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        Set<String> seen = new HashSet<>();
        while (System.nanoTime() < deadline && runner.isAlive()) {
            Set<ProcessHandle> started = descendants().stream().filter(handle -> !before.contains(handle))
                    .collect(Collectors.toSet());
            started.forEach(handle -> seen.add(handle.pid() + " " + handle.info().command().orElse("?")));
            if (started.stream().filter(HeadlessBrowserTest::isStandInChild).count() >= count) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("the stand-in did not start " + count + " children: " + seen, failure.get());
    }

    /** Whether the process runs the program the shell of the stand-in starts (not the shell, not a console host). */
    private static boolean isStandInChild(ProcessHandle handle) {
        String program = HeadlessBrowser.windowsPaths() ? "\\ping.exe" : "/sleep";
        return handle.info().command().map(command -> command.toLowerCase(Locale.ROOT).endsWith(program)).orElse(false);
    }

    private static void assertGone(Set<ProcessHandle> tree) {
        for (ProcessHandle handle : tree) {
            handle.onExit().completeOnTimeout(handle, 5, TimeUnit.SECONDS).join();
        }
        assertThat(tree.stream().filter(ProcessHandle::isAlive).collect(Collectors.toSet())).as("processes left").isEmpty();
    }

    /**
     * The output files of a stopped run are let go: each can be deleted within a few seconds. Windows may close the handles
     * of a process that was stopped by force a moment after the process itself is reported as ended (and a file scanner may
     * hold a new file for a moment), so the deletion is retried; a file still held after that is a handle left open.
     */
    private static void assertReleased(Instant start, Path... files) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        for (Path file : files) {
            while (true) {
                try {
                    Files.deleteIfExists(file);
                    break;
                } catch (IOException held) {
                    if (System.nanoTime() > deadline) {
                        throw new AssertionError("the output file is still held after the run stopped: " + file
                                + "; programs of the stand-in started since the run began and still alive: " + strays(start),
                                held);
                    }
                    Thread.sleep(100);
                }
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
