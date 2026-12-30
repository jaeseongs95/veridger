// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The scripts through which a build takes its packages from the mirror and hands them to its other jobs, run in the shell of this host with values that no
 * server knows. What the init script of Gradle does in a build is the subject of PackageMirrorTest of build-logic.
 */
@VeridgerKind("UNIT")
class PublishingMirrorScriptsTest {

    private static final String GRADLE = "configure-nexus-gradle-mirror.sh";
    private static final String HIDE = "hide-nexus-mirror.sh";
    private static final String HAND_OVER = "hand-over-libraries.sh";
    private static final String ADDRESS = "https://mirror.example.test:8443/base/";

    @TempDir
    private Path work;

    /** The secrets of a published build. */
    private static Map<String, String> secrets() {
        return new HashMap<>(Map.of("NEXUS_MIRROR_URL", ADDRESS, "NEXUS_MIRROR_USER", "ci-build",
                "NEXUS_MIRROR_PASSWORD", "word", "NEXUS_MIRROR_REQUIRED", "true", "GRADLE_USER_HOME", "gradle-home"));
    }

    private WorkflowScript.Ran run(String script, Map<String, String> environment) throws IOException, InterruptedException {
        return WorkflowScript.run(work, script, environment);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8009")
    @ParameterizedTest
    @ValueSource(strings = {"NEXUS_MIRROR_URL", "NEXUS_MIRROR_USER", "NEXUS_MIRROR_PASSWORD"})
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("without one of the secrets a build that must use the mirror stops and names the secrets, and any other build keeps the public repositories")
    void aMissingSecretStopsAPublishedBuild(String missing) throws IOException, InterruptedException {
        Map<String, String> environment = secrets();
        environment.put(missing, "");

        WorkflowScript.Ran published = run(GRADLE, environment);
        assertThat(published.exit()).isEqualTo(1);
        assertThat(published.output()).hasSize(1).allMatch(line -> line.contains("from the package mirror alone") && line.contains(missing));

        environment.put("NEXUS_MIRROR_REQUIRED", "false");
        assertThat(run(GRADLE, environment).exit()).isZero();
        assertThat(work.resolve("gradle-home")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8011")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWA10")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("the runner is told to hide the host of any server whose address the script gets through the environment")
    void theHostOfAnotherServerIsHidden() throws IOException, InterruptedException {
        WorkflowScript.Ran ran = run("hide-address.sh", Map.of("HIDE_ADDRESS", " https://ledger.example.test/ "));

        assertThat(ran.exit()).as("%s", ran.output()).isZero();
        assertThat(ran.output()).startsWith("::add-mask::ledger.example.test").allMatch(line -> line.startsWith("::add-mask::"));
        assertThat(run("hide-address.sh", Map.of("HIDE_ADDRESS", ""))).isEqualTo(new WorkflowScript.Ran(0, List.of()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8050")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("on a runner the script that points Gradle to the mirror hides the host by itself, and prints it in no other line")
    void theHostIsHiddenWhereGradleIsPointedToTheMirror() throws IOException, InterruptedException {
        Map<String, String> environment = secrets();
        environment.put("GITHUB_ACTIONS", "true");

        WorkflowScript.Ran ran = run(GRADLE, environment);

        assertThat(ran.exit()).as("%s", ran.output()).isZero();
        assertThat(ran.output()).startsWith("::add-mask::mirror.example.test:8443", "::add-mask::mirror.example.test");
        assertThat(ran.output()).filteredOn(line -> line.contains("mirror.example.test")).allMatch(line -> line.startsWith("::add-mask::"));
        assertThat(work.resolve("gradle-home/init.d/nexus-mirror.gradle.kts")).isRegularFile();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8051")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("an address that is not https stops the build before Gradle is pointed to it, and is not printed")
    void theLoginOfGradleGoesOverHttpsAlone() throws IOException, InterruptedException {
        Map<String, String> environment = secrets();
        environment.put("NEXUS_MIRROR_URL", "http://mirror.example.test");

        assertThat(run(GRADLE, environment))
                .isEqualTo(new WorkflowScript.Ran(1, List.of("The address of the Nexus mirror is no https address.")));
        assertThat(work.resolve("gradle-home")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWA11")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("an upload of a test SDK to the mirror without its address or login of the uploads ends without an error and says in the summary of the run that nothing was uploaded")
    void anUploadThatDidNotHappenIsNamedInTheSummary() throws IOException, InterruptedException {
        Map<String, String> noSecrets = Map.of("NEXUS_PUBLISH_URL", "", "NEXUS_PUBLISH_USER", "ci", "NEXUS_PUBLISH_PASSWORD",
                "word", "GITHUB_STEP_SUMMARY", "summary.md");

        WorkflowScript.Ran ran = WorkflowScript.run(work, "publish-test-sdk.sh", noSecrets, "mirror", "npm", ".", "1.2.3");

        assertThat(ran.exit()).as("%s", ran.output()).isZero();
        assertThat(work.resolve("summary.md")).content().contains("NOT uploaded", "npm package 1.2.3");
        assertThat(ran.output()).singleElement().asString().startsWith("::warning::NOT uploaded");
    }

    /** Puts a library whose metadata name the mirror where the build job collects them. */
    private Path collected() throws IOException {
        Path file = work.resolve(".gradle/libraries/modules-2/metadata.bin");
        Files.createDirectories(file.getParent());
        return Files.writeString(file, "from " + ADDRESS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8052")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("the libraries leave a job as one file that does not hold the address of the mirror, and only the key opens it")
    void theLibrariesAreHandedOverEncrypted() throws IOException, InterruptedException {
        Path file = collected();
        Map<String, String> job = Map.of("NEXUS_MIRROR_URL", ADDRESS, "GRADLE_ENCRYPTION_KEY", "a+key/of=");

        WorkflowScript.Ran sealed = WorkflowScript.run(work, HAND_OVER, job, "seal");

        assertThat(sealed.exit()).as("%s", sealed.output()).isZero();
        assertThat(Files.readString(work.resolve(".gradle/libraries.sealed"), StandardCharsets.ISO_8859_1))
                .doesNotContain("mirror.example.test", "metadata.bin");
        Files.writeString(file, "");
        Map<String, String> other = Map.of("NEXUS_MIRROR_URL", ADDRESS, "GRADLE_ENCRYPTION_KEY", "another");
        assertThat(WorkflowScript.run(work, HAND_OVER, other, "open").exit()).isNotZero();
        assertThat(file).isEmptyFile();
        assertThat(WorkflowScript.run(work, HAND_OVER, job, "open").exit()).isZero();
        assertThat(file).hasContent("from " + ADDRESS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8143")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("a file of the libraries that somebody has changed, shortened or made without the key is refused before it is unpacked")
    void changedLibrariesAreRefused() throws IOException, InterruptedException {
        Path file = collected();
        Map<String, String> job = Map.of("NEXUS_MIRROR_URL", ADDRESS, "GRADLE_ENCRYPTION_KEY", "a+key/of=");
        assertThat(WorkflowScript.run(work, HAND_OVER, job, "seal").exit()).isZero();
        Path sealed = work.resolve(".gradle/libraries.sealed");
        byte[] whole = Files.readAllBytes(sealed);
        byte[] changed = whole.clone();
        changed[whole.length / 2] ^= 1;
        byte[] withoutCode = Arrays.copyOfRange(whole, 65, whole.length);
        Files.writeString(file, "");

        for (byte[] other : List.of(changed, Arrays.copyOf(whole, whole.length - 1), withoutCode)) {
            Files.write(sealed, other);
            WorkflowScript.Ran opened = WorkflowScript.run(work, HAND_OVER, job, "open");
            assertThat(opened.exit()).isEqualTo(1);
            assertThat(opened.output()).containsExactly("The file of the libraries is not the one that was sealed with this key.");
        }

        assertThat(file).isEmptyFile();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8053")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("without the key the libraries of the mirror do not leave the job, and a fork, which has no mirror, hands its own over")
    void withoutAKeyOnlyPublicLibrariesLeaveTheJob() throws IOException, InterruptedException {
        Path file = collected();
        Map<String, String> noKey = Map.of("NEXUS_MIRROR_URL", ADDRESS, "GRADLE_ENCRYPTION_KEY", "");

        WorkflowScript.Ran refused = WorkflowScript.run(work, HAND_OVER, noKey, "seal");

        assertThat(refused.exit()).isEqualTo(1);
        assertThat(refused.output()).hasSize(1).allMatch(line -> line.contains("GRADLE_ENCRYPTION_KEY"));
        assertThat(work.resolve(".gradle/libraries.sealed")).doesNotExist();

        Map<String, String> fork = Map.of("NEXUS_MIRROR_URL", "", "GRADLE_ENCRYPTION_KEY", "");
        assertThat(WorkflowScript.run(work, HAND_OVER, fork, "open").exit()).as("a cache without an entry").isZero();
        assertThat(WorkflowScript.run(work, HAND_OVER, fork, "seal").exit()).isZero();
        Files.writeString(file, "");
        assertThat(WorkflowScript.run(work, HAND_OVER, fork, "open").exit()).isZero();
        assertThat(file).isNotEmptyFile();
    }
}
