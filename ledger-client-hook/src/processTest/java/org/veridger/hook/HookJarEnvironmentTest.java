// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ChildEnvironment;

/**
 * The environment that {@link HookJar} gives the light client holds one variable of each name, whatever the case in which the
 * test or the shell that started the tests wrote the names.
 */
@VeridgerKind("CLI")
@ExtendWith(HookExtension.class)
class HookJarEnvironmentTest {

    private static List<String> namesLike(Map<String, String> environment, String name) {
        return environment.keySet().stream().filter(name::equalsIgnoreCase).sorted().toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1347")
    @Test
    @DisplayName("HEI-03 the variables that a test gives the light client in another case than the ones of HookJar (ledger_hook_key_dir, Logging_Level_Org_Veridger_Hook_Resident) replace them: one name of each is left, with the value of the test, and no JVM option variable is left in any case")
    void oneVariableOfEachName(HookJar jar, TestWorkspace workspace) {
        String keys = workspace.root().resolve("other-keys").toString();
        ProcessBuilder builder = jar.builder(HookJar.JAVA, List.of(), Map.of("ledger_hook_key_dir", keys,
                "Logging_Level_Org_Veridger_Hook_Resident", "DEBUG"), workspace.work(), "codex");
        Map<String, String> environment = builder.environment();

        assertThat(namesLike(environment, HookJar.KEY_DIR_VARIABLE)).containsExactly("ledger_hook_key_dir");
        assertThat(environment).containsEntry("ledger_hook_key_dir", keys);
        assertThat(namesLike(environment, "LOGGING_LEVEL_ORG_VERIDGER_HOOK_RESIDENT"))
                .containsExactly("Logging_Level_Org_Veridger_Hook_Resident");
        assertThat(environment).containsEntry("Logging_Level_Org_Veridger_Hook_Resident", "DEBUG");
        assertThat(ChildEnvironment.JVM_OPTION_VARIABLES).allSatisfy(name -> assertThat(namesLike(environment, name)).isEmpty());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1348")
    @Test
    @DisplayName("HEI-11 the light client started without the key folder variable gets no LEDGER_HOOK_KEY_DIR and no other variable that could carry a setting (LEDGER_*, SPRING_*, LOGGING_*, DEBUG, TRACE in any case) but the start line level of the test, and its key folder is the default one of the home")
    void withoutTheKeyFolderVariable(HookJar jar, TestWorkspace workspace) {
        HookJar bare = jar.withoutKeyFolderVariable();
        Map<String, String> environment = bare.builder(HookJar.JAVA, List.of(), Map.of(), workspace.work(), "codex").environment();

        assertThat(namesLike(environment, HookJar.KEY_DIR_VARIABLE)).isEmpty();
        assertThat(environment.keySet().stream().filter(HookJar::isSettingVariable).toList())
                .containsExactly("LOGGING_LEVEL_ORG_VERIDGER_HOOK_RESIDENT");
        assertThat(environment).containsEntry("LOGGING_LEVEL_ORG_VERIDGER_HOOK_RESIDENT", "INFO");
        assertThat(bare.keyDirectory()).isEqualTo(workspace.home().resolve(".veridger").resolve("host-keys"));
        assertThat(jar.builder(HookJar.JAVA, List.of(), Map.of(), workspace.work(), "codex").environment())
                .as("the light client of the workspace keeps its key folder").containsEntry(HookJar.KEY_DIR_VARIABLE,
                        workspace.keys().toString());
        for (String name : List.of("LEDGER_HOOK_KEY_DIR", "ledger_hook_user_name", "Spring_Profiles_Active", "logging_level_root",
                "debug", "TRACE")) {
            assertThat(HookJar.isSettingVariable(name)).as(name).isTrue();
        }
        for (String name : List.of("PATH", "TEMP", "DEBUGGER", "MY_LEDGER_HOME", "JAVA_HOME")) {
            assertThat(HookJar.isSettingVariable(name)).as(name).isFalse();
        }
    }
}
