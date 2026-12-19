// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.files.ProcessAccount;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.Waits;
import java.time.Duration;

/**
 * on POSIX hosts: the resident program is started in a session of its own, so that a terminal that is closed (it hangs up
 * the session that the installer ran in) does not end it. The programs here are shell scripts; the session and the process group
 * of a process are read with {@code ps -o sid= -o pgid=}, so the tests run where {@code ps} knows the session (Linux) and are
 * skipped elsewhere. The program that the launcher starts in the first test never becomes ready (it is no resident program): the
 * call gives up after its deadline and the test ends the program.
 */
class ResidentDetachTest {

    private static List<String> ps(long pid) throws Exception {
        Process process = new ProcessBuilder("ps", "-o", "sid=", "-o", "pgid=", "-p", Long.toString(pid))
                .redirectErrorStream(true).start();
        String output;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            output = processReader.lines().collect(Collectors.joining(" ")).strip();
        }
        assertThat(process.waitFor(20, TimeUnit.SECONDS)).isTrue();
        return process.exitValue() == 0 && !output.isEmpty() ? List.of(output.split("\\s+")) : List.of();
    }

    private static List<String> requirePs() throws Exception {
        Assumptions.assumeTrue(Files.isExecutable(Path.of("/bin/ps")) || Files.isExecutable(Path.of("/usr/bin/ps")), "needs ps");
        List<String> own = ps(ProcessHandle.current().pid());
        Assumptions.assumeTrue(own.size() == 2 && !"0".equals(own.getFirst()), "needs a POSIX host whose ps knows the session");
        return own;
    }

    private static Path script(Path file, String body) throws IOException {
        Files.writeString(file, "#!/bin/sh\n" + body, StandardCharsets.UTF_8);
        assertThat(file.toFile().setExecutable(true)).isTrue();
        return file;
    }

    /** Waits until the script has written its whole line to the file (an echo writes the line with its end in one write). */
    private static void awaitFile(Path file) throws Exception {
        Waits.untilOrFail("the line of " + file, Duration.ofSeconds(20),
                () -> Files.exists(file) && Files.readString(file).endsWith("\n"));
    }

    @Test
    @DisplayName("the resident program is started in a session and a process group of its own, not those of the client")
    void theProgramIsStartedInASessionOfItsOwn(@TempDir Path dir) throws Exception {
        List<String> client = requirePs();
        Path home = Files.createDirectories(dir.resolve("home"));
        Path tmp = Files.createDirectories(dir.resolve("tmp"));
        Path keyDir = Files.createDirectories(dir.resolve("keys"));
        Path written = dir.resolve("where.txt");
        // the "java" of the test: writes its pid, session and process group, then stays (the program that never gets ready)
        Path java = script(dir.resolve("fake-java"), "echo \"$$ $(ps -o sid= -o pgid= -p $$)\" > '" + written + ".tmp'\nmv '" + written
                + ".tmp' '" + written + "'\nexec sleep 30\n");
        Path clientJar = dir.resolve("ledger-hook-client.jar");
        Files.writeString(clientJar, "client-jar-placeholder", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve(ResidentJar.FILE_NAME), "resident-build", StandardCharsets.UTF_8);
        ClientEnvironment environment = new ClientEnvironment(home.toString(), ProcessAccount.name().orElse(""),
                keyDir.toString(), java, tmp, clientJar);
        StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
        ResidentJar jar = ResidentJar.besideClient(clientJar);
        ResidentProcess processes = new ResidentProcess();
        AddressFile addressFile = new AddressFile(state.addressFile());
        ResidentLauncher launcher = new ResidentLauncher(state, environment, jar, new ResidentFinder(addressFile, processes),
                new ResidentClient(new Wire(), 2000), processes, addressFile);

        assertThatThrownBy(() -> launcher.ensureRunning(1500)).isInstanceOf(ResidentException.class)
                .hasMessageContaining("did not get ready");

        awaitFile(written);
        String[] facts = Files.readString(written).strip().split("\\s+");
        long pid = Long.parseLong(facts[0]);
        try {
            assertThat(facts[1]).as("the session of the program is not the session of the client").isNotEqualTo(client.get(0));
            assertThat(facts[2]).as("the process group of the program is not the group of the client").isNotEqualTo(client.get(1));
            assertThat(facts[1]).as("the program leads its own session").isEqualTo(Long.toString(pid));
        } finally {
            ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly);
        }
    }

    /** Runs the detach script with the PATH of the test; the program is a script of the test. */
    private static Process runDetached(Path program, String path) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(ResidentLauncher.detached(List.of(program.toString())))
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        ChildEnvironment.put(builder.environment(), "PATH", path);
        return builder.start();
    }

    @Test
    @DisplayName("on a host with neither setsid nor perl the program ignores SIGHUP, which a closed terminal sends (the one thing that remains)")
    void withoutSetsidTheProgramIgnoresHangup(@TempDir Path dir) throws Exception {
        requirePs();
        Path pidFile = dir.resolve("pid.txt");
        Path aliveFile = dir.resolve("alive.txt");
        // with an empty PATH no command is found but the ones by absolute path: the program waits a little, then says that it lives
        Path program = script(dir.resolve("program"), "echo $$ > '" + pidFile + "'\n/bin/sleep 3\necho alive > '" + aliveFile + "'\n");

        Process process = runDetached(program, dir.resolve("empty").toString());
        awaitFile(pidFile);
        String pid = Files.readString(pidFile).strip();
        Process hangup = new ProcessBuilder("kill", "-HUP", pid).start();
        assertThat(hangup.waitFor(20, TimeUnit.SECONDS)).isTrue();

        assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(aliveFile).as("the program lived on after SIGHUP").exists();
    }

    @Test
    @DisplayName("on a host without the setsid command the program still leads a session of its own, through the setsid of Perl")
    void withoutTheSetsidCommandPerlMakesTheSession(@TempDir Path dir) throws Exception {
        List<String> client = requirePs();
        Path perl = Path.of("/usr/bin/perl");
        Path psCommand = Path.of("/bin/ps");
        Assumptions.assumeTrue(Files.isExecutable(perl) && Files.isExecutable(psCommand), "needs perl and ps");
        Path bin = Files.createDirectories(dir.resolve("bin"));
        Files.createSymbolicLink(bin.resolve("perl"), perl);
        Path written = dir.resolve("session.txt");
        Path program = script(dir.resolve("program"), "echo \"$$ $(/bin/ps -o sid= -p $$)\" > '" + written + "'\n");

        Process process = runDetached(program, bin.toString());

        assertThat(process.waitFor(20, TimeUnit.SECONDS)).isTrue();
        String[] facts = Files.readString(written).strip().split("\\s+");
        assertThat(facts[1]).as("the program is the leader of its session").isEqualTo(facts[0]);
        assertThat(facts[1]).isNotEqualTo(client.getFirst());
    }
}
