// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * the build tool is pinned like the dependencies are. The distribution that the wrapper downloads is fixed by its
 * SHA-256 sum, the wrapper jar of the repository is the one that Gradle published, and every job that runs Gradle validates the
 * wrapper first.
 *
 * <p>Where the values come from (read 2026-12-17): the sum of the distribution is the text of
 * {@code https://services.gradle.org/distributions/gradle-9.9.4-bin.zip.sha256} (and the download of that zip hashes to it); the
 * sum of the wrapper jar is the text of {@code https://services.gradle.org/distributions/gradle-9.9.4-wrapper.jar.sha256}.
 * Moving to another Gradle version means taking both from the same place.
 */
@VeridgerKind("UNIT")
class GradleWrapperIntegrityTest {

    private static final String VERSION = "9.9.4";
    private static final String DISTRIBUTION_SHA256 = "b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b";
    private static final String WRAPPER_JAR_SHA256 = "621008afc4f5d59357fcf06ffa644dd5aade5e091bdc363742710445f73cdaf8";
    private static final List<String> WORKFLOWS = List.of(".github/workflows/repository-checks.yml",
            ".github/workflows/release-candidate-verification.yml", ".github/workflows/release-publish.yml",
            ".github/workflows/sdk-publish.yml");
    private static final String VALIDATION = "uses: gradle/actions/wrapper-validation@";
    private static final Pattern JOB = Pattern.compile("(?m)^ {2}([a-z][a-z0-9-]*):\\n");

    private static Properties wrapperProperties() {
        Properties properties = new Properties();
        try {
            properties.load(new StringReader(Repository.read("gradle/wrapper/gradle-wrapper.properties")));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return properties;
    }

    /** The jobs of a workflow: the text of each, from its name to the next job. */
    private static List<String> jobs(String workflow) {
        String text = Repository.read(workflow);
        int jobsAt = text.indexOf("\njobs:\n");
        assertThat(jobsAt).as(workflow + " has jobs").isNotNegative();
        Matcher matcher = JOB.matcher(text);
        List<Integer> starts = new ArrayList<>();
        while (matcher.find()) {
            if (matcher.start() > jobsAt) {
                starts.add(matcher.start());
            }
        }
        List<String> jobs = new ArrayList<>();
        for (int index = 0; index < starts.size(); index++) {
            int end = index + 1 < starts.size() ? starts.get(index + 1) : text.length();
            jobs.add(text.substring(starts.get(index), end));
        }
        return jobs;
    }

    private static boolean runsGradle(String job) {
        return job.contains("gradlew") || job.contains("setup-gradle");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6141")
    @Test
    @DisplayName("gradle-wrapper.properties fixes the distribution by its SHA-256 sum (distributionSha256Sum) next to the https services.gradle.org URL of that version, and keeps the check of the URL")
    void theDistributionIsFixedByItsSum() {
        Properties properties = wrapperProperties();

        assertThat(properties.getProperty("distributionSha256Sum")).isEqualTo(DISTRIBUTION_SHA256);
        assertThat(properties.getProperty("distributionUrl"))
                .isEqualTo("https://services.gradle.org/distributions/gradle-" + VERSION + "-bin.zip");
        assertThat(properties.getProperty("validateDistributionUrl")).isEqualTo("true");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6142")
    @Test
    @DisplayName("the wrapper jar of the repository is the one that Gradle published for that version (its SHA-256 is the published one)")
    void theWrapperJarIsThePublishedOne() throws IOException, NoSuchAlgorithmException {
        byte[] jar = Files.readAllBytes(Repository.resolve("gradle/wrapper/gradle-wrapper.jar"));

        assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar))).isEqualTo(WRAPPER_JAR_SHA256);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6143")
    @Test
    @DisplayName("every job of the four workflows that runs Gradle validates the wrapper first, before the first step that sets up or runs Gradle")
    void everyGradleJobValidatesTheWrapperFirst() {
        int checked = 0;
        for (String workflow : WORKFLOWS) {
            for (String job : jobs(workflow)) {
                if (!runsGradle(job)) {
                    continue;
                }
                checked++;
                String name = workflow + " " + job.lines().findFirst().orElseThrow().strip();
                int validation = job.indexOf(VALIDATION);
                assertThat(validation).as(name + " validates the wrapper").isNotNegative();
                assertThat(job.indexOf(VALIDATION, validation + 1)).as(name + " validates it once").isNegative();
                int firstGradle = Math.min(positive(job.indexOf("gradlew")), positive(job.indexOf("setup-gradle")));
                assertThat(validation).as(name + " validates before Gradle runs").isLessThan(firstGradle);
                int checkout = job.indexOf("uses: actions/checkout@");
                assertThat(checkout).as(name + " checks the repository out").isNotNegative().isLessThan(validation);
            }
        }
        // the jobs: six of repository-checks (the build, the tools of the ledger, Ubuntu, Windows, the licenses, SonarQube), one of
        // release-candidate-verification (SonarQube), one of release-publish (the build) and two of sdk-publish (the uploads)
        assertThat(checked).isEqualTo(9);
    }

    private static int positive(int index) {
        return index < 0 ? Integer.MAX_VALUE : index;
    }
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8790")
    @Test
    @DisplayName("the dependencies are verified by their signatures and their digests, the keys come from the keyring of the repository alone, and no rule trusts or ignores a key for more than the one artifact that names it")
    void theSignaturesOfTheDependenciesAreVerified() {
        String metadata = Repository.read("gradle/verification-metadata.xml");

        assertThat(metadata).contains("<verify-metadata>true</verify-metadata>", "<verify-signatures>true</verify-signatures>",
                "<key-servers enabled=\"false\"/>").doesNotContain("<trusted-key", "<ignored-key");
        assertThat(Repository.read("gradle/verification-keyring.keys")).contains("-----BEGIN PGP PUBLIC KEY BLOCK-----");
        assertThat(Pattern.compile("(?s)<artifact name=\"[^\"]+\">.*?</artifact>").matcher(metadata).results()
                .map(MatchResult::group)).isNotEmpty().allSatisfy(artifact -> assertThat(artifact).contains("<sha256 value=\""));
    }

}
