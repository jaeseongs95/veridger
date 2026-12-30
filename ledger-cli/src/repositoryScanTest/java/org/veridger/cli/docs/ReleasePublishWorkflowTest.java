// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * / the workflow that signs the release. It handles the private signing key, so its triggers, its permissions,
 * the pinning of its actions, the split of the build from the signing and the handling of the key are tested as text.
 */
@VeridgerKind("UNIT")
class ReleasePublishWorkflowTest {

    private static final String WORKFLOW = ".github/workflows/release-publish.yml";

    private static String workflow() {
        return Repository.read(WORKFLOW);
    }

    private static int index(String text, String fragment) {
        int at = text.indexOf(fragment);
        assertThat(at).as(fragment).isNotNegative();
        return at;
    }

    /** The text of one job: from its name at the indent of two to the next job or the end. */
    private static String job(String text, String name) {
        int from = index(text, "\n  " + name + ":\n");
        Pattern next = Pattern.compile("\n {2}[a-z-]+:\n");
        var matcher = next.matcher(text);
        int to = text.length();
        while (matcher.find()) {
            if (matcher.start() > from + 1) {
                to = matcher.start();
                break;
            }
        }
        return text.substring(from, to);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6198")
    @Test
    @DisplayName("REL-10 release-publish.yml runs only by hand (workflow_dispatch with a tag) from main, gives no permission at the top, contents: read to the build job and contents: write to the sign job, and uses nine actions")
    void rel10_triggerPermissionsAndPinnedActions() {
        String text = workflow();
        List<String> lines = text.lines().toList();
        int triggers = lines.indexOf("on:");
        List<String> events = lines.subList(triggers + 1, lines.size()).stream().takeWhile(line -> !line.isBlank()).toList();
        assertThat(events).contains("  workflow_dispatch:", "      tag:").doesNotContain("  push:", "  pull_request:", "  workflow_call:");
        assertThat(text).contains("\npermissions: {}\n");
        assertThat(job(text, "build")).contains("    if: github.ref == 'refs/heads/main'\n", "    permissions:\n      contents: read\n")
                .doesNotContain("contents: write");
        assertThat(job(text, "sign")).contains("    if: github.ref == 'refs/heads/main'\n", "    permissions:\n      contents: write\n");
        assertThat(Pattern.compile("(?m)^\\s*(?:-\\s+)?permissions:").matcher(text).results().count()).isEqualTo(3);
        assertThat(text.lines().filter(line -> line.contains("uses:")).toList()).hasSize(10);
        assertThat(job(text, "build")).contains("^v[0-9]+\\.[0-9]+\\.[0-9]+$", "git merge-base --is-ancestor HEAD origin/main",
                "gradle.properties", "docs/release-notes/${TAG#v}.md", "echo \"# veridger-release $TAG\"");
        assertThat(job(text, "sign")).contains("git merge-base --is-ancestor HEAD origin/main");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6199")
    @Test
    @DisplayName("REL-11 the private key is in the sign job only, and the build job has no other secret than the login of the package mirror: the Environment release, no build, no Gradle, no script of the repository run there; the key goes to one step, is written with umask 077 to a file that is removed on exit and by an always step, never printed; the signature is made in the namespace veridger-release and verified with the key that the scripts pin before the draft release")
    void rel11_keyHandlingAndOrder() {
        String text = workflow();
        String build = job(text, "build");
        String sign = job(text, "sign");
        assertThat(build).doesNotContain("environment:").doesNotContain("ssh-keygen");
        assertThat(Pattern.compile("\\bsecrets\\b(\\.\\w+)?").matcher(build).results().map(secret -> secret.group(1)))
                .as("the four steps that point npm and Gradle to the mirror, that build and that point pip to the mirror, and no other").containsExactly(
                        ".NEXUS_MIRROR_URL", ".NEXUS_MIRROR_USER", ".NEXUS_MIRROR_PASSWORD",
                        ".NEXUS_MIRROR_URL", ".NEXUS_MIRROR_USER", ".NEXUS_MIRROR_PASSWORD",
                        ".NEXUS_MIRROR_URL", ".NEXUS_MIRROR_USER", ".NEXUS_MIRROR_PASSWORD",
                        ".NEXUS_MIRROR_URL", ".NEXUS_MIRROR_USER", ".NEXUS_MIRROR_PASSWORD");
        assertThat(sign).contains("    needs: build\n", "    environment: release\n");
        assertThat(sign).doesNotContain("gradlew", "setup-java", "./deploy", "bash ", "sha256sum -c");
        assertThat(Pattern.compile("(?m)^\\s*(sh|bash)\\s").matcher(sign).find()).as("no script is started by the sign job").isFalse();
        assertThat(Pattern.compile("secrets\\.").matcher(sign).results().count()).isEqualTo(1);
        assertThat(sign).doesNotContain("NEXUS");
        assertThat(Pattern.compile("(?m)^\\s*RELEASE_SIGNING_SSH_KEY: \\$\\{\\{ secrets\\.RELEASE_SIGNING_SSH_KEY }}$")
                .matcher(sign).results().count()).isEqualTo(1);
        assertThat(text).doesNotContain("echo \"$RELEASE_SIGNING_SSH_KEY\"", "echo $RELEASE_SIGNING_SSH_KEY", "set -x",
                "cat \"$key\"", "ssh-add");
        assertThat(sign).contains("          umask 077\n", "key=\"$RUNNER_TEMP/release-signing-key\"",
                "trap 'rm -f -- \"$key\"' EXIT", "printf '%s\\n' \"$RELEASE_SIGNING_SSH_KEY\" > \"$key\"",
                "ssh-keygen -Y sign -f \"$key\" -n veridger-release \"$dist/SHA256SUMS\"",
                """
                              - name: Remove the signing key from the runner
                                if: always()
                                run: rm -f -- "$RUNNER_TEMP/release-signing-key"
                        """);

        int recompute = index(sign, "cmp \"$RUNNER_TEMP/SHA256SUMS.expected\" \"$dist/SHA256SUMS\"");
        int signIndex = index(sign, "ssh-keygen -Y sign");
        int remove = index(sign, "Remove the signing key from the runner");
        int verify = index(sign, "ssh-keygen -Y verify -f \"$allowed\" -I veridger-release -n veridger-release");
        int draft = index(sign, "gh release create");
        assertThat(recompute).isLessThan(signIndex);
        assertThat(signIndex).isLessThan(remove);
        assertThat(remove).isLessThan(verify);
        assertThat(verify).isLessThan(draft);
        assertThat(sign).contains("--draft", "--verify-tag", "grep -qxF \"RELEASE_SIGNING_KEY='$pinned'\"",
                "grep -qF \"set \\\"RELEASE_SIGNING_KEY=$pinned\\\"\"", "SHA256SUMS.sig", "echo \"# veridger-release $TAG\"");
        // the build hands the assets over as an artifact and the sign job takes them from it
        assertThat(build).contains("actions/upload-artifact@", "name: release-assets", "if-no-files-found: error");
        assertThat(sign).contains("actions/download-artifact@", "name: release-assets");
        assertThat(index(text, "./gradlew --no-daemon assemble")).isLessThan(index(text, "actions/upload-artifact@"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6200")
    @Test
    @DisplayName("REL-12 release-publish.yml lists in SHA256SUMS exactly the assets that the scripts download or install, the six jars and the six scripts, and the three packages of the test SDK, behind the line that names the release and the line of the schema the release needs, and the sign job computes the same list again and requires the same bytes")
    void rel12_assets() {
        String text = workflow();
        String build = job(text, "build");
        int from = index(build, "sha256sum --");
        String listed = build.substring(from, index(build, ")\n          } > \"$dist/SHA256SUMS\""));
        List<String> assets = List.of("ledger-cli.jar", "ledger-mcp-server.jar", "ledger-admin-web.jar",
                "ledger-server-tool.jar", "ledger-client-hook.jar", "ledger-hook-resident.jar", "install.sh", "install.cmd", "install-hook.sh",
                "install-hook.cmd", "veridger-updater.sh", "veridger-updater.cmd", "ledger-test-adapter.jar",
                "\"jaeseongs95-veridger-test-adapter-${TAG#v}.tgz\"", "\"veridger_pytest-${TAG#v}-py3-none-any.whl\"");
        for (String asset : assets) {
            assertThat(listed).as(asset).contains(asset);
        }
        assertThat(listed.replace("\\", " ").strip().split("\\s+")).as("sha256sum, --, and nothing else but the assets")
                .hasSize(assets.size() + 2);
        String sign = job(text, "sign");
        for (String asset : assets) {
            assertThat(sign).as(asset).contains(asset);
        }
        assertThat(sign).contains("find . -mindepth 1 -maxdepth 1 -printf '%f\\n' | sort",
                "(cd \"$dist\" && sha256sum -- \"${names[@]}\")", "echo \"# veridger-release $TAG\"");
        // the second line is the schema the release needs, taken in both jobs from the names of the schema files of the tag
        String schemaLine = "echo \"# veridger-required-schema V$schema\"";
        String schemaOfTheTag = "schema=\"$(find ledger-database/src/main/resources/db -mindepth 1 -maxdepth 1 -printf '%f\\n' | sed -n "
                + "'s/^V\\([1-9][0-9]*\\)__[a-z0-9_]*\\.sql$/\\1/p' | sort -n | tail -n 1)\"";
        for (String job : List.of(build, sign)) {
            assertThat(job).contains(schemaOfTheTag, schemaLine);
            assertThat(index(job, "echo \"# veridger-release $TAG\"")).isLessThan(index(job, schemaLine));
            assertThat(index(job, schemaLine)).isLessThan(index(job, "sha256sum --"));
        }
        assertThat(Repository.read("deploy/install.sh")).contains("ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar",
                "ledger-server-tool.jar veridger-updater.sh");
        assertThat(Repository.read("ledger-server-tool/src/main/java/org/veridger/servertool/deploy/HostUpdateApplyService.java"))
                .contains("SHA256SUMS.sig");
    }
}
