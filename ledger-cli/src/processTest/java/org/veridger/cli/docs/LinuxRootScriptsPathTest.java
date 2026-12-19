// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The Linux installer and the host updater run as root. They take every program from the system folders, as sudo and systemd
 * set them, and keep their temporary files below the sticky {@code /tmp}, whatever {@code PATH} and {@code TMPDIR} the caller
 * had: a folder of the caller that comes first in {@code PATH} cannot put a program of its own (a {@code systemctl}, a
 * {@code java}) in their place, and a temporary folder of the caller cannot be swapped under them.
 */
class LinuxRootScriptsPathTest {

    private static final String SYSTEM_PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin";
    private static final String END_OF_PRELUDE = "export TMPDIR\n";

    @ParameterizedTest
    @ValueSource(strings = {"deploy/install.sh", "deploy/veridger-updater.sh"})
    @DisplayName("the root scripts set PATH to the system folders and TMPDIR to /tmp right after their shell options, before any other line")
    void theRootScriptsPinPathAndTmpdirFirst(String script) {
        String text = Repository.read(script).replace("\r\n", "\n");
        int options = text.indexOf("set -eu\numask 022\n");
        int end = text.indexOf(END_OF_PRELUDE);

        assertThat(options).as("%s sets its shell options", script).isPositive();
        assertThat(end).as("%s exports TMPDIR", script).isGreaterThan(options);
        String prelude = text.substring(options, end + END_OF_PRELUDE.length());
        assertThat(prelude.lines().filter(line -> !line.startsWith("#")).toList()).containsExactly("set -eu", "umask 022",
                "PATH=" + SYSTEM_PATH, "export PATH", "TMPDIR=/tmp", "export TMPDIR");
        String before = text.substring(0, options);
        assertThat(before.lines().filter(line -> !line.isBlank() && !line.startsWith("#")).toList())
                .as("nothing runs before the prelude").isEmpty();
        assertThat(text.indexOf("PATH=")).as("no other PATH before the pinned one").isEqualTo(text.indexOf("PATH=" + SYSTEM_PATH));
    }

    @ParameterizedTest
    @ValueSource(strings = {"deploy/install.sh", "deploy/veridger-updater.sh"})
    @DisplayName("run with a PATH and a TMPDIR of the caller that hold a decoy systemctl and java, the prelude of the root scripts finds neither decoy and uses /tmp")
    void thePreludeIgnoresTheProgramsAndTheTemporaryFolderOfTheCaller(String script, @TempDir Path tmp) throws Exception {
        assumeShell();
        Path decoys = Files.createDirectories(tmp.resolve("decoys"));
        for (String program : List.of("systemctl", "java", "curl", "ssh-keygen", "mktemp")) {
            Path decoy = decoys.resolve(program);
            Files.writeString(decoy, "#!/bin/sh\necho DECOY\n", StandardCharsets.UTF_8);
            assertThat(decoy.toFile().setExecutable(true)).isTrue();
        }
        String text = Repository.read(script).replace("\r\n", "\n");
        assertThat(text).as("%s exports TMPDIR", script).contains(END_OF_PRELUDE);
        String prelude = text.substring(0, text.indexOf(END_OF_PRELUDE) + END_OF_PRELUDE.length());
        Path probe = tmp.resolve("probe.sh");
        // the caller: its own folder first in PATH and its own temporary folder; without the prelude its systemctl is the one found
        String caller = """
                decoys=$(cd "$(dirname "$0")/decoys" && pwd)
                PATH="$decoys:$PATH"
                export PATH
                TMPDIR="$decoys"
                export TMPDIR
                printf 'BEFORE %s\\n' "$(command -v systemctl)"
                """;
        Files.writeString(probe, caller + prelude + """
                printf 'PATH=%s\\n' "$PATH"
                printf 'TMPDIR=%s\\n' "$TMPDIR"
                for program in systemctl java curl ssh-keygen mktemp; do
                  found=$(command -v "$program" || true)
                  printf 'FOUND %s=%s\\n' "$program" "$found"
                done
                """, StandardCharsets.UTF_8);

        ProcessBuilder builder = new ProcessBuilder("sh", slash(probe)).redirectErrorStream(true);
        Process process = builder.start();
        String out;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            out = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as(out).isTrue();

        assertThat(process.exitValue()).as(out).isZero();
        String before = out.lines().filter(line -> line.startsWith("BEFORE ")).findFirst().orElse("");
        assertThat(before).as("the decoy of the caller is found before the prelude").endsWith("/decoys/systemctl");
        String after = out.substring(out.indexOf("PATH="));
        assertThat(after).contains("PATH=" + SYSTEM_PATH + "\n", "TMPDIR=/tmp\n").doesNotContain("decoys");
        assertThat(after.lines().filter(line -> line.startsWith("FOUND ")).count()).isEqualTo(5);
    }

    private static void assumeShell() throws Exception {
        try {
            Process probe = new ProcessBuilder("sh", "-c", "exit 0").start();
            assertThat(probe.waitFor(20, TimeUnit.SECONDS)).isTrue();
        } catch (IOException noShell) {
            Assumptions.abort("needs a POSIX sh");
        }
    }

    private static String slash(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/');
    }
}
