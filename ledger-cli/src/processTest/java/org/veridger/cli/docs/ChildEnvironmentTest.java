// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ChildEnvironment;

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
}
