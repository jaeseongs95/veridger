// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * the text of a GitHub Release is the release note with its relative links fixed to the tag. The script that does it is
 * tested in Python ({@code .github/scripts/test_release_notes_links.py}); here the workflow that runs it and the format that
 * names the rule are read as text.
 */
@VeridgerKind("UNIT")
class ReleaseNotesLinksTest {

    private static final String WORKFLOW = Repository.read(".github/workflows/release-publish.yml");
    private static final String SCRIPT = ".github/scripts/release_notes_links.py";

    /** The text of one job: from its name at the indent of two to the next job or the end. */
    private static String job(String name) {
        int from = WORKFLOW.indexOf("\n  " + name + ":\n");
        assertThat(from).as(name).isNotNegative();
        var matcher = Pattern.compile("\n {2}[a-z-]+:\n").matcher(WORKFLOW);
        int to = WORKFLOW.length();
        while (matcher.find()) {
            if (matcher.start() > from + 1) {
                to = matcher.start();
                break;
            }
        }
        return WORKFLOW.substring(from, to);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6191")
    @Test
    @DisplayName("the build job, which holds no secret, turns the relative links of the note into links to the tag and hands the text over; the sign job takes it over, requires one file with no relative link left and drafts the release from it, and runs no script")
    void theReleaseTextIsMadeWithoutASecretAndUsedBySignJob() {
        String build = job("build");
        String sign = job("sign");

        assertThat(Repository.exists(SCRIPT)).isTrue();
        assertThat(build).contains(
                "python3 -B " + SCRIPT + " \"docs/release-notes/${TAG#v}.md\" \"$TAG\" \\\n            --repo \"$GITHUB_REPOSITORY\" -o \"$RUNNER_TEMP/release-notes/RELEASE_NOTES.md\"",
                "name: release-notes\n          path: ${{ runner.temp }}/release-notes\n          if-no-files-found: error");
        assertThat(build.indexOf("release_notes_links.py")).as("before the notes are handed over")
                .isLessThan(build.indexOf("name: release-notes"));
        assertThat(sign).contains("actions/download-artifact@", "name: release-notes",
                "[[ \"$(ls -A \"$notes\")\" == \"RELEASE_NOTES.md\" ]]", "grep -nE '\\]\\(\\.{1,2}/' \"$notes/RELEASE_NOTES.md\"",
                "--notes-file \"$RUNNER_TEMP/release-notes/RELEASE_NOTES.md\"");
        assertThat(sign).doesNotContain("release_notes_links", "python", "docs/release-notes");
        assertThat(WORKFLOW).as("the file of the note is never the text of the release as it is").doesNotContain(
                "--notes-file \"docs/release-notes/");
        assertThat(sign.indexOf("Require the release notes")).isLessThan(sign.indexOf("gh release create"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6192")
    @Test
    @DisplayName("RELEASE_NOTES_FORMAT.md states the rule in both parts: relative links in the note, the command that makes the text of the release, the tag-fixed form blob/<tag>/<path>, how a published release is fixed, and what stays as it is")
    void theFormatStatesTheLinkRule() {
        String format = Repository.read("docs/RELEASE_NOTES_FORMAT.md");
        int korean = format.indexOf("\n## 한국어\n");
        assertThat(korean).isPositive();
        for (String part : new String[] {format.substring(0, korean), format.substring(korean)}) {
            assertThat(part).contains("`python3 .github/scripts/release_notes_links.py docs/release-notes/<version>.md <tag>`",
                    "`https://github.com/jaeseongs95/veridger/blob/<tag>/<path>`", "`tree`", "`gh release edit <tag> --notes-file <file>`",
                    "`-o <file>`", "`../installation.md#verifying-a-release`", "`#heading`", "`blob/main/...`");
        }
    }
}
