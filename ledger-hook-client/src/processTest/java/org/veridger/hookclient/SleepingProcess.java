// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.Waits;

/** A real process that does nothing until it is ended: the live process that an address file names in the place of a resident program. */
final class SleepingProcess implements AutoCloseable {

    /** Longer than any test waits for its process: the test ends it, and one that nothing ends does not end by itself in time. */
    private static final Duration UNTIL_ENDED = Duration.ofMinutes(10);

    private final Process process;

    SleepingProcess() throws IOException {
        process = new ProcessBuilder(ClientSetup.currentJava().toString(), "-XX:+UseSerialGC", "-Xmx64m",
                "-cp", System.getProperty("java.class.path"), Target.class.getName(), Long.toString(UNTIL_ENDED.toMillis()))
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
    }

    /** The address that names this process as the program of {@code build} at {@code port}. */
    ResidentAddress address(int port, String build) {
        return new ResidentAddress(port, process.pid(), process.info().startInstant().map(Instant::toEpochMilli).orElse(0L), build,
                ClientSetup.SECRET);
    }

    void end() {
        process.destroyForcibly();
    }

    /** The process ended, or ends while the test waits, without the close of this object. */
    void assertEnded() throws InterruptedException {
        assertThat(process.waitFor(Waits.STUCK)).as("the process ended").isTrue();
        assertThat(process.isAlive()).isFalse();
    }

    @Override
    public void close() {
        try (ChildProcesses children = new ChildProcesses()) {
            children.track(process);
        }
    }

    /** What the process runs. */
    public static final class Target {

        static void main(String[] args) throws InterruptedException {
            Waits.hang(Duration.ofMillis(Long.parseLong(args[0])));
        }
    }
}
