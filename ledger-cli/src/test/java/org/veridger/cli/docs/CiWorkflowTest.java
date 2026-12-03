// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * R9-D0069: the repository checks run for review-ready pull requests and are reused by release verification.
 */
class CiWorkflowTest {

    private static final String REPOSITORY_CHECKS = ".github/workflows/repository-checks.yml";
    private static final String REVIEW_READY = "    if: github.event_name != 'pull_request' || !github.event.pull_request.draft";

    @Test
    @DisplayName("Repository checks run for review-ready pull requests and reuse in release verification")
    void repositoryChecksRunForReviewReadyPullRequests() {
        List<String> lines = Repository.read(REPOSITORY_CHECKS).lines().toList();
        int triggers = lines.indexOf("on:");
        assertThat(triggers).isNotNegative();
        List<String> events = lines.subList(triggers + 1, lines.size()).stream().takeWhile(line -> !line.isBlank()).toList();

        assertThat(events).containsSubsequence("  pull_request:",
                "    types: [opened, synchronize, reopened, ready_for_review]",
                "  workflow_dispatch:", "  workflow_call:").doesNotContain("  push:");
        String workflow = String.join("\n", lines);
        assertThat(workflow).contains("  ubuntu:\n" + REVIEW_READY, "  windows:\n" + REVIEW_READY);
        assertThat(Repository.read(".github/workflows/release-candidate-verification.yml"))
                .contains("uses: ./.github/workflows/repository-checks.yml", "coverage-artifacts: true");
    }

    @Test
    @DisplayName("R9-D0069 repository checks keep older runs on main and release branches and group runs by ref")
    void r9d0069_runsOfMainAndReleaseBranchesAreNotCancelled() {
        List<String> lines = Repository.read(REPOSITORY_CHECKS).lines().toList();
        int concurrency = lines.indexOf("concurrency:");
        assertThat(concurrency).as("the workflow has a concurrency group").isNotNegative();
        List<String> block = lines.subList(concurrency + 1, lines.size()).stream().takeWhile(line -> !line.isBlank()).toList();

        assertThat(block).anySatisfy(line -> assertThat(line.strip()).startsWith("group:").contains("github.ref"));
        String cancel = block.stream().map(String::strip).filter(line -> line.startsWith("cancel-in-progress:")).findFirst()
                .orElseThrow();
        assertThat(cancel).as("a constant true cancels the runs of every ref").isNotEqualTo("cancel-in-progress: true");
        assertThat(cancel).contains("${{").contains("github.ref != 'refs/heads/main'")
                .contains("!startsWith(github.ref, 'refs/heads/release/')");
    }

    @Test
    @DisplayName("I0139/I0141: non-push checkouts disable credential persistence and PostgreSQL service image is digest-pinned")
    void checkoutsDisableCredentialsAndPostgresIsDigestPinned() {
        for (String name : List.of("repository-checks.yml", "release-candidate-verification.yml",
                "release-publish.yml")) {
            String workflow = Repository.read(".github/workflows/" + name);
            long checkouts = workflow.lines().filter(line -> line.contains("uses: actions/checkout@")).count();
            long disabled = workflow.lines().filter(line -> "persist-credentials: false".equals(line.strip())).count();
            assertThat(disabled).as("persist-credentials: false in %s", name).isEqualTo(checkouts);
        }
        assertThat(Repository.read(REPOSITORY_CHECKS))
                .containsPattern("image: postgres:18@sha256:[0-9a-f]{64}");
    }

    @Test
    @DisplayName("I0143: Windows PostgreSQL archive is SHA-256 verified rather than unpinned choco install")
    void windowsPostgresInstallerIsSha256Verified() {
        String workflow = Repository.read(REPOSITORY_CHECKS);
        assertThat(workflow)
                .doesNotContain("choco install")
                .contains("postgresql-18.7-2-windows-x64-binaries.zip")
                .contains("74f3740a2e7844118857f297c2067d226f8f2b0652de96022ce54bb27cd60a79")
                .containsPattern("expectedSha256\\s*=\\s*'[0-9a-f]{64}'")
                .contains("Get-FileHash")
                .contains("pg_isready.exe");
    }

    @Test
    @DisplayName("Commit message hygiene script is wired into ubuntu repository checks via env inputs and RC Python coverage")
    void commitHygieneCheckIsWiredSafely() {
        String workflow = Repository.read(REPOSITORY_CHECKS);
        long hygieneCount = workflow.lines()
                .filter(line -> line.contains("name: Check Public Commit Message Hygiene")).count();
        assertThat(hygieneCount).isEqualTo(1);
        assertThat(workflow)
                .contains(".github/scripts/commit_hygiene.py --range")
                .contains("EVENT_NAME: ${{ github.event_name }}")
                .contains("PR_BASE_SHA: ${{ github.event.pull_request.base.sha }}")
                .contains("PR_HEAD_SHA: ${{ github.event.pull_request.head.sha }}");
        String rcWorkflow = Repository.read(".github/workflows/release-candidate-verification.yml");
        assertThat(rcWorkflow).contains(".github/scripts/commit_hygiene.py");
    }
}
