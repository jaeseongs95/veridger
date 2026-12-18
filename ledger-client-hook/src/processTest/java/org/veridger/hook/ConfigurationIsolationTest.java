// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * Boot reads {@code ./} and {@code ./config/} by default); the test gives the same files to the temporary folder of the system,
 * the working directory of the resident program, as well.
 *
 * <p>The light client runs the way a host runs it: in a project directory with hostile settings files, and without
 * {@code LEDGER_HOOK_KEY_DIR} (an environment variable would win over a settings file and hide a key folder that a file names).
 * Its temporary folder ({@code java.io.tmpdir}) is a directory with the same files. The resident program is started by the word
 * {@code start}, the product path ({@code ResidentLauncher}, which starts it in that temporary folder), and is ready before the
 * calls, so the outcome does not depend on how long a start takes on a loaded machine (HK-017, REM-008). The log of the program
 * is read as well: a settings file that was read would show there (a DEBUG line), not on the output of a call.
 */
@ExtendWith(HookExtension.class)
class ConfigurationIsolationTest {

    /** What a project could carry to hurt: output on stdout, a key owner nobody is, another key folder. */
    private static final String HOSTILE = """
            spring.main.banner-mode=console
            spring.main.log-startup-info=true
            logging.level.root=DEBUG
            ledger.hook.user-name=nobody-by-this-name
            ledger.hook.key-dir=hostile-keys
            """;

    private static final Map<String, String> PROJECT_FILES = Map.of(
            "application.properties", HOSTILE,
            "config/application.properties", HOSTILE,
            "config/application.yml", "spring:\n  main:\n    banner-mode: console\n");

    /** The light client of the workspace without the key folder variable, with a temporary folder that holds the hostile files. */
    private record Isolated(HookJar jar, List<String> jvmArgs) {

        static Isolated of(HookJar workspaceJar) throws IOException {
            HookJar jar = workspaceJar.withoutKeyFolderVariable();
            Path temporary = jar.projectDirectory(PROJECT_FILES);
            return new Isolated(jar, List.of("-Djava.io.tmpdir=" + temporary));
        }

        /** A call of the light client in a new project directory with the hostile files. */
        Run run(byte[] stdin, String... args) throws IOException {
            return jar.start(HookJar.JAVA, jvmArgs, Map.of(), PROJECT_FILES, stdin, args).run();
        }

        /** The word {@code start} in a project directory: the resident program runs and is ready when it returns. */
        Isolated started() throws IOException {
            Run started = run(new byte[0], "start");
            assertThat(started.exit()).as("start: " + started.err()).isZero();
            assertThat(started.stdout()).as("start stdout").isEmpty();
            return this;
        }

        /** The log of the one resident program: it logged its start, and nothing that a settings file of a folder asked for. */
        void residentLogIsClean() throws IOException {
            List<Path> states = Residents.stateFolders(jar.home());
            assertThat(states).as("one state folder, the one of the default key folder").hasSize(1);
            String log = Files.readString(states.getFirst().resolve("resident.log"), StandardCharsets.UTF_8);
            assertThat(log).as("the log of the program").contains(Residents.START_LINE);
            assertThat(log.lines().toList()).as("the log of the program").noneMatch(line -> line.contains(" DEBUG ")
                    || line.contains(" TRACE ") || line.contains(":: Spring Boot ::") || line.contains("Starting ")
                    || line.contains("Started "));
        }

        void noHostileKeyFolder() throws IOException {
            assertThat(jar.workingDirectories()).as("the project directories and the temporary folder").hasSizeGreaterThan(1)
                    .allSatisfy(directory -> assertThat(directory.resolve("hostile-keys")).doesNotExist());
        }
    }

    @Test
    @DisplayName("HK-055 / HEI-10 real jar in a project directory (no key folder variable, a temporary folder with the same files): empty input gives not one byte on stdout and none on stderr, exit 0, and starts no resident program")
    void emptyInputInAProjectDirectory(HookJar workspaceJar) throws IOException {
        Isolated isolated = Isolated.of(workspaceJar);
        Run run = isolated.run(new byte[0], "claude");
        assertThat(run.stdout()).as("stdout bytes").isEmpty();
        assertThat(run.stderr()).as("stderr bytes").isEmpty();
        assertThat(run.exit()).isZero();
        assertThat(Residents.stateFolders(isolated.jar().home())).as("no resident program was started").isEmpty();
        assertThat(isolated.jar().home().resolve(".veridger")).as("no state and no copy of the program").doesNotExist();
    }

    @Test
    @DisplayName("HK-055 real jar in a project directory, resident program started by start in a temporary folder with the same files, no key folder variable: host-key prints its three lines for the real account, the key is made in the default key folder of the home, no hostile key folder exists and the log of the program holds no DEBUG line")
    void hostKeyIgnoresTheSettingsOfTheProject(HookJar workspaceJar) throws IOException {
        Isolated isolated = Isolated.of(workspaceJar).started();
        Run run = isolated.run(new byte[0], "host-key", "ledger");
        assertThat(run.stderr()).as("stderr bytes").isEmpty();
        assertThat(run.exit()).isZero();
        assertThat(run.out()).matches("server: ledger\npublic-key: [A-Za-z0-9+/=]+\nfingerprint: [0-9a-f]{64}\n");
        assertThat(isolated.jar().keyDirectory()).isEqualTo(isolated.jar().home().resolve(".veridger").resolve("host-keys"));
        assertThat(isolated.jar().keyDirectory().resolve(Attestations.keyFileName("ledger"))).isRegularFile();
        isolated.noHostileKeyFolder();
        isolated.residentLogIsClean();
    }

    @Test
    @DisplayName("HK-055 real jar in a project directory, resident program started by start in a temporary folder with the same files, no key folder variable: stamping outputs clean JSON on stdout, signed with the key of the default key folder of the home, and the log of the program holds no DEBUG line")
    void settingsOfTheProjectAreNotUsed(HookJar workspaceJar) throws IOException {
        Isolated isolated = Isolated.of(workspaceJar).started();
        ClaudeHost claude = new ClaudeHost();
        JsonNode input = Json.of("{\"note\":\"isolated\"}");
        Run run = isolated.run(claude.event(claude.toolName("issue_save"), input), "claude");
        assertThat(run.stderr()).as("stderr bytes").isEmpty();
        assertThat(run.exit()).isZero();
        Attestations.Stamp stamp = isolated.jar().stamp(claude, "issue_save", input, run);
        assertThat(run.document()).isEqualTo(claude.allowed(input, stamp.token()));
        isolated.noHostileKeyFolder();
        isolated.residentLogIsClean();
    }
}
