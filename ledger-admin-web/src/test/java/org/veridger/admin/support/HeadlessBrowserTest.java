// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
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
        Thread runner = runner(profile, Duration.ofSeconds(3), failure);
        Set<ProcessHandle> tree = treeOf(runner, before);
        runner.join(TimeUnit.SECONDS.toMillis(90));

        assertThat(runner.isAlive()).isFalse();
        assertThat(failure.get()).isInstanceOf(AssertionError.class).hasMessageContaining("did not finish");
        assertGone(tree);
        assertThat(profile).doesNotExist();
        assertReleased(dir.resolve("out.txt"), dir.resolve("err.txt"));
    }

    @Test
    @DisplayName("AWM-18: a run that is interrupted: the interruption is passed on, and afterwards no process of the tree of the "
            + "browser is alive and its profile is removed")
    void awm18_anInterruptionLeavesNoProcessAndNoProfile() throws Exception {
        Path profile = profile();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Set<ProcessHandle> before = descendants();
        Thread runner = runner(profile, Duration.ofSeconds(120), failure);
        Set<ProcessHandle> tree = treeOf(runner, before);
        runner.interrupt();
        runner.join(TimeUnit.SECONDS.toMillis(90));

        assertThat(runner.isAlive()).isFalse();
        assertThat(failure.get()).isInstanceOf(InterruptedException.class);
        assertGone(tree);
        assertThat(profile).doesNotExist();
        assertReleased(dir.resolve("out.txt"), dir.resolve("err.txt"));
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

    /** The processes the run started: waits until the shell and its child are both there. */
    private static Set<ProcessHandle> treeOf(Thread runner, Set<ProcessHandle> before) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        Set<ProcessHandle> tree = new HashSet<>();
        while (System.nanoTime() < deadline && runner.isAlive()) {
            descendants().stream().filter(handle -> !before.contains(handle)).forEach(tree::add);
            if (tree.stream().anyMatch(handle -> handle.parent().map(tree::contains).orElse(false))) {
                return tree;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("the stand-in and its child did not start: " + tree);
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
    private static void assertReleased(Path... files) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        for (Path file : files) {
            while (true) {
                try {
                    Files.deleteIfExists(file);
                    break;
                } catch (IOException held) {
                    if (System.nanoTime() > deadline) {
                        throw new AssertionError("the output file is still held after the run stopped: " + file, held);
                    }
                    Thread.sleep(100);
                }
            }
        }
    }

    private static Set<ProcessHandle> descendants() {
        return ProcessHandle.current().descendants().collect(Collectors.toSet());
    }

    private static String systemTool(String name) {
        return Path.of(System.getenv("SystemRoot"), "System32", name).toString();
    }
}
