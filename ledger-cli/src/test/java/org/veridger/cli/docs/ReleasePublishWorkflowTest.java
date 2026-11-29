// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * D-0026 / T-0039: the workflow that signs the release. It handles the private signing key, so its triggers, its permissions,
 * the pinning of its actions and the handling of the key are tested as text.
 */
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

    @Test
    @DisplayName("REL-10 release-publish.yml runs only by hand (workflow_dispatch with a tag) from main, has no permission but contents: write on its one job, and pins every action by commit SHA")
    void rel10_triggerPermissionsAndPinnedActions() {
        String text = workflow();
        List<String> lines = text.lines().toList();
        int triggers = lines.indexOf("on:");
        List<String> events = lines.subList(triggers + 1, lines.size()).stream().takeWhile(line -> !line.isBlank()).toList();
        assertThat(events).contains("  workflow_dispatch:", "      tag:").doesNotContain("  push:", "  pull_request:", "  workflow_call:");
        assertThat(text).contains("\npermissions: {}\n", "    if: github.ref == 'refs/heads/main'\n",
                "    permissions:\n      contents: write\n");
        assertThat(Pattern.compile("(?m)^\\s*(?:-\\s+)?permissions:").matcher(text).results().count()).isEqualTo(2);
        assertThat(text.lines().filter(line -> line.contains("uses:")).toList()).isNotEmpty()
                .allSatisfy(line -> assertThat(line).matches(".*uses: [A-Za-z0-9_./-]+@[0-9a-f]{40} # v[0-9.]+"));
        assertThat(text).contains("^v[0-9]+\\.[0-9]+\\.[0-9]+$", "git merge-base --is-ancestor HEAD origin/main",
                "build.gradle.kts", "docs/release-notes/${TAG#v}.md");
    }

    @Test
    @DisplayName("REL-11 release-publish.yml gives the private key to one step only, writes it with umask 077 to a file of the runner that is removed on exit and by an always step, never prints it, signs in the namespace veridger-release, and verifies the signature with the key that the scripts pin before it drafts the release")
    void rel11_keyHandlingAndOrder() {
        String text = workflow();
        assertThat(Pattern.compile("secrets\\.RELEASE_SIGNING_SSH_KEY").matcher(text).results().count()).isEqualTo(1);
        assertThat(Pattern.compile("(?m)^\\s*RELEASE_SIGNING_SSH_KEY: \\$\\{\\{ secrets\\.RELEASE_SIGNING_SSH_KEY \\}\\}$")
                .matcher(text).results().count()).isEqualTo(1);
        assertThat(text).doesNotContain("echo \"$RELEASE_SIGNING_SSH_KEY\"", "echo $RELEASE_SIGNING_SSH_KEY", "set -x",
                "cat \"$key\"", "ssh-add");
        assertThat(text).contains("          umask 077\n", "key=\"$RUNNER_TEMP/release-signing-key\"",
                "trap 'rm -f -- \"$key\"' EXIT", "printf '%s\\n' \"$RELEASE_SIGNING_SSH_KEY\" > \"$key\"",
                "ssh-keygen -Y sign -f \"$key\" -n veridger-release \"$dist/SHA256SUMS\"",
                "      - name: Remove the signing key from the runner\n        if: always()\n"
                        + "        run: rm -f -- \"$RUNNER_TEMP/release-signing-key\"\n");

        int build = index(text, "run: ./gradlew --no-daemon assemble");
        int sums = index(text, "sha256sum --");
        int sign = index(text, "ssh-keygen -Y sign");
        int remove = index(text, "Remove the signing key from the runner");
        int verify = index(text, "ssh-keygen -Y verify -f \"$allowed\" -I veridger-release -n veridger-release");
        int draft = index(text, "gh release create");
        assertThat(build).isLessThan(sums);
        assertThat(sums).isLessThan(sign);
        assertThat(sign).isLessThan(remove);
        assertThat(remove).isLessThan(verify);
        assertThat(verify).isLessThan(draft);
        assertThat(text).contains("--draft", "--verify-tag", "grep -qxF \"RELEASE_SIGNING_KEY='$pinned'\"",
                "grep -qF \"\\$releaseSigningKey = '$pinned'\"", "SHA256SUMS.sig");
    }

    @Test
    @DisplayName("REL-12 release-publish.yml lists in SHA256SUMS exactly the assets that the scripts download or install: the six jars and the six scripts")
    void rel12_assets() {
        String text = workflow();
        int from = index(text, "sha256sum --");
        String listed = text.substring(from, index(text, "> SHA256SUMS"));
        List<String> assets = List.of("ledger-cli.jar", "ledger-mcp-server.jar", "ledger-admin-web.jar", "ledger-migrate-1x.jar",
                "ledger-client-hook.jar", "ledger-hook-resident.jar", "install.sh", "install.cmd", "install-hook.sh",
                "install-hook.cmd", "veridger-updater.sh", "veridger-updater.cmd");
        for (String asset : assets) {
            assertThat(listed).as(asset).contains(asset);
        }
        assertThat(listed.replace("\\", " ").strip().split("\\s+")).as("sha256sum, --, and nothing else but the assets")
                .hasSize(assets.size() + 2);
    }
}
