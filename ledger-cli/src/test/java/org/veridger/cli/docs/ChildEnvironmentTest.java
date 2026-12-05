// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.ChildEnvironment;

/**
 * The environment that a test gives a child process holds one variable of each name, whatever the case in which the shell that
 * started the tests handed the names down ({@link ChildEnvironment}).
 */
class ChildEnvironmentTest {

    private static List<String> namesLike(Map<String, String> environment, String name) {
        return environment.keySet().stream().filter(name::equalsIgnoreCase).sorted().toList();
    }

    @Test
    @DisplayName("I0246-01 (I-0246) a variable set by a test replaces every inherited name that differs from it in case only (PROGRAMFILES, programfiles), so one name with the new value is left, and the other variables keep their names and values")
    void i0246_01_replacesTheNamesOfAnotherCase() {
        Map<String, String> environment = new HashMap<>(Map.of("PROGRAMFILES", "C:/inherited", "programfiles", "C:/lower",
                "ProgramW6432", "C:/w6432", "TEMP", "C:/temp", "PATH", "C:/bin"));

        ChildEnvironment.put(environment, "ProgramFiles", "C:/test");
        ChildEnvironment.putAll(environment, Map.of("Path", "C:/test-bin", "temp", "C:/test-temp"));

        assertThat(namesLike(environment, "ProgramFiles")).containsExactly("ProgramFiles");
        assertThat(namesLike(environment, "PATH")).containsExactly("Path");
        assertThat(namesLike(environment, "TEMP")).containsExactly("temp");
        assertThat(environment).containsExactlyInAnyOrderEntriesOf(Map.of("ProgramFiles", "C:/test", "Path", "C:/test-bin",
                "temp", "C:/test-temp", "ProgramW6432", "C:/w6432"));
    }

    @Test
    @DisplayName("I0246-02 (I-0246) a variable that the environment does not hold in any case is added, and the variables it holds are left as they were")
    void i0246_02_addsAMissingVariable() {
        Map<String, String> environment = new HashMap<>(Map.of("SYSTEMROOT", "C:/Windows", "ProgramFiles(x86)", "C:/x86"));

        ChildEnvironment.put(environment, "LOCALAPPDATA", "C:/test-local");
        ChildEnvironment.putAll(environment, Map.of());

        assertThat(environment).containsExactlyInAnyOrderEntriesOf(Map.of("SYSTEMROOT", "C:/Windows", "ProgramFiles(x86)", "C:/x86",
                "LOCALAPPDATA", "C:/test-local"));
    }

    @Test
    @DisplayName("I0246-03 (I-0246) on Windows a child cmd.exe started with an environment that inherited PROGRAMFILES in capitals and was given ProgramFiles (and ProgramW6432, from which a 64-bit child takes it) by the test sees one ProgramFiles variable, with the value of the test")
    void i0246_03_theChildSeesOneVariable(@TempDir Path tmp) throws Exception {
        var views = tmp.getFileSystem().supportedFileAttributeViews();
        Assumptions.assumeTrue(views.contains("acl") && !views.contains("posix"), "needs the cmd.exe of Windows");
        ProcessBuilder builder = new ProcessBuilder("cmd.exe", "/d", "/c", "set").redirectErrorStream(true);
        Map<String, String> environment = builder.environment();
        // the environment as Git Bash hands it down: the name in capitals only
        String inherited = environment.getOrDefault("ProgramFiles", "C:\\Program Files");
        environment.keySet().removeIf("ProgramFiles"::equalsIgnoreCase);
        environment.put("PROGRAMFILES", inherited);

        // a 64-bit child takes its ProgramFiles from ProgramW6432, so the test sets both, as the installer runs do
        ChildEnvironment.put(environment, "ProgramFiles", tmp.toString());
        ChildEnvironment.put(environment, "ProgramW6432", tmp.toString());

        Process process = builder.start();
        List<String> lines = process.inputReader(StandardCharsets.ISO_8859_1).lines()
                .filter(line -> line.toLowerCase(Locale.ROOT).startsWith("programfiles=")).toList();
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(lines).containsExactly("ProgramFiles=" + tmp);
    }
}
