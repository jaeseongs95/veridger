// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import tools.jackson.databind.JsonNode;

/**
 * HK-055: the settings of the hook come from the jar, the environment and the system properties, never from the working
 * directory. A host starts the hook in the directory of the project the user works on, which may be a clone of someone
 * else's repository with an {@code application.properties} or a {@code config/application.properties} of its own (Spring
 * Boot reads {@code ./} and {@code ./config/} by default).
 *
 * <p>The resident program that answers the calls is started first, in a directory of such a project, and is ready before the
 * call ({@link HookJar#startResidentIn}): the subject is what the files of a project do to the program and to the client, not
 * how long a start by a call takes (HK-017, REM-008), and the program reads its settings from its jar even when its working
 * directory is the project (the light client starts it in the temporary folder of the system).
 */
@ExtendWith(HookExtension.class)
class ConfigurationIsolationTest {

    /** What a project could carry to hurt: output on stdout, a key owner nobody is, another key folder. */
    private static final String HOSTILE = "spring.main.banner-mode=console\nspring.main.log-startup-info=true\n"
            + "logging.level.root=DEBUG\nledger.hook.user-name=nobody-by-this-name\nledger.hook.key-dir=hostile-keys\n";

    private static final Map<String, String> PROJECT_FILES = Map.of(
            "application.properties", HOSTILE,
            "config/application.properties", HOSTILE,
            "config/application.yml", "spring:\n  main:\n    banner-mode: console\n");

    @Test
    @DisplayName("HK-055 real jar started in a directory with application.properties files of its own: not one byte on stdout and none on stderr for empty input")
    void emptyInputInAProjectDirectory(HookJar jar) throws IOException {
        jar.startResidentIn(jar.projectDirectory(PROJECT_FILES));
        Run run = jar.start(HookJar.JAVA, List.of(), Map.of(), PROJECT_FILES, new byte[0], "claude").run();
        assertThat(run.stdout()).as("stdout bytes").isEmpty();
        assertThat(run.stderr()).as("stderr bytes").isEmpty();
        assertThat(run.exit()).isZero();
    }

    @Test
    @DisplayName("HK-055 real jar in a project directory: host-key still prints its three lines for the real account, and the key is made in the folder of the environment variable, not in the folder of the project")
    void hostKeyIgnoresTheSettingsOfTheProject(HookJar jar) throws IOException {
        jar.startResidentIn(jar.projectDirectory(PROJECT_FILES));
        Run run = jar.start(HookJar.JAVA, List.of(), Map.of(), PROJECT_FILES, new byte[0], "host-key", "ledger").run();
        assertThat(run.stderr()).as("stderr bytes").isEmpty();
        assertThat(run.exit()).isZero();
        assertThat(run.out()).matches("server: ledger\npublic-key: [A-Za-z0-9+/=]+\nfingerprint: [0-9a-f]{64}\n");
        assertThat(jar.keyDirectory().resolve(Attestations.keyFileName("ledger"))).isRegularFile();
        assertThat(jar.workingDirectories()).allSatisfy(directory -> assertThat(directory.resolve("hostile-keys")).doesNotExist());
    }

    @Test
    @DisplayName("HK-055 real jar in a project directory: stamping still outputs clean JSON on stdout with zero banner/log contamination, signed with the key of the folder of the environment variable")
    void settingsOfTheProjectAreNotUsed(HookJar jar) throws IOException {
        jar.startResidentIn(jar.projectDirectory(PROJECT_FILES));
        ClaudeHost claude = new ClaudeHost();
        JsonNode input = Json.of("{\"note\":\"isolated\"}");
        Run run = jar.start(HookJar.JAVA, List.of(), Map.of(), PROJECT_FILES,
                claude.event(claude.toolName("issue_save"), input), "claude").run();
        assertThat(run.stderr()).as("stderr bytes").isEmpty();
        assertThat(run.exit()).isZero();
        Attestations.Stamp stamp = jar.stamp(claude, "issue_save", input, run);
        assertThat(run.document()).isEqualTo(claude.allowed(input, stamp.token()));
        assertThat(jar.workingDirectories()).allSatisfy(directory -> assertThat(directory.resolve("hostile-keys")).doesNotExist());
    }
}
