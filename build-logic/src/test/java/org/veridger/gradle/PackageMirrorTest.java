// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The init script of {@code configure-nexus-gradle-mirror.sh} in a real build. The mirror is a closed port of this computer: every
 * build here fails, and its message tells where Gradle looked or why it did not look at all.
 */
@VeridgerKind("INT")
class PackageMirrorTest {

    private static final String MIRROR = "https://127.0.0.1:1";
    /** The Gradle home of these builds, which outlives a test: a daemon holds files of it for a moment after its build. */
    private static final Path GRADLE_HOME = Path.of("build", "test-kit").toAbsolutePath();

    @TempDir
    private Path work;

    @BeforeEach
    void writeTheProject() throws IOException {
        String script = Files.readString(Path.of("..", ".github", "scripts", "configure-nexus-gradle-mirror.sh"));
        String start = "<<'EOF' > \"$gradle_home/init.d/nexus-mirror.gradle.kts\"\n";
        assertThat(script).contains(start);
        int from = script.indexOf(start) + start.length();
        Files.writeString(work.resolve("mirror.init.gradle.kts"), script.substring(from, script.indexOf("\nEOF\n", from)));
        Files.writeString(work.resolve("settings.gradle"), "");
    }

    private String failure(String url, String required, String... more) {
        Map<String, String> environment = new HashMap<>(System.getenv());
        environment.putAll(Map.of("NEXUS_MIRROR_URL", url, "NEXUS_MIRROR_USER", "reader", "NEXUS_MIRROR_PASSWORD", "word",
                "NEXUS_MIRROR_REQUIRED", required));
        return GradleRunner.create().withProjectDir(work.toFile()).withTestKitDir(GRADLE_HOME.toFile()).withEnvironment(environment)
                
                .withArguments(Stream.concat(Stream.of("--init-script", "mirror.init.gradle.kts", "help"), Stream.of(more)).toList())
                .buildAndFail().getOutput();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10344")
    @Test
    @DisplayName("a plugin is looked up on the mirror, although no script names the plugin portal, which Gradle adds by itself")
    void thePluginPortalIsTheMirror() throws IOException {
        Files.writeString(work.resolve("build.gradle"), "plugins { id 'org.example.none' version '1' }\n");

        assertThat(failure(MIRROR, "true")).contains("Gradle Central Plugin Repository(" + MIRROR + "/repository/gradle-plugins/)");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10345")
    @Test
    @DisplayName("a library is looked up on the mirror, and a build that must use it stops at a repository elsewhere before it asks there")
    void aRepositoryElsewhereStopsTheBuild() throws IOException {
        Files.writeString(work.resolve("build.gradle"), """
                repositories {
                    mavenCentral()
                }
                configurations { wanted }
                dependencies { wanted 'org.example:none:1' }
                configurations.wanted.files
                """);
        assertThat(failure(MIRROR, "true")).contains(MIRROR + "/repository/maven-public/org/example/none/");
        assertThat(failure(MIRROR, "true", "--isolated-projects")).as("projects that are configured apart from each other")
                .contains(MIRROR + "/repository/maven-public/org/example/none/");

        Files.writeString(work.resolve("settings.gradle"), """
                dependencyResolutionManagement {
                    repositories {
                        maven {
                            name = 'elsewhere'
                            url = 'https://repository.example.test/maven'
                        }
                    }
                }
                """);
        assertThat(failure(MIRROR, "true")).contains("The repository 'elsewhere' is not on the package mirror")
                .doesNotContain("Could not");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10346")
    @Test
    @DisplayName("a build that must use the mirror and got no address stops before it reads the settings of the project")
    void aMissingAddressStopsTheBuild() throws IOException {
        Files.writeString(work.resolve("settings.gradle"), "throw new GradleException('the settings were read')\n");

        assertThat(failure("", "true")).contains("Gradle got no address or login of it").doesNotContain("the settings were read");
        assertThat(failure("", "false")).contains("the settings were read");
    }
}
