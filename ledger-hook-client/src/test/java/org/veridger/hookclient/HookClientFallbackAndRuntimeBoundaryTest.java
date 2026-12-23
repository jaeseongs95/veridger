// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.FileProtection;

/** Boundary tests for {@link Main#fallbackJava(String)} and {@link ResidentRuntime} backoff interruption. */
@VeridgerKind("UNIT")
class HookClientFallbackAndRuntimeBoundaryTest {

    @TempDir
    Path tempDir;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2441")
    @Test
    @DisplayName("Main.fallbackJava prefers bin/java when present and falls back to bin/java.exe otherwise")
    void fallbackJavaSelectsExistingUnixBinaryOrExeFallback() throws IOException {
        Path homeWithoutJava = Files.createDirectory(tempDir.resolve("jdk-no-unix"));
        assertThat(Main.fallbackJava(homeWithoutJava.toString()))
                .isEqualTo(homeWithoutJava.resolve("bin").resolve("java.exe"));

        Path homeWithJava = Files.createDirectory(tempDir.resolve("jdk-with-unix"));
        Path bin = Files.createDirectory(homeWithJava.resolve("bin"));
        Path unixJava = Files.writeString(bin.resolve("java"), "", StandardCharsets.UTF_8);
        assertThat(Main.fallbackJava(homeWithJava.toString())).isEqualTo(unixJava);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2440")
    @Test
    @DisplayName("ResidentRuntime.pruneOtherBuilds restores interrupt flag and keeps build when backoff sleep is interrupted")
    void pruneOtherBuildsRestoresInterruptFlagWhenDeleteBackoffInterrupted() throws IOException {
        Path home = Files.createDirectory(tempDir.resolve("home"));
        Path runtimeRoot = Files.createDirectories(home.resolve(".veridger").resolve("resident-runtime"));
        Path oldBuild = Files.createDirectory(runtimeRoot.resolve("old-build"));
        Files.writeString(oldBuild.resolve(ResidentJar.FILE_NAME), "locked", StandardCharsets.UTF_8);

        OwnerOnlyFilesErrorTest.FaultConfig faults = new OwnerOnlyFilesErrorTest.FaultConfig();
        faults.failDelete = true;
        OwnerOnlyFilesErrorTest.FaultFileSystem fs = new OwnerOnlyFilesErrorTest.FaultFileSystem(
                FileSystems.getDefault(), faults);

        Ticker interruptingTicker = new Ticker() {
            @Override
            public long nanoTime() {
                return 0L;
            }

            @Override
            public void sleep(long millis) throws InterruptedException {
                throw new InterruptedException("stop backoff");
            }

            @Override
            public java.io.Closeable awaitLock(Path file, long millis) {
                throw new AssertionError("the prune of other builds takes no lock");
            }
        };
        ResidentRuntime runtime = new ResidentRuntime(
                fs.wrap(home), new OwnerOnlyFiles(new FileProtection.Unprotected()), interruptingTicker, 500L);

        int kept = runtime.pruneOtherBuilds("current-build");
        try {
            assertThat(kept).isEqualTo(1);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            boolean _ = Thread.interrupted();
        }
    }
}
