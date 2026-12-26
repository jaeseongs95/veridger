// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.time.Instant;
import java.util.List;
import java.util.function.LongSupplier;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/**
 * One run of the light client: the words of the command line, the standard input of the host and the two output streams in,
 * the exit code out. It reads the input, has {@link HookClient} carry the call to the resident program, and prints what that
 * answers as it is: the bytes on the standard output are the answer of the hook, nothing is added to them and no log line can
 * reach them (the client logs nothing). The meaning of a call (the usage, the attestation, the refusals) is the resident
 * program's; the client knows two words of its own, {@code start} and {@code stop} (the pair that begins and ends the resident program).
 * After {@code connect} it prints the command that the agents run ({@link AgentProgram}).
 *
 * <p>The contract with the host stays as it always was: exit 0 after a JSON answer or silence, 2 when the call cannot be
 * answered. A resident program that cannot be reached or started is such a case, with a line on the standard error that names it.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class ClientCommand {

    /** The word that ends the resident program of the key folder. */
    static final String STOP = "stop";
    /** The word that starts the resident program of the key folder and waits until it is ready (the installation uses it). */
    static final String START = "start";

    /**
     * The most of the time before the first line of the client that a host call counts against its budget. The time is read off
     * the wall clock (the start of the process is known only there), and a step of that clock must not spend the budget alone.
     */
    static final long BEFORE_MAIN_CAP_MILLIS = 5_000;

    private static final int EXIT_FAILED = 2;
    private static final byte[] OUTPUT_FAILED = "ledger: could not write the hook output\n".getBytes(StandardCharsets.UTF_8);

    private final HookClient hook;
    private final AgentProgram agentProgram;
    private final int maxStdinBytes;
    /**
     * When the host call began ({@link System#nanoTime}); the process of the client gives {@link #processStarted()}, since the
     * host counts its 10 seconds from the start of the process
     */
    private final LongSupplier began;

    /**
     * When the process of this client started, on the clock of {@link System#nanoTime}: the start of a JVM takes a part of the
     * 10 seconds of a hook too, under load a second or more, and the budget of the host call is to cover it.
     */
    static long processStarted() {
        long nowMillis = System.currentTimeMillis();
        long nowNanos = System.nanoTime();
        return startedNanos(ProcessHandle.current().info().startInstant().map(Instant::toEpochMilli).orElse(nowMillis), nowMillis,
                nowNanos);
    }

    /**
     * The moment {@code startMillis} on the clock of {@code nowNanos}: {@code startMillis} and {@code nowMillis} are wall clock
     * times (a platform that does not tell the start gives now), and the time between them is counted from 0 (a start after now
     * is a step of the clock) to {@link #BEFORE_MAIN_CAP_MILLIS}.
     */
    static long startedNanos(long startMillis, long nowMillis, long nowNanos) {
        return nowNanos - Math.clamp(nowMillis - startMillis, 0L, BEFORE_MAIN_CAP_MILLIS) * 1_000_000L;
    }

    /** Runs the command and returns the exit code of the process. */
    public int run(String[] arguments, InputStream in, PrintStream out, PrintStream err) {
        // the budget of a host call begins before its input is read: the host counts its 10 seconds from the start
        long began = this.began.getAsLong();
        try {
            if (arguments.length == 1 && STOP.equals(arguments[0])) {
                hook.stop();
                return 0;
            }
            if (arguments.length == 1 && START.equals(arguments[0])) {
                agentProgram.refresh();
                hook.start();
                return 0;
            }
            HookCall call = new HookCall(List.of(arguments),
                    hasInput(arguments) ? readBounded(in, maxStdinBytes) : new byte[0]);
            if (call.answeredBySilence()) {
                // the answer of the hook is known: no program is started or asked for it
                return 0;
            }
            HookAnswer answer = isOfAHost(arguments) ? hook.call(call, began) : callOfAPerson(call);
            if (answer.exit() == 0 && isConnect(arguments)) {
                answer = commandOfTheAgents();
            }
            out.write(answer.stdout(), 0, answer.stdout().length);
            out.flush();
            err.write(answer.stderr(), 0, answer.stderr().length);
            err.flush();
            if (answer.exit() == 0 && out.checkError()) {
                // output that could not be written (a closed pipe) turns a good answer into a failure, as it always did
                err.write(OUTPUT_FAILED, 0, OUTPUT_FAILED.length);
                err.flush();
                return EXIT_FAILED;
            }
            return answer.exit();
        } catch (ResidentException unavailable) {
            report(err, "ledger: the hook program is not available: " + unavailable.getMessage());
        } catch (FileSystemException refused) {
            // a file or a folder of the program that cannot be used, with its path and the reason
            report(err, "ledger: the hook program is not available: " + refused.getMessage());
        } catch (IOException failure) {
            report(err, "ledger: hook I/O failure: " + failure.getClass().getSimpleName());
        }
        return EXIT_FAILED;
    }

    /** No host waits for the answer, so a program that is not there gets the time to start that the word {@code start} gives it. */
    private HookAnswer callOfAPerson(HookCall call) throws ResidentException, IOException {
        hook.start();
        return hook.call(call);
    }

    /** What the owner of the PC puts into the settings of the agents; it holds no secret. */
    private HookAnswer commandOfTheAgents() throws IOException {
        agentProgram.install();
        return new HookAnswer(0, ("command: java -jar \"" + agentProgram.jar() + "\" " + HookCall.MCP + "\n")
                .getBytes(StandardCharsets.UTF_8), new byte[0]);
    }

    private static boolean isOfAHost(String[] arguments) {
        return arguments.length == 1 && HookCall.HOST_WORDS.contains(arguments[0]);
    }

    /**
     * Whether the command has an input: the event of a host, or the token of {@code connect}. Any other command that a person
     * types, and a {@code connect} that is not in its form, would wait for the end of the terminal for nothing.
     */
    private static boolean hasInput(String[] arguments) {
        return isOfAHost(arguments) || isConnect(arguments);
    }

    /** {@code connect <server-url>}; what the address is worth is for the resident program to say. */
    private static boolean isConnect(String[] arguments) {
        return arguments.length == 2 && HookCall.CONNECT.equals(arguments[0]) && !arguments[1].startsWith("-");
    }

    private static byte[] readBounded(InputStream in, int limit) throws IOException {
        byte[] bytes = in.readNBytes(limit + 1);
        if (bytes.length > limit) {
            throw new IOException("stdin exceeds maximum allowed size of " + limit + " bytes");
        }
        return bytes;
    }

    private static void report(PrintStream err, String message) {
        byte[] bytes = (message + "\n").getBytes(StandardCharsets.UTF_8);
        err.write(bytes, 0, bytes.length);
        err.flush();
    }
}
