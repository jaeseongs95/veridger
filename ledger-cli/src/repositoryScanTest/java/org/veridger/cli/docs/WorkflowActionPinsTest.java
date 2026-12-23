// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Every action of every workflow of the repository is pinned to a full commit, as the signing workflow always did. So a
 * moved or stolen tag of an action cannot change what the checks and the release verification run. The rule is
 * read from the text of the files; the same helpers run on small samples, so that the rule is shown to catch what it says.
 */
@VeridgerKind("UNIT")
class WorkflowActionPinsTest {

    private static final String WORKFLOWS = ".github/workflows";

    /**
     * A {@code uses:} line: the group is the rest of the line after the blanks that follow {@code uses:}. Both quantifiers are
     * possessive, so that nothing is tried twice on a long line of blanks; {@link #externalUses} cuts the trailing blanks in
     * code, because a second quantifier for them would fight over the same blanks with the group.
     */
    private static final Pattern USES = Pattern.compile("(?m)^[ \\t]*(?:-[ \\t]+)?uses:[ \\t]*+(.*+)$");

    /** An external action: owner/repository with an optional path, a full commit in lower case hex, the version as a comment. */
    private static final Pattern PINNED = Pattern.compile(
            "([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)(?:/[A-Za-z0-9_./-]+)?@([0-9a-f]{40}) # v\\d+\\.\\d+\\.\\d+");

    /** The value of every {@code uses:} of a workflow that is not a local path ({@code ./...}). */
    static List<String> externalUses(String workflow) {
        List<String> uses = new ArrayList<>();
        Matcher matcher = USES.matcher(workflow);
        while (matcher.find()) {
            String value = withoutTrailingBlanks(matcher.group(1));
            if (!value.startsWith("./")) {
                uses.add(value);
            }
        }
        return uses;
    }

    /** The text without the spaces and tabs at its end, as the former pattern {@code (.*?)[ \t]*$} cut them. */
    private static String withoutTrailingBlanks(String text) {
        int end = text.length();
        while (end > 0 && (text.charAt(end - 1) == ' ' || text.charAt(end - 1) == '\t')) {
            end--;
        }
        return text.substring(0, end);
    }

    /** The external actions that are not pinned to a full commit with a version comment. */
    static List<String> unpinned(String workflow) {
        return externalUses(workflow).stream().filter(value -> !PINNED.matcher(value).matches()).toList();
    }

    /** The commits that the pinned actions of the texts use, by action repository ({@code gradle/actions}). */
    static Map<String, Set<String>> commitsByRepository(List<String> workflows) {
        Map<String, Set<String>> commits = new TreeMap<>();
        for (String workflow : workflows) {
            for (String value : externalUses(workflow)) {
                Matcher matcher = PINNED.matcher(value);
                if (matcher.matches()) {
                    commits.computeIfAbsent(matcher.group(1), _ -> new TreeSet<>()).add(matcher.group(2));
                }
            }
        }
        return commits;
    }

    private static List<Path> workflowFiles() {
        return Repository.files(WORKFLOWS, ".yml");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6215")
    @Test
    @DisplayName("every external action of every workflow file is pinned to a full commit with its version as a comment")
    void everyActionOfEveryWorkflowIsPinned() {
        List<Path> files = workflowFiles();
        assertThat(files).extracting(file -> file.getFileName().toString()).contains("repository-checks.yml",
                "release-candidate-verification.yml", "release-publish.yml");
        for (Path file : files) {
            String text = Repository.read(file);
            // a workflow that only calls a local reusable workflow (main-checks.yml) has no external action of its own
            assertThat(USES.matcher(text).find()).as("%s uses actions or a local workflow", file.getFileName()).isTrue();
            if (!"main-checks.yml".equals(file.getFileName().toString())) {
                assertThat(externalUses(text)).as("%s uses actions", file.getFileName()).isNotEmpty();
            }
            assertThat(unpinned(text)).as("%s: actions that are not pinned to a commit", file.getFileName()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6216")
    @Test
    @DisplayName("one repository of actions is pinned to one commit in all workflows")
    void oneActionRepositoryHasOneCommit() {
        List<String> texts = workflowFiles().stream().map(Repository::read).toList();
        Map<String, Set<String>> commits = commitsByRepository(texts);
        assertThat(commits).containsKeys("actions/checkout", "actions/setup-java", "actions/upload-artifact",
                "actions/download-artifact", "actions/setup-python", "gradle/actions");
        commits.forEach((repository, shas) -> assertThat(shas).as("commits of %s", repository).hasSize(1));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6217")
    @Test
    @DisplayName("a tag, a branch, a short or upper case commit, a missing or incomplete version comment and a docker image are named, a pinned action, a local workflow and the list form are not")
    void unpinnedActionsAreNamed() {
        String workflow = """
                jobs:
                  a:
                    steps:
                      - uses: actions/checkout@v5
                      - name: branch
                        uses: actions/setup-java@main
                      - name: short
                        uses: actions/setup-python@ece7cb0 # v6.3.0
                      - name: upper
                        uses: actions/upload-artifact@EA165F8D65B6E75B540449E92B4886F43607FA02 # v4.6.2
                      - name: no comment
                        uses: actions/download-artifact@d3f86a106a0bac45b974a628896c90dbdf5c8093
                      - name: no version
                        uses: gradle/actions/setup-gradle@0723195856401067f7a2779048b490ace7a47d7c # latest
                      - name: major only
                        uses: gradle/actions/wrapper-validation@0723195856401067f7a2779048b490ace7a47d7c # v5
                      - name: image
                        uses: docker://alpine:3
                      - name: pinned
                        uses: actions/checkout@08c6903cd8c0fde910a37f88322edcfb5dd907a8 # v5.0.0
                      - name: pinned with path
                        uses: gradle/actions/setup-gradle@0723195856401067f7a2779048b490ace7a47d7c # v5.0.2
                  b:
                    uses: ./.github/workflows/repository-checks.yml
                """;

        assertThat(externalUses(workflow)).hasSize(10);
        assertThat(unpinned(workflow)).containsExactly("actions/checkout@v5", "actions/setup-java@main",
                "actions/setup-python@ece7cb0 # v6.3.0",
                "actions/upload-artifact@EA165F8D65B6E75B540449E92B4886F43607FA02 # v4.6.2",
                "actions/download-artifact@d3f86a106a0bac45b974a628896c90dbdf5c8093",
                "gradle/actions/setup-gradle@0723195856401067f7a2779048b490ace7a47d7c # latest",
                "gradle/actions/wrapper-validation@0723195856401067f7a2779048b490ace7a47d7c # v5", "docker://alpine:3");
        assertThat(unpinned("jobs: {}\n")).isEmpty();

        // the blanks around a value: those inside stay, those at the ends go, a value of blanks only is empty and so unpinned;
        // a comment, a longer key and a dash without a blank are no uses line
        String blanks = """
                steps:
                  - uses:\t actions/checkout@v5 \t\s
                    uses:   a  b\r
                  - uses:  \s
                  - uses:
                    # uses: actions/setup-java@v5
                    xuses: a
                    -uses: a
                """;
        assertThat(externalUses(blanks)).containsExactly("actions/checkout@v5", "a  b", "", "");
        assertThat(unpinned(blanks)).containsExactly("actions/checkout@v5", "a  b", "", "");
        assertThat(externalUses("uses: x@y")).containsExactly("x@y");
        assertThat(externalUses("uses:")).containsExactly("");

        // a long run of blanks inside a value, after a value or before a line that is no uses line is read in one pass
        String longLine = "      - uses: a" + " ".repeat(200_000) + "b\n";
        String blanksOnly = "uses:" + " \t".repeat(100_000) + "\n";
        String otherKey = " \t".repeat(100_000) + "key: value\n";
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            assertThat(externalUses(longLine)).extracting(String::length).containsExactly(200_002);
            assertThat(externalUses(blanksOnly)).containsExactly("");
            assertThat(externalUses(otherKey)).isEmpty();
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6218")
    @Test
    @DisplayName("the commits are grouped by action repository, a path of an action does not split it, two commits of one repository are visible")
    void commitsAreGroupedByRepository() {
        String first = """
                steps:
                  - uses: actions/checkout@08c6903cd8c0fde910a37f88322edcfb5dd907a8 # v5.0.0
                  - uses: gradle/actions/setup-gradle@0723195856401067f7a2779048b490ace7a47d7c # v5.0.2
                  - uses: gradle/actions/wrapper-validation@0723195856401067f7a2779048b490ace7a47d7c # v5.0.2
                  - uses: actions/setup-java@v5
                """;
        String second = """
                steps:
                  - uses: actions/checkout@93cb6efe18208431cddfb8368fd83d5badbf9bfd # v5.0.1
                  - uses: ./.github/workflows/repository-checks.yml
                """;

        assertThat(commitsByRepository(List.of(first))).containsOnlyKeys("actions/checkout", "gradle/actions")
                .allSatisfy((_, shas) -> assertThat(shas).hasSize(1));
        assertThat(commitsByRepository(List.of(first, second))).containsEntry("actions/checkout",
                Set.of("08c6903cd8c0fde910a37f88322edcfb5dd907a8", "93cb6efe18208431cddfb8368fd83d5badbf9bfd"));
        assertThat(commitsByRepository(List.of())).isEmpty();
    }
}
