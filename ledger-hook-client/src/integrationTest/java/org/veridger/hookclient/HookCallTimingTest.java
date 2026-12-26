// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The deadlines of a host call on the clock of the test ({@link TimingRig}): when a call gives up, that it does not wait for a
 * program that is ready, that four calls that find no program start one, that a call replaces a broken program within its
 * budget, that it sees a program end. Each case states the time on the fake clock at which the call ended, exactly: it is
 * what the code decides from the deadlines, and the same on an idle and on a loaded machine. Wall time decides nothing here.
 */
@VeridgerKind("INT")
class HookCallTimingTest {

    private static final int CONCURRENT_CALLS = 4;
    private static final String INPUT_TEXT = "{\"tool\":\"issue_save\"}";
    private static final byte[] INPUT = INPUT_TEXT.getBytes(StandardCharsets.UTF_8);

    /** The exit code, the standard output and the standard error of one host call. */
    private record Result(int exit, String out, String err) {
    }

    /** One host call through {@link ClientCommand}, whose budget begins {@code beganMillisAgo} before now on the clock of the rig. */
    private static Result hostCall(TimingRig rig, byte[] input, long beganMillisAgo) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        LongSupplier began = () -> rig.ticker.nanoTime() - TimeUnit.MILLISECONDS.toNanos(beganMillisAgo);
        int exit = new ClientCommand(rig.hook(), rig.agentProgram, Wire.MAX_STDIN_BYTES, began).run(new String[] {"codex"},
                new ByteArrayInputStream(input), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Result(exit, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static Result hostCall(TimingRig rig) {
        return hostCall(rig, INPUT, 0);
    }

    private static String hint(TimingRig rig) {
        return "try the call again in a few seconds (the log of the resident hook program is " + rig.state.logFile() + ")";
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9497")
    @Test
    @DisplayName("HTD-01 a host call that finds no program and starts one that never gets ready gives up exactly at the start deadline of a host call (8 s on the clock of the test), with exit 2, nothing on stdout and the message that the program goes on starting; one program was started and none was ended")
    void aProgramThatNeverGetsReadyIsGivenUpAtTheDeadline(@TempDir Path dir) throws IOException {
        try (TimingRig rig = new TimingRig(dir)) {
            rig.programs(TimingRig.neverReady());

            Result result = hostCall(rig);

            assertThat(result.exit()).isEqualTo(2);
            assertThat(result.out()).isEmpty();
            assertThat(result.err()).isEqualTo("ledger: the hook program is not available: the resident hook program did not get "
                    + "ready in time; it goes on starting: " + hint(rig) + "\n");
            assertThat(rig.ticker.elapsedMillis()).as("the call gave up at the start deadline").isEqualTo(HookClient.START_DEADLINE_MILLIS);
            assertThat(rig.starts).hasSize(1);
            assertThat(rig.processes.destroyed()).as("nothing kills a program for being slow").isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9498")
    @Test
    @DisplayName("HTD-02 a host call whose budget began 3 s before (the start of the JVM of the client) waits for a program that never gets ready only for what is left of its 9 s budget: it gives up 6 s later, so the whole call ends at its budget, below the 10 s of the host")
    void theStartWaitIsCutToTheBudgetLeft(@TempDir Path dir) throws IOException {
        try (TimingRig rig = new TimingRig(dir)) {
            rig.programs(TimingRig.neverReady());

            Result result = hostCall(rig, INPUT, 3_000);

            assertThat(result.exit()).isEqualTo(2);
            assertThat(result.err()).contains("did not get ready in time");
            assertThat(rig.ticker.elapsedMillis()).isEqualTo(HookClient.CALL_BUDGET_MILLIS - 3_000);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9499")
    @Test
    @DisplayName("HTD-03 a host call to a program of this build that runs is the one request: it is answered with the answer of the program, starts nothing and does not pause at all (0 ms on the clock of the test)")
    void aReadyProgramIsCalledWithoutWaiting(@TempDir Path dir) throws IOException {
        try (TimingRig rig = new TimingRig(dir)) {
            rig.publish(rig.newPid());

            Result result = hostCall(rig);

            assertThat(result.exit()).isZero();
            assertThat(result.out()).isEqualTo(INPUT_TEXT);
            assertThat(result.err()).isEmpty();
            assertThat(rig.starts).as("nothing was started").isEmpty();
            assertThat(rig.ticker.pauses()).as("no wait").isZero();
            assertThat(rig.ticker.elapsedMillis()).isZero();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9500")
    @Test
    @DisplayName("HTD-04 a host call that finds no program (the recovery after a restart of the PC) starts one, with the command of the program, and is answered at the first look after the program got ready: ready after 1234 ms, answered at 1240 ms (the next look every 20 ms), and the program is left running")
    void aCallThatStartsTheProgramIsAnsweredOnceItIsReady(@TempDir Path dir) throws IOException {
        try (TimingRig rig = new TimingRig(dir)) {
            rig.programs(TimingRig.readyAfter(1_234));

            Result result = hostCall(rig);

            assertThat(result.exit()).isZero();
            assertThat(result.out()).isEqualTo(INPUT_TEXT);
            assertThat(result.err()).isEmpty();
            assertThat(rig.ticker.elapsedMillis()).isEqualTo(1_240);
            assertThat(rig.starts).hasSize(1);
            assertThat(rig.starts.getFirst()).containsSubsequence(ResidentLauncher.JVM_OPTIONS).contains("-jar", "start",
                    rig.state.directory().toString(), rig.jar.build());
            assertThat(rig.starts.getFirst().contains(ResidentLauncher.WITHOUT_A_DESKTOP)).as("no desktop in a session of its own")
                    .isEqualTo(ResidentLauncher.hasPosixShell(Path.of("/bin/sh")));
            assertThat(rig.addressFile.read()).as("the program is left running").isPresent();
            assertThat(rig.processes.destroyed()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9501")
    @Test
    @DisplayName("HTD-13 a program that gets ready between the look of a call and the startup lock (another client started it) is found again under the lock: the call is answered by it and starts nothing, without a pause")
    void aProgramReadyByTheTimeTheLockIsTakenIsNotStartedAgain(@TempDir Path dir) throws IOException {
        try (TimingRig rig = new TimingRig(dir)) {
            // its address is there, but the process is seen only from the third look: the look of the call, the look before
            // the lock, then the look under the lock
            long pid = rig.newPid();
            rig.publish(pid);
            rig.processes.liveFromTheThirdLook(pid);

            Result result = hostCall(rig);

            assertThat(result.exit()).isZero();
            assertThat(result.out()).isEqualTo(INPUT_TEXT);
            assertThat(rig.starts).as("nothing was started beside it").isEmpty();
            assertThat(rig.ticker.pauses()).isZero();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9502")
    @Test
    @DisplayName("HTD-05 four host calls at once that find no program start exactly one: the other three wait on the startup lock and are answered by it; four more calls are answered by the same program without a start or a pause")
    void fourConcurrentCallsStartOneProgram(@TempDir Path dir) throws Exception {
        try (TimingRig rig = new TimingRig(dir)) {
            CountDownLatch othersWait = new CountDownLatch(CONCURRENT_CALLS - 1);
            CountDownLatch published = new CountDownLatch(1);
            // the three that find the lock held pause; time stands still until the program is ready, so that no deadline
            // decides the case, only the lock
            rig.ticker.beforePause(() -> {
                othersWait.countDown();
                published.await();
            });
            rig.programs((r, pid) -> {
                try {
                    if (!othersWait.await(60, TimeUnit.SECONDS)) {
                        throw new IOException("the other three calls did not wait for the start");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException(interrupted);
                }
                r.publish(pid);
                published.countDown();
                return r.handle(pid, 0);
            });

            assertThat(concurrentCalls(rig)).allSatisfy(result -> {
                assertThat(result.err()).isEmpty();
                assertThat(result.exit()).isZero();
                assertThat(result.out()).isEqualTo(INPUT_TEXT);
            });
            assertThat(rig.starts).as("one program was started").hasSize(1);
            assertThat(rig.answered).hasValue(CONCURRENT_CALLS);

            int pauses = rig.ticker.pauses();
            assertThat(concurrentCalls(rig)).allSatisfy(result -> assertThat(result.exit()).isZero());
            assertThat(rig.starts).as("the later calls started nothing").hasSize(1);
            assertThat(rig.ticker.pauses()).as("the later calls did not wait").isEqualTo(pauses);
            assertThat(rig.answered).hasValue(2 * CONCURRENT_CALLS);
        }
    }

    /** {@value #CONCURRENT_CALLS} host calls that start together, and their results. */
    private static List<Result> concurrentCalls(TimingRig rig) throws Exception {
        CyclicBarrier together = new CyclicBarrier(CONCURRENT_CALLS);
        try (ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT_CALLS)) {
            try {
                List<Future<Result>> futures = new ArrayList<>();
                for (int i = 0; i < CONCURRENT_CALLS; i++) {
                    futures.add(pool.submit(() -> {
                        together.await();
                        return hostCall(rig);
                    }));
                }
                List<Result> results = new ArrayList<>();
                for (Future<Result> future : futures) {
                    results.add(future.get(120, TimeUnit.SECONDS));
                }
                return results;
            } finally {
                // a call still running after a failure is interrupted; the close waits until every call has ended, so
                // none of them runs on into the next part of the test
                pool.shutdownNow();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9503")
    @Test
    @DisplayName("HTD-06 a body of more than 1 MB is carried to the running program and back unchanged without a pause, and also by a call that has to start the program first (answered at the first look after it got ready)")
    void aOneMegabyteBodyIsCarriedWithinTheBudget(@TempDir Path dir) throws IOException {
        byte[] body = ("{\"body\":\"" + "한글abc".repeat(120_000) + "\"}").getBytes(StandardCharsets.UTF_8);
        assertThat(body.length).isGreaterThan(1_000_000);
        try (TimingRig rig = new TimingRig(dir)) {
            rig.programs(TimingRig.readyAfter(500));

            Result started = hostCall(rig, body, 0);
            assertThat(started.exit()).isZero();
            assertThat(started.out().getBytes(StandardCharsets.UTF_8)).isEqualTo(body);
            assertThat(rig.ticker.elapsedMillis()).isEqualTo(500);

            int pauses = rig.ticker.pauses();
            Result running = hostCall(rig, body, 0);
            assertThat(running.exit()).isZero();
            assertThat(running.out().getBytes(StandardCharsets.UTF_8)).isEqualTo(body);
            assertThat(rig.ticker.pauses()).as("the running program is called without a wait").isEqualTo(pauses);
            assertThat(rig.starts).hasSize(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9504")
    @Test
    @DisplayName("HTD-07 a live program of this build that takes no call (it answers 401) and does not end is waited for 5 s, then ended (that process only), and a new program is started: ready 1 s after its start, the call is answered at 6 s, inside its 9 s budget")
    void aLiveProgramThatTakesNoCallIsReplacedWithinTheBudget(@TempDir Path dir) throws IOException {
        try (TimingRig rig = new TimingRig(dir); TimingRig.RefusingProgram refusing = new TimingRig.RefusingProgram()) {
            long brokenPid = rig.newPid();
            rig.processes.live(brokenPid);
            rig.write(new ResidentAddress(refusing.port(), brokenPid, 1L, rig.jar.build(), TimingRig.SECRET));
            rig.programs(TimingRig.readyAfter(1_000));

            Result result = hostCall(rig);

            assertThat(result.exit()).isZero();
            assertThat(result.out()).isEqualTo(INPUT_TEXT);
            assertThat(refusing.requests()).as("the broken program was asked once").isEqualTo(1);
            assertThat(rig.processes.destroyed()).as("the broken program, and only it, was ended").containsExactly(brokenPid);
            assertThat(rig.starts).hasSize(1);
            assertThat(rig.ticker.elapsedMillis()).isEqualTo(ResidentLauncher.GONE_WAIT_MILLIS + 1_000);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9505")
    @Test
    @DisplayName("HTD-08 when the replacement of such a program does not get ready within what is left of the budget (4 s after the wait of 5 s), the call gives up exactly at its budget of 9 s with exit 2 and the message that the program goes on starting")
    void theReplacementIsCutToTheBudget(@TempDir Path dir) throws IOException {
        try (TimingRig rig = new TimingRig(dir); TimingRig.RefusingProgram refusing = new TimingRig.RefusingProgram()) {
            long brokenPid = rig.newPid();
            rig.processes.live(brokenPid);
            rig.write(new ResidentAddress(refusing.port(), brokenPid, 1L, rig.jar.build(), TimingRig.SECRET));
            rig.programs(TimingRig.readyAfter(4_500));

            Result result = hostCall(rig);

            assertThat(result.exit()).isEqualTo(2);
            assertThat(result.out()).isEmpty();
            assertThat(result.err()).isEqualTo("ledger: the hook program is not available: the resident hook program did not get "
                    + "ready in time; it goes on starting: " + hint(rig) + "\n");
            assertThat(rig.processes.destroyed()).containsExactly(brokenPid);
            assertThat(rig.ticker.elapsedMillis()).isEqualTo(HookClient.CALL_BUDGET_MILLIS);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9506")
    @Test
    @DisplayName("HTD-09 a program that took no call and is still ending when the budget ends is not ended for want of time: the call fails as out of time at its budget, and nothing is started in its place")
    void aProgramIsNotEndedForWantOfTime(@TempDir Path dir) throws IOException {
        try (TimingRig rig = new TimingRig(dir); TimingRig.RefusingProgram refusing = new TimingRig.RefusingProgram()) {
            long brokenPid = rig.newPid();
            rig.processes.live(brokenPid);
            rig.write(new ResidentAddress(refusing.port(), brokenPid, 1L, rig.jar.build(), TimingRig.SECRET));

            Result result = hostCall(rig, INPUT, 6_000);

            assertThat(result.exit()).isEqualTo(2);
            assertThat(result.err()).isEqualTo("ledger: the hook program is not available: the hook call ran out of its time (9 s, "
                    + "below the 10 s that the hosts allow a hook); " + hint(rig) + "\n");
            assertThat(rig.processes.destroyed()).isEmpty();
            assertThat(rig.starts).isEmpty();
            assertThat(rig.ticker.elapsedMillis()).as("the wait for its end was cut to the 3 s left").isEqualTo(3_000);
            assertThat(refusing.requests()).as("asked once").isEqualTo(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9507")
    @Test
    @DisplayName("HTD-10 a program that ends while it starts (a program file that cannot run) fails the call as soon as the end is seen, not at the deadline: ended 300 ms after its start, the call ends at 300 ms with exit 2 and the exit code of the program")
    void aProgramThatEndsWhileStartingFailsAtOnce(@TempDir Path dir) throws IOException {
        try (TimingRig rig = new TimingRig(dir)) {
            rig.programs(TimingRig.endsWhileStarting());

            Result result = hostCall(rig);

            assertThat(result.exit()).isEqualTo(2);
            assertThat(result.out()).isEmpty();
            assertThat(result.err()).isEqualTo("ledger: the hook program is not available: the resident hook program ended while "
                    + "starting (exit code 1); its log is " + rig.state.logFile() + "\n");
            assertThat(rig.ticker.elapsedMillis()).isEqualTo(300);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9508")
    @Test
    @DisplayName("HTD-11 while another start holds the startup lock (the word start of the installation), a host call does not start a second program: it gives up exactly at its start deadline of 8 s with the message that the program is being started by another call; the word start itself waits up to 60 s and succeeds with a program that gets ready after 9.5 s")
    void aHostCallDoesNotOutwaitAnotherStart(@TempDir Path dir) throws IOException {
        try (TimingRig rig = new TimingRig(dir)) {
            rig.programs(TimingRig.readyAfter(9_500));
            try (FileChannel held = FileChannel.open(rig.state.startupLock(), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                    FileLock lock = held.lock()) {
                assertThat(lock.isValid()).isTrue();
                rig.ticker.holderNeverLetsGo();

                Result result = hostCall(rig);

                assertThat(result.exit()).isEqualTo(2);
                assertThat(result.err()).isEqualTo("ledger: the hook program is not available: the resident hook program is being "
                        + "started by another call and was not ready in time; it goes on starting: " + hint(rig) + "\n");
                assertThat(rig.ticker.elapsedMillis()).isEqualTo(HookClient.START_DEADLINE_MILLIS);
                assertThat(rig.starts).as("the call started nothing").isEmpty();
            }

            long before = rig.ticker.elapsedMillis();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            int exit = new ClientCommand(rig.hook(), rig.agentProgram, Wire.MAX_STDIN_BYTES, rig.ticker::nanoTime).run(
                    new String[] {"start"}, new ByteArrayInputStream(new byte[0]),
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                    new PrintStream(err, true, StandardCharsets.UTF_8));

            assertThat(exit).isZero();
            assertThat(err.toByteArray()).isEmpty();
            assertThat(rig.ticker.elapsedMillis() - before).as("start waited longer than a host call may").isEqualTo(9_500);
            assertThat(rig.addressFile.read()).isPresent();
            assertThat(rig.starts).hasSize(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9509")
    @Test
    @DisplayName("HTD-12 the word start gives up at its own deadline of 60 s for a program that never gets ready, with the message that it goes on starting")
    void theStartWordGivesUpAtItsOwnDeadline(@TempDir Path dir) throws IOException {
        try (TimingRig rig = new TimingRig(dir)) {
            rig.programs(TimingRig.neverReady());
            ByteArrayOutputStream err = new ByteArrayOutputStream();

            int exit = new ClientCommand(rig.hook(), rig.agentProgram, Wire.MAX_STDIN_BYTES, rig.ticker::nanoTime).run(
                    new String[] {"start"}, new ByteArrayInputStream(new byte[0]),
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                    new PrintStream(err, true, StandardCharsets.UTF_8));

            assertThat(exit).isEqualTo(2);
            assertThat(err.toString(StandardCharsets.UTF_8)).contains("did not get ready in time; it goes on starting");
            assertThat(rig.ticker.elapsedMillis()).isEqualTo(HookClient.START_COMMAND_DEADLINE_MILLIS);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10176")
    @Test
    @DisplayName("a command that a person runs waits for a start that takes longer than a host call may, and gets its answer")
    void theCommandOfAPersonWaitsForASlowStart(@TempDir Path dir) throws IOException {
        try (TimingRig rig = new TimingRig(dir)) {
            rig.programs(TimingRig.readyAfter(9_500));
            ByteArrayOutputStream out = new ByteArrayOutputStream();

            int exit = new ClientCommand(rig.hook(), rig.agentProgram, Wire.MAX_STDIN_BYTES, rig.ticker::nanoTime).run(
                    new String[] {"connect", "https://ledger.example.com/mcp"},
                    new ByteArrayInputStream("the token".getBytes(StandardCharsets.UTF_8)),
                    new PrintStream(out, true, StandardCharsets.UTF_8),
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

            assertThat(exit).isZero();
            assertThat(out.toString(StandardCharsets.UTF_8)).startsWith("command: ");
            assertThat(rig.starts).hasSize(1);
        }
    }
}
