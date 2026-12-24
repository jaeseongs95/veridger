// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.DefaultApplicationArguments;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.ProcessAccount;
import org.veridger.hook.HookBeans;
import org.veridger.hook.HookCli;
import org.veridger.hook.HookExitCode;
import org.veridger.hookclient.AddressFile;
import org.veridger.hookclient.ResidentAddress;
import org.veridger.hookclient.ResidentClient;
import org.veridger.hookclient.StateFolder;
import org.veridger.hookclient.Wire;
import org.veridger.testing.Waits;

/** Command-line usage, error-handling, interruption, and stop-handler tests for {@link ResidentRunner}. */
@VeridgerKind("UNIT")
class ResidentRunnerTest {

    private static final Duration HANGS = Duration.ofSeconds(30);

    private static ResidentServer newServer() {
        HookCli cli = HookBeans.cli();
        return new ResidentServer(new HookService(cli), new ResidentAccountProperties(""));
    }

    /**
     * The address of a resident that starts in another thread. A start that fails ends the wait at once; the time only bounds a
     * resident that hangs, so it is far above what a start takes on a busy machine.
     */
    private static ResidentAddress waitForAddress(AddressFile file, BooleanSupplier ended)
            throws IOException, InterruptedException {
        Waits.untilOrFail("the resident address file", HANGS, () -> ended.getAsBoolean() || file.read().isPresent());
        return file.read().orElseThrow(() -> new AssertionError("the resident ended without an address"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1870")
    @Test
    @DisplayName("ResidentRunner records exit code 2 on missing arguments, wrong count, or wrong command word")
    void recordsExitTwoOnUsageErrors(@TempDir Path dir) {
        ResidentServer server = newServer();

        HookExitCode emptyArgs = new HookExitCode();
        new ResidentRunner(server, emptyArgs).run(new DefaultApplicationArguments());
        assertThat(emptyArgs.getExitCode()).isEqualTo(2);

        HookExitCode tooFew = new HookExitCode();
        new ResidentRunner(server, tooFew).run(new DefaultApplicationArguments("start", dir.toString()));
        assertThat(tooFew.getExitCode()).isEqualTo(2);

        HookExitCode wrongWord = new HookExitCode();
        new ResidentRunner(server, wrongWord).run(new DefaultApplicationArguments("stop", dir.toString(), "build-1"));
        assertThat(wrongWord.getExitCode()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1872")
    @Test
    @DisplayName("ResidentRunner records exit code 2 when state folder path is invalid or blocked by a regular file")
    void recordsExitTwoOnInvalidPathAndIoFailure(@TempDir Path dir) throws IOException {
        ResidentServer server = newServer();

        HookExitCode invalidPath = new HookExitCode();
        new ResidentRunner(server, invalidPath).run(new DefaultApplicationArguments("start", "\0bad-path", "build-1"));
        assertThat(invalidPath.getExitCode()).isEqualTo(2);

        Path blockingFile = Files.writeString(dir.resolve("state-file"), "x", StandardCharsets.UTF_8);
        HookExitCode ioFailure = new HookExitCode();
        new ResidentRunner(server, ioFailure).run(new DefaultApplicationArguments("start", blockingFile.toString(), "build-1"));
        assertThat(ioFailure.getExitCode()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1871")
    @Test
    @DisplayName("ResidentRunner serves until POST /stop, rejects GET /stop with 405, and keeps exit code 0")
    void servesUntilPostStopAndRejectsGetStop(@TempDir Path home) throws Exception {
        StateFolder state = StateFolder.locate(home.toString(), home.resolve("keys").toString());
        HookExitCode exitCode = new HookExitCode();
        ResidentRunner runner = new ResidentRunner(newServer(), exitCode);

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> running = pool.submit(() -> runner.run(new DefaultApplicationArguments(
                    ResidentRunner.START, state.directory().toString(), "build-runner")));
            try {
                ResidentAddress address = waitForAddress(new AddressFile(state.addressFile()), running::isDone);
                assertThat(address.build()).isEqualTo("build-runner");

                String auth = "Basic " + Base64.getEncoder()
                        .encodeToString(("hook:" + address.secret()).getBytes(StandardCharsets.UTF_8));
                HttpURLConnection getStop = (HttpURLConnection) URI
                        .create("http://127.0.0.1:" + address.port() + "/stop").toURL().openConnection();
                try {
                    getStop.setRequestMethod("GET");
                    assertThat(getStop.getRequestMethod()).isEqualTo("GET");
                    getStop.setRequestProperty("Authorization", auth);
                    assertThat(getStop.getResponseCode()).isEqualTo(405);
                } finally {
                    getStop.disconnect();
                }

                assertThat(state.addressFile()).exists();
                new ResidentClient(new Wire(), 2000).stop(address);
                running.get(HANGS.toSeconds(), TimeUnit.SECONDS);
                assertThat(exitCode.getExitCode()).isZero();
                assertThat(state.addressFile()).doesNotExist();
            } finally {
                running.cancel(true);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1869")
    @Test
    @DisplayName("ResidentRunner preserves the interrupt flag and records exit code 2 when interrupted while serving")
    void preservesInterruptFlagAndRecordsExitTwoWhenInterrupted(@TempDir Path home) throws Exception {
        StateFolder state = StateFolder.locate(home.toString(), home.resolve("keys").toString());
        HookExitCode exitCode = new HookExitCode();
        ResidentRunner runner = new ResidentRunner(newServer(), exitCode);
        AtomicBoolean interruptedAfterRun = new AtomicBoolean();

        Thread worker = new Thread(() -> {
            runner.run(new DefaultApplicationArguments(
                    ResidentRunner.START, state.directory().toString(), "build-interrupt"));
            interruptedAfterRun.set(Thread.currentThread().isInterrupted());
        }, "resident-runner-interrupt-test");
        worker.start();
        try {
            waitForAddress(new AddressFile(state.addressFile()), () -> !worker.isAlive());
            worker.interrupt();
            worker.join(HANGS);

            assertThat(worker.isAlive()).isFalse();
            assertThat(interruptedAfterRun).isTrue();
            assertThat(exitCode.getExitCode()).isEqualTo(2);
            assertThat(state.addressFile()).doesNotExist();
        } finally {
            worker.interrupt();
            worker.join(2_000L);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1873")
    @Test
    @DisplayName("ResidentAccountProperties returns explicit user name or falls back to process account when null or blank")
    void residentAccountPropertiesResolvesExplicitAndFallbackUserNames() {
        String expectedFallback = ProcessAccount.name().orElse("");
        assertThat(new ResidentAccountProperties("custom-owner").userName()).isEqualTo("custom-owner");
        assertThat(new ResidentAccountProperties(null).userName()).isEqualTo(expectedFallback);
        assertThat(new ResidentAccountProperties("   ").userName()).isEqualTo(expectedFallback);
    }
}
