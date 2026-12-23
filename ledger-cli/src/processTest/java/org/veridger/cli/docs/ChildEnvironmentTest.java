// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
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
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.HostShells;

/**
 * The environment that a test gives a child process holds one variable of each name, whatever the case in which the shell that
 * started the tests handed the names down ({@link ChildEnvironment}).
 */
@VeridgerKind("CLI")
class ChildEnvironmentTest {

    private static List<String> namesLike(Map<String, String> environment, String name) {
        return environment.keySet().stream().filter(name::equalsIgnoreCase).sorted().toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-0069")
    @Test
    @DisplayName("a variable set by a test replaces every inherited name that differs from it in case only (PROGRAMFILES, programfiles), so one name with the new value is left, and the other variables keep their names and values")
    void replacesTheNamesOfAnotherCase() {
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

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-0067")
    @Test
    @DisplayName("a variable that the environment does not hold in any case is added, and the variables it holds are left as they were")
    void addsAMissingVariable() {
        Map<String, String> environment = new HashMap<>(Map.of("SYSTEMROOT", "C:/Windows", "ProgramFiles(x86)", "C:/x86"));

        ChildEnvironment.put(environment, "LOCALAPPDATA", "C:/test-local");
        ChildEnvironment.putAll(environment, Map.of());

        assertThat(environment).containsExactlyInAnyOrderEntriesOf(Map.of("SYSTEMROOT", "C:/Windows", "ProgramFiles(x86)", "C:/x86",
                "LOCALAPPDATA", "C:/test-local"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-0068")
    @Test
    @DisplayName("on Windows a child cmd.exe started with an environment that inherited PROGRAMFILES in capitals and was given ProgramFiles (and ProgramW6432, from which a 64-bit child takes it) by the test sees one ProgramFiles variable, with the value of the test")
    void theChildSeesOneVariable(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(HostShells.hasCmdExe(), "needs the cmd.exe of Windows");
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
        List<String> lines;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.ISO_8859_1)) {
            lines = processReader.lines()
                    .filter(line -> line.toLowerCase(Locale.ROOT).startsWith("programfiles=")).toList();
        }
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(lines).containsExactly("ProgramFiles=" + tmp);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-0066")
    @Test
    @DisplayName("HEI-01 removing a variable takes away every name that equals it without case (PSMODULEPATH, psmodulepath, classpath, Java_Tool_Options), as a shell may hand them down, and keeps every other variable with its name and value")
    void hei01_removesTheNamesOfEveryCase() {
        Map<String, String> environment = new HashMap<>(Map.of("PSMODULEPATH", "C:/modules", "psmodulepath", "C:/lower",
                "classpath", "C:/leak.jar", "Java_Tool_Options", "-Dleak=1", "_java_options", "-Dleak=2",
                "JDK_JAVA_OPTIONS", "-Dleak=3", "PATH", "C:/bin", "PSModulePathOther", "C:/kept"));

        ChildEnvironment.remove(environment, "PSModulePath");
        ChildEnvironment.remove(environment, ChildEnvironment.JVM_OPTION_VARIABLES);
        ChildEnvironment.remove(environment, "NOT_THERE");

        assertThat(environment).containsExactlyInAnyOrderEntriesOf(Map.of("PATH", "C:/bin", "PSModulePathOther", "C:/kept"));
        assertThat(ChildEnvironment.JVM_OPTION_VARIABLES).containsExactly("CLASSPATH", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS",
                "JDK_JAVA_OPTIONS");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-0065")
    @Test
    @DisplayName("HEI-02 on Windows a child cmd.exe whose environment inherited PSMODULEPATH, classpath and Java_Tool_Options in another case than the test names them sees none of them after the test removed PSModulePath and the JVM option variables")
    void hei02_theChildSeesNoRemovedVariable(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(HostShells.hasCmdExe(), "needs the cmd.exe of Windows");
        ProcessBuilder builder = new ProcessBuilder("cmd.exe", "/d", "/c", "set").redirectErrorStream(true);
        Map<String, String> environment = builder.environment();
        // the environment as another shell hands it down: the names in a case of their own
        ChildEnvironment.remove(environment, "PSModulePath", "CLASSPATH", "JAVA_TOOL_OPTIONS");
        environment.put("PSMODULEPATH", tmp.resolve("modules").toString());
        environment.put("classpath", tmp.resolve("leak.jar").toString());
        environment.put("Java_Tool_Options", "-Dleak=1");

        ChildEnvironment.remove(environment, "PSModulePath");
        ChildEnvironment.remove(environment, ChildEnvironment.JVM_OPTION_VARIABLES);

        Process process = builder.start();
        List<String> lines;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.ISO_8859_1)) {
            lines = processReader.lines()
                    .map(line -> line.toUpperCase(Locale.ROOT))
                    .filter(line -> line.startsWith("PSMODULEPATH=") || line.startsWith("CLASSPATH=")
                            || line.startsWith("JAVA_TOOL_OPTIONS="))
                    .toList();
        }
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(lines).isEmpty();
    }
}
