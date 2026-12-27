// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** The workflow that uploads the test SDKs of a published release to the package registries, read as YAML. */
@VeridgerKind("UNIT")
class SdkPublishWorkflowTest {

    private static final String WORKFLOW = Repository.read(".github/workflows/sdk-publish.yml");
    private static final Pattern SECRET = Pattern.compile("secrets\\.(\\w+)");

    private static Map<?, ?> map(Object value) {
        assertThat(value).isInstanceOf(Map.class);
        return (Map<?, ?>) value;
    }

    private static Map<?, ?> root() {
        return map(new Yaml(new SafeConstructor(new LoaderOptions())).load(WORKFLOW));
    }

    private static Map<?, ?> job(String name) {
        return map(map(root().get("jobs")).get(name));
    }

    /** The commands of a job, in their order. */
    private static String commands(Map<?, ?> job) {
        StringBuilder commands = new StringBuilder();
        for (Object step : (List<?>) job.get("steps")) {
            if (map(step).get("run") instanceof String run) {
                commands.append(run).append('\n');
            }
        }
        return commands.toString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8312")
    @Test
    @DisplayName("SDK-01 the workflow that uploads the test SDKs starts when a release is published, takes only files that the release key signed, holds no signing key and gives every registry a job of its own")
    void theSignedPackagesOfAPublishedReleaseAreUploaded() {
        // YAML 1.1 reads the key "on" as true
        Map<?, ?> events = map(root().get(Boolean.TRUE));
        assertThat(events.keySet().stream().map(String::valueOf)).containsExactlyInAnyOrder("release", "workflow_dispatch");
        assertThat(map(events.get("release")).get("types")).isEqualTo(List.of("published"));
        assertThat(map(root().get("permissions"))).isEmpty();
        assertThat(map(root().get("jobs")).keySet().stream().map(String::valueOf))
                .containsExactly("take", "github-packages", "package-mirror");

        Map<?, ?> take = job("take");
        assertThat(take.get("permissions")).isEqualTo(Map.of("contents", "read"));
        assertThat(take.get("if")).isEqualTo("github.event_name == 'release' || github.ref == 'refs/heads/main'");
        assertThat(commands(take)).containsSubsequence("git merge-base --is-ancestor HEAD origin/main", "gh release download",
                "ssh-keygen -Y verify", "\"# veridger-release $TAG\"", "sha256sum \"$packages/$name\"");

        assertThat(job("github-packages").get("permissions")).isEqualTo(Map.of("contents", "read", "packages", "write"));
        assertThat(job("package-mirror").get("permissions")).isEqualTo(Map.of("contents", "read"));
        Map<String, List<String>> packages = Map.of("github-packages", List.of("maven", "npm"),
                "package-mirror", List.of("maven", "npm", "pypi"));
        packages.forEach((name, kinds) -> {
            Map<?, ?> upload = job(name);
            assertThat(upload.get("needs")).as(name).isEqualTo("take");
            assertThat(map(upload.get("strategy"))).as("%s: one failed upload stops no other", name)
                    .isEqualTo(Map.of("fail-fast", false, "matrix", Map.of("package", kinds)));
            assertThat(upload.toString()).as(name).contains("name=sdk-packages").doesNotContain("gh release");
        });

        assertThat(SECRET.matcher(job("package-mirror").toString()).results().map(secret -> secret.group(1)))
                .containsExactlyInAnyOrder("NEXUS_MIRROR_URL", "NEXUS_MIRROR_USER", "NEXUS_MIRROR_PASSWORD");
        assertThat(SECRET.matcher(WORKFLOW).results().count()).as("no other job has a secret").isEqualTo(3);
    }
}
