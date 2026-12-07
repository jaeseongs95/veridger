// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The public documents name no tracking id of the internal ledger: every Markdown file below {@code docs/} (the test case
 * catalogue and the release notes included) and every README of the repository. A case of the catalogue is referred to by
 * its own row id and by the feature it covers in plain words; the record of the work behind it stays in the ledger.
 *
 * <p>The forms are those of the public text rule of the repository (the commit check {@code .github/scripts/commit_hygiene.py}
 * applies the same ones to commit messages): an id of the ledger (a letter {@code I}, {@code D}, {@code S}, {@code T} or
 * {@code C}, a hyphen and four digits), the code of the project of the ledger, an audit mark ({@code SEC} or {@code AUD} with
 * a number of one or two digits, {@code Wave} with a number), a ledger trailer of a commit, and the ids of the tracker that the
 * plans of the rewrite used. An id that the product issues ({@code <CODE>-D-0001}, {@code STUDIO-T-0012}) has a project code
 * in front and is a notation of the product, not an internal id; a row id of the catalogue with three digits ({@code SEC-001})
 * is the secret store area of the catalogue.
 *
 * <p>Seven rows of the catalogue were given a ledger id as their row id before this rule, and tests carry those ids in their
 * names; the first cell of exactly those rows is not read, and no other cell and no other row has that allowance.
 */
class PublicDocsLedgerIdsTest {

    static final String CATALOGUE = "docs/testing/TEST_CASES.md";

    /** The row ids that were ledger ids before the rule; the tests that carry them still resolve to their rows. */
    static final Set<String> LEGACY_ROW_IDS = Set.of("D-0029", "D-0049", "I-0109", "I-0109-02", "I-0127", "S-0006",
            "S-0006-RACE");

    private static final List<Pattern> FORBIDDEN = List.of(
            Pattern.compile("(?<![A-Za-z0-9_<>-])[IDSTC]-\\d{4}(?![A-Za-z0-9])", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bPG_LEDGER_MCP\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(?<![A-Za-z0-9_-])(?:SEC|AUD)-\\d{1,2}(?![A-Za-z0-9])", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bWave\\s+\\d+", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bLedger-(?:Issue|Task|Spec|Criterion)\\s*:", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bAGS-\\d+\\b|\\bAGS\\d+-[IDST]-\\d{4}\\b", Pattern.CASE_INSENSITIVE));

    /** The first cell of a table row: the text between the leading bar and the first separator. */
    private static final Pattern FIRST_CELL = Pattern.compile("^\\|\\s*([^|]*?)\\s*\\|");

    static Stream<String> documents() {
        List<String> documents = new ArrayList<>();
        for (Path file : Repository.files("docs", ".md")) {
            documents.add(relative(file));
        }
        for (String name : Repository.filesDirectlyIn("")) {
            if (isReadme(name)) {
                documents.add(name);
            }
        }
        for (String client : Repository.subdirectories("clients")) {
            for (String name : Repository.filesDirectlyIn("clients/" + client)) {
                if (isReadme(name)) {
                    documents.add("clients/" + client + "/" + name);
                }
            }
        }
        return documents.stream();
    }

    private static boolean isReadme(String name) {
        return name.startsWith("README") && name.endsWith(".md");
    }

    private static String relative(Path file) {
        return Repository.resolve("").relativize(file).toString().replace('\\', '/');
    }

    /** What the document names of the internal ledger, each with the number of its line. */
    static List<String> disclosures(String document, String text) {
        List<String> found = new ArrayList<>();
        String[] lines = text.split("\\R", -1);
        for (int index = 0; index < lines.length; index++) {
            String line = readable(document, lines[index]);
            for (Pattern pattern : FORBIDDEN) {
                Matcher matcher = pattern.matcher(line);
                while (matcher.find()) {
                    found.add((index + 1) + ": " + matcher.group());
                }
            }
        }
        return found;
    }

    /** The line as it is read: in the catalogue, the first cell of a legacy row is left out. */
    private static String readable(String document, String line) {
        if (!CATALOGUE.equals(document)) {
            return line;
        }
        Matcher cell = FIRST_CELL.matcher(line);
        if (cell.find() && LEGACY_ROW_IDS.contains(cell.group(1))) {
            return line.substring(cell.end());
        }
        return line;
    }

    @ParameterizedTest(name = "I0217-01: {0} names no id of the internal ledger")
    @MethodSource("documents")
    void noPublicDocumentNamesAnInternalLedgerId(String document) {
        assertThat(disclosures(document, Repository.read(document))).as("internal ids in %s", document).isEmpty();
    }

    @Test
    @DisplayName("I0217-02: the documents read are every Markdown file below docs/, the catalogue among them, and every README")
    void theDocumentsAreEveryPublicMarkdownFile() {
        List<String> documents = documents().toList();

        assertThat(documents).contains(CATALOGUE, "README.md", "README.ko.md", "docs/RELEASE_NOTES_FORMAT.md",
                "docs/release-notes/2.0.0.md", "clients/claude/README.md", "clients/claude/README.ko.md").hasSizeGreaterThan(70);
    }

    @Test
    @DisplayName("I0217-03: the check finds every form of an internal id and no notation of the product")
    void theCheckFindsEveryFormAndNothingElse() {
        List<String> found = List.of("I-0217", "D-0012", "S-0023", "T-0008", "C-0001", "i-0217", "PG_LEDGER_MCP-I-0217",
                "PG_LEDGER_MCP", "(I-0131)", "`D-0071`", "SEC-01", "SEC-7", "AUD-12", "Wave 6", "wave 12", "Ledger-Issue: x",
                "AGS-3446", "ags-3446-solid-plan.md", "AGS3-D-0268");
        for (String text : found) {
            assertThat(disclosures("docs/guide.md", "fixed by " + text + ".")).as(text).isNotEmpty();
        }
        List<String> kept = List.of("<CODE>-D-0001", "<CODE>-T-0005", "<code>-t-0005", "STUDIO-T-0012", "WEB-I-0007",
                "E2E-D-0001", "e2e-d-0001", "OLD-D-0001", "AGS-D-0001", "MISSING-I-1000", "SEC-001", "SEC-016 .. SEC-022",
                "SEC-0xx", "W7-SEC-01", "R9-D0065", "I0130-01", "S-1-5-18", "SHA-256", "UTF-8", "V28", "ISO-8601", "I-018",
                "D-00001", "waves 6", "AGS-ledger");
        for (String text : kept) {
            assertThat(disclosures("docs/guide.md", "see " + text + ".")).as(text).isEmpty();
        }
    }

    @Test
    @DisplayName("I0217-04: only the first cell of a legacy row of the catalogue is left out; any other row or cell is read")
    void onlyTheFirstCellOfALegacyRowIsLeftOut() {
        String legacy = "| S-0006-RACE | SERVICE | two registrations | save | one is live | single owner passkey | yes |";
        String legacyInBody = "| S-0006 | SERVICE | two registrations | save | one is live | S-0006 | yes |";
        String newRow = "| I-0300 | SERVICE | a case | run | passes | feature | no |";
        String laterCell = "| PSK-001 | SERVICE | see D-0029 | run | passes | feature | no |";

        assertThat(disclosures(CATALOGUE, legacy)).isEmpty();
        assertThat(disclosures(CATALOGUE, legacyInBody)).containsExactly("1: S-0006");
        assertThat(disclosures(CATALOGUE, newRow)).containsExactly("1: I-0300");
        assertThat(disclosures(CATALOGUE, laterCell)).containsExactly("1: D-0029");
        assertThat(disclosures("docs/guide.md", legacy)).containsExactly("1: S-0006");
        assertThat(disclosures(CATALOGUE, "text\n| D-0049 | x |\nmore I-0217")).containsExactly("3: I-0217");
    }
}
