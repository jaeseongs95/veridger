// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.veridger.testing.Waits;

/** A real process that does nothing for a time: the live process that an address file names in the place of a resident program. */
final class SleepingProcess implements AutoCloseable {

    /** Longer than any test needs its process: the test ends it. */
    static final Duration UNTIL_ENDED = Duration.ofSeconds(30);

    private final Process process;

    SleepingProcess(Duration life) throws IOException {
        process = new ProcessBuilder(ClientSetup.currentJava().toString(), "-XX:+UseSerialGC", "-Xmx64m",
                "-cp", System.getProperty("java.class.path"), Target.class.getName(), Long.toString(life.toMillis()))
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

    /** The process ended, or ends within 5 s, without the close of this object. */
    void assertEnded() throws InterruptedException {
        assertThat(process.waitFor(5, TimeUnit.SECONDS)).as("the process ended").isTrue();
        assertThat(process.isAlive()).isFalse();
    }

    @Override
    public void close() {
        end();
        process.onExit().orTimeout(5, TimeUnit.SECONDS).exceptionally(_ -> process).join();
    }

    /** What the process runs. */
    public static final class Target {

        static void main(String[] args) throws InterruptedException {
            Waits.hang(Duration.ofMillis(Long.parseLong(args[0])));
        }
    }
}
