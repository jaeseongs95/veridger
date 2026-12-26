// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The scripts through which a published build takes its packages from the mirror, run in the shell of this host with values that no
 * server knows. What the init script of Gradle does in a build is the subject of PackageMirrorTest of build-logic.
 */
@VeridgerKind("UNIT")
class PublishingMirrorScriptsTest {

    private static final String GRADLE = "configure-nexus-gradle-mirror.sh";
    private static final String APT = "configure-nexus-apt-mirror.sh";
    private static final String HIDE = "hide-nexus-mirror.sh";
    private static final String SOURCES = """
            ## URIs: a comment
            Types: deb
            URIs: http://archive.example.test/ubuntu/
            Suites: noble noble-updates
            Signed-By: /usr/share/keyrings/archive.gpg

            Types: deb
            URIs: http://security.example.test/ubuntu/ http://second.example.test/
            Suites: noble-security
            """;

    @TempDir
    private Path work;

    /** The secrets of a published build. The blanks and the slash at the ends are what a person may paste. */
    private static Map<String, String> secrets() {
        return new HashMap<>(Map.of("NEXUS_MIRROR_URL", " https://mirror.example.test:8443/base/ ", "NEXUS_MIRROR_USER", "ci-build",
                "NEXUS_MIRROR_PASSWORD", "p#w&d%41|x", "NEXUS_MIRROR_APT_REPOSITORY", "ubuntu-proxy", "NEXUS_MIRROR_REQUIRED", "true",
                "GRADLE_USER_HOME", "gradle-home"));
    }

    private WorkflowScript.Ran run(String script, Map<String, String> environment) throws IOException, InterruptedException {
        Files.writeString(work.resolve("image.sources"), SOURCES);
        Files.createDirectories(work.resolve("memory"));
        return WorkflowScript.run(work, script, environment, "image.sources", "memory");
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("apt gets the mirror as its only source with the suites and the key of the image, and the login only in the folder that no layer holds")
    void aptTakesItsPackagesFromTheMirrorAlone() throws IOException, InterruptedException {
        WorkflowScript.Ran ran = run(APT, secrets());

        assertThat(ran).isEqualTo(new WorkflowScript.Ran(0, List.of("Configured the Nexus mirror as the only source of apt.")));
        String mirror = "mirror.example.test:8443/base/repository/ubuntu-proxy";
        assertThat(work.resolve("memory/mirror.sources")).hasContent(SOURCES
                .replace("URIs: http://archive.example.test/ubuntu/", "URIs: https://" + mirror + "/")
                .replace("URIs: http://security.example.test/ubuntu/ http://second.example.test/", "URIs: https://" + mirror + "/"));
        assertThat(work.resolve("memory/auth.conf")).hasContent("machine " + mirror + "\nlogin ci-build\npassword p#w&d%41|x\n");
        assertThat(work.resolve("memory/apt.conf")).hasContent("""
                Dir::Etc::sourcelist "memory/mirror.sources";
                Dir::Etc::sourceparts "/dev/null";
                Dir::Etc::netrc "memory/auth.conf";
                """);
        assertThat(work.resolve("image.sources")).hasContent(SOURCES);
    }

    @ParameterizedTest
    @CsvSource({GRADLE + ",NEXUS_MIRROR_URL", GRADLE + ",NEXUS_MIRROR_USER", GRADLE + ",NEXUS_MIRROR_PASSWORD",
        APT + ",NEXUS_MIRROR_URL", APT + ",NEXUS_MIRROR_USER", APT + ",NEXUS_MIRROR_PASSWORD", APT + ",NEXUS_MIRROR_APT_REPOSITORY"})
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("without one of the secrets a build that must use the mirror stops and names the secrets, and any other build keeps the public repositories")
    void aMissingSecretStopsAPublishedBuild(String script, String missing) throws IOException, InterruptedException {
        Map<String, String> environment = secrets();
        environment.put(missing, "");

        WorkflowScript.Ran published = run(script, environment);
        assertThat(published.exit()).isEqualTo(1);
        assertThat(published.output()).hasSize(1).allMatch(line -> line.contains("from the package mirror alone") && line.contains(missing));

        environment.put("NEXUS_MIRROR_REQUIRED", "false");
        assertThat(run(script, environment).exit()).isZero();
        assertThat(work.resolve("gradle-home")).doesNotExist();
        assertThat(work.resolve("memory/mirror.sources")).doesNotExist();
        if (APT.equals(script)) {
            assertThat(work.resolve("memory/apt.conf")).isEmptyFile();
        }
    }

    @ParameterizedTest
    @CsvSource({"NEXUS_MIRROR_URL,http://mirror.example.test", "NEXUS_MIRROR_URL,https://mirror.example.test/a|b",
        "NEXUS_MIRROR_APT_REPOSITORY,../other", "NEXUS_MIRROR_PASSWORD,two words"})
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("a value that apt would misread stops the build before the login is written, and is not printed")
    void aValueThatAptMisreadsIsRefused(String name, String value) throws IOException, InterruptedException {
        Map<String, String> environment = secrets();
        environment.put(name, value);

        WorkflowScript.Ran ran = run(APT, environment);

        assertThat(ran.exit()).isEqualTo(1);
        assertThat(ran.output()).hasSize(1).noneMatch(line -> line.contains(value));
        assertThat(work.resolve("memory/auth.conf")).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(strings = {" https://mirror.example.test:8443/base/ ", "https://mirror.example.test:8443"})
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("the runner is told to hide the host of the mirror with and without its port, and nothing when there is no mirror")
    void theHostIsHidden(String url) throws IOException, InterruptedException {
        WorkflowScript.Ran ran = run(HIDE, Map.of("NEXUS_MIRROR_URL", url));

        assertThat(ran.exit()).isZero();
        assertThat(ran.output()).startsWith("::add-mask::mirror.example.test:8443", "::add-mask::mirror.example.test")
                .allMatch(line -> line.startsWith("::add-mask::"));
        assertThat(run(HIDE, Map.of("NEXUS_MIRROR_URL", ""))).isEqualTo(new WorkflowScript.Ran(0, List.of()));
    }
}
