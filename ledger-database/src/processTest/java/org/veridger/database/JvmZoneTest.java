// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.UtcSessionCheck;
import org.veridger.database.time.JvmZone;
import org.veridger.testing.ChildProcesses;

/**
 * the products run in UTC whatever time zone the host has. The default zone of a JVM comes from the operating system
 * (or from {@code -Duser.timezone}); the database layer refuses to run in another one ({@code JVM_ZONE_NOT_UTC}), so a command
 * given as the README gives it ({@code java -jar ledger-cli.jar <command>}) failed on every host whose zone is not UTC. The entry
 * point of each program now makes the zone of its own JVM UTC before anything reads it ({@link JvmZone#pinUtc}).
 *
 * <p>The zone of a JVM is read once, so the test starts a child JVM that runs what an entry point runs. Its host zone is not UTC:
 * it is {@code Asia/Seoul}, given by the same property the operating system's zone becomes.
 */
@VeridgerKind("CLI")
class JvmZoneTest {

    /** What the entry point of a program does first, and then the check of the database layer; the zone goes into the given file. */
    public static final class EntryPoint {

        static void main(String[] arguments) throws IOException {
            JvmZone.pinUtc();
            UtcSessionCheck.verifyJvmZone();
            Files.writeString(Path.of(arguments[0]), TimeZone.getDefault().getID(), StandardCharsets.UTF_8);
        }
    }

    /** What an entry point that leaves the zone to the host does (the program as it was). */
    public static final class EntryPointWithoutPin {

        static void main() {
            UtcSessionCheck.verifyJvmZone();
        }
    }

    @TempDir
    private Path temp;

    private record Ran(int exit, String output) {
    }

    private static Ran runInHostZone(Class<?> main, String... arguments) throws IOException, InterruptedException {
        Path java = Path.of(ProcessHandle.current().info().command().orElseThrow());
        List<String> command = new ArrayList<>(List.of(java.toString(), "-Duser.timezone=Asia/Seoul", "-cp",
                System.getProperty("java.class.path"), main.getName()));
        command.addAll(List.of(arguments));
        try (ChildProcesses children = new ChildProcesses()) {
            Process process = children.start(new ProcessBuilder(command).redirectErrorStream(true));
            String output;
            try (BufferedReader reader = process.inputReader(StandardCharsets.UTF_8)) {
                output = reader.lines().collect(Collectors.joining("\n"));
            }
            assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
            return new Ran(process.exitValue(), output);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1396")
    @Test
    @DisplayName("a program whose host zone is Asia/Seoul runs in UTC after the entry point has pinned the zone: the database layer's JVM "
            + "zone check passes")
    void theEntryPointPinsUtcWhateverTheHostZoneIs() throws Exception {
        Path zone = temp.resolve("zone.txt");
        Ran ran = runInHostZone(EntryPoint.class, zone.toString());

        assertThat(ran.exit()).as(ran.output()).isZero();
        assertThat(zone).hasContent("UTC");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1397")
    @Test
    @DisplayName("the check itself is kept: a JVM whose zone is not UTC and that did not pin it is still refused (JVM_ZONE_NOT_UTC)")
    void theCheckStillRefusesAnUnpinnedZone() throws Exception {
        Ran ran = runInHostZone(EntryPointWithoutPin.class);

        assertThat(ran.exit()).isNotZero();
        assertThat(ran.output()).contains("JVM_ZONE_NOT_UTC");
    }
}
