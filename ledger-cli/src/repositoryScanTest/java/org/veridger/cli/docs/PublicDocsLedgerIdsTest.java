// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The public documents name nothing of the internal records of the work: every Markdown file below {@code docs/} (including
 * the release notes), every root Markdown file ({@code README*.md}, {@code SECURITY*.md}, {@code CONTRIBUTING*.md},
 * {@code ADDITIONAL-TERMS*.md}, {@code THIRD_PARTY_NOTICES.md}, {@code AGENTS.md}), and every client README of the repository.
 * The record of the work behind each change stays in the ledger.
 *
 * <p>The forms of the ids are those of the public text rule of the repository (the commit check
 * {@code .github/scripts/commit_hygiene.py} applies the same ones to commit messages): an id of the ledger (a letter {@code I},
 * {@code D}, {@code S}, {@code T} or {@code C}, a hyphen and four digits), the code of the project of the ledger, an audit mark
 * ({@code SEC} or {@code AUD} with one to three digits, {@code Wave} with a number, wave/round findings such as
 * {@code W<n>-<AREA>-<n>}, {@code R<n>-D<n>}, {@code R<n>-F<n>}, {@code R<n>-BLOCKING-<n>}, or {@code I<nnnn>-<nn>}), a deprecated
 * test-catalogue row id ({@code SYS-NNN}, {@code REL-NN}, {@code ARC-NNN}, etc.), a ledger trailer of a commit, and the ids of
 * the tracker that earlier plans used. An id that the product issues ({@code <CODE>-D-0001}, {@code STUDIO-T-0012}) has a
 * project code in front and is a notation of the product.
 *
 * <p>Three more kinds are internal: the labels of internal reviews and audits ({@code BLOCKING-L<n>}, {@code audit F<n>},
 * {@code audit2 N<n>}, a finding {@code R<n> F<n>} of a review round); a numbered item of an unpublished plan, decision list,
 * review or principles document ({@code plan 2 W1}, {@code plan 2.5}, {@code decision D14}, {@code item 17},
 * {@code review m2}, {@code 3rd review}, {@code principle 4.4}, {@code checklist 35}, {@code finding M1}); and the name of a
 * Markdown file that is not in the repository, which can only be an internal plan or note (a reader cannot open it). A
 * numbered reference is internal because the number points into a document the reader does not have; the same words without
 * a number (the migration plan, a decision of the user, the review of a criterion, the principle of least privilege) are
 * plain words. The one Markdown name that the documents may give without a file is the release body that the release procedure
 * writes ({@code RELEASE_NOTES.md}).
 */
@VeridgerKind("UNIT")
class PublicDocsLedgerIdsTest {

    /** A Markdown file that a documented command writes; it is not kept in the repository. */
    private static final Set<String> WRITTEN_BY_COMMANDS = Set.of("RELEASE_NOTES.md");

    private static final Set<String> SKIPPED_DIRECTORIES = Set.of(".git", ".gradle", ".idea", "build", "node_modules");
    /** The names that the repository has: read once, because every document is held to the same ones. */
    private static final Set<String> MARKDOWN_NAMES = Set.copyOf(markdownNames());

    private static final List<Pattern> FORBIDDEN = List.of(
            Pattern.compile("(?<![A-Za-z0-9_<>-])[IDSTC]-\\d{4}(?![A-Za-z0-9])", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(?<![A-Za-z0-9_<>-])ADR-\\d{4}(?![A-Za-z0-9])", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(?<![A-Za-z0-9_<>-])TC-[A-Z][A-Z0-9_]*-\\d{4,}(?![A-Za-z0-9])", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bPG_LEDGER_MCP\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(?<![A-Za-z0-9_-])(?:SEC|AUD)-\\d{1,3}(?![A-Za-z0-9])", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(?<![A-Za-z0-9_-])(?:ARC|ADM|ATA|BLD|CLI|CMP|DOC|DOM|DRV|E2E|FUP|GUX|INS|LGN|M1X|OPK|PCS|PSK|REL|REM|RET|SET|SFR|SPL|SYS|TDB|TXD|TXF|TXP|UPD|UPG|VRF)-(?:[A-Z0-9]+-)?\\d{2,3}(?![A-Za-z0-9])",
                    Pattern.CASE_INSENSITIVE),
            Pattern.compile("(?<![A-Za-z0-9_-])W\\d+-[A-Z][A-Z0-9]*-\\d+(?![A-Za-z0-9])", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(?<![A-Za-z0-9_-])R\\d+-(?:D\\d+(?:-[A-Z])?|F\\d+|BLOCKING-\\d+)(?![A-Za-z0-9])", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(?<![A-Za-z0-9_-])I\\d{4}-\\d+(?![A-Za-z0-9])", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bWave\\s+\\d+", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bLedger-(?:Issue|Task|Spec|Criterion)\\s*:", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bAGS-\\d+\\b|\\bAGS\\d+-[IDST]-\\d{4}\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bBLOCKING-L\\d+\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\b(?i:audit)\\d* [A-Z]{1,2}\\d+\\b"),
            Pattern.compile("\\bR\\d+ F\\d+\\b"),
            Pattern.compile("\\bplan \\d+(?:\\.\\d+)*\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bdecision D\\d+\\b"),
            Pattern.compile("\\bitems? \\d+\\b"),
            Pattern.compile("\\breview [mM]\\d+\\b|\\b\\d+(?:st|nd|rd|th) review\\b"),
            Pattern.compile("\\bprinciples? \\d+(?:\\.\\d+)?\\b|\\bchecklist \\d+\\b"),
            Pattern.compile("\\bfindings? (?:[A-Za-z]\\d+|\\d+)\\b"));

    /**
     * Finds Markdown file names as standalone words in {@code line}: not part of a path (a slash before it), of a pattern
     * ({@code *.ko.md}) or of a placeholder ({@code <version>.md}). Linear scan with no regex backtracking.
     */
    private static List<String> markdownNamesIn(String line) {
        List<String> names = new ArrayList<>();
        for (int dot = line.indexOf(".md"); dot >= 0; dot = line.indexOf(".md", dot + 3)) {
            int after = dot + 3;
            if (after < line.length() && isMarkdownTail(line.charAt(after))) {
                continue;
            }
            if (dot == 0 || !isMarkdownWordChar(line.charAt(dot - 1))) {
                continue;
            }
            int start = dot - 1;
            while (start > 0 && isMarkdownNameChar(line.charAt(start - 1))) {
                start--;
            }
            if (start > 0 && isMarkdownExcludedPrefix(line.charAt(start - 1))) {
                continue;
            }
            names.add(line.substring(start, after));
        }
        return names;
    }

    private static boolean isMarkdownWordChar(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_';
    }

    private static boolean isMarkdownTail(char c) {
        return isMarkdownWordChar(c) || c == '-';
    }

    private static boolean isMarkdownNameChar(char c) {
        return isMarkdownTail(c) || c == '.';
    }

    private static boolean isMarkdownExcludedPrefix(char c) {
        return isMarkdownNameChar(c) || c == '/' || c == '*' || c == '<' || c == '>';
    }

    static Stream<String> documents() {
        List<String> documents = new ArrayList<>();
        for (Path file : Repository.files("docs", ".md")) {
            documents.add(relative(file));
        }
        for (String name : Repository.filesDirectlyIn("")) {
            if (name.endsWith(".md")) {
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

    /** The names of the Markdown files of the repository, the folders of the build and of the tools left out. */
    private static Set<String> markdownNames() {
        Path root = Repository.resolve("");
        Set<String> names = new HashSet<>(WRITTEN_BY_COMMANDS);
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                    boolean skipped = !Objects.equals(dir, root) && SKIPPED_DIRECTORIES.contains(dir.getFileName().toString());
                    return skipped ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    String name = file.getFileName().toString();
                    if (name.endsWith(".md")) {
                        names.add(name);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return names;
    }

    /** What the text names of the internal records, each with the number of its line. */
    static List<String> disclosures(String text, Set<String> markdownNames) {
        List<String> found = new ArrayList<>();
        String[] lines = text.split("\\R", -1);
        for (int index = 0; index < lines.length; index++) {
            String line = lines[index];
            for (Pattern pattern : FORBIDDEN) {
                Matcher matcher = pattern.matcher(line);
                while (matcher.find()) {
                    found.add((index + 1) + ": " + matcher.group());
                }
            }
            for (String candidate : markdownNamesIn(line)) {
                if (!markdownNames.contains(candidate)) {
                    found.add((index + 1) + ": " + candidate);
                }
            }
        }
        return found;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6169")
    @ParameterizedTest(name = "{0} names no id, label or plan file of the internal records")
    @MethodSource("documents")
    void noPublicDocumentNamesAnInternalRecord(String document) {
        assertThat(disclosures(Repository.read(document), MARKDOWN_NAMES)).as("internal records named in %s", document)
                .isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6170")
    @Test
    @DisplayName("The documents read include every Markdown file below docs/, every root public Markdown file, and every client README")
    void theDocumentsAreEveryPublicMarkdownFile() {
        List<String> documents = documents().toList();

        assertThat(documents).contains("docs/development.md", "README.md", "README.ko.md", "SECURITY.md", "SECURITY.ko.md",
                "CONTRIBUTING.md", "CONTRIBUTING.ko.md", "ADDITIONAL-TERMS.md", "ADDITIONAL-TERMS.ko.md",
                "THIRD_PARTY_NOTICES.md", "AGENTS.md", "docs/RELEASE_NOTES_FORMAT.md", "docs/release-notes/2.0.0.md",
                "clients/claude/README.md", "clients/claude/README.ko.md").hasSizeGreaterThan(75);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6171")
    @Test
    @DisplayName("The check finds every form of internal id, deprecated test id, and audit label while keeping product notations")
    void theCheckFindsEveryFormAndNothingElse() {
        Set<String> names = Set.of("README.md", "guide.md");
        List<String> found = List.of("I-0217", "D-0012", "S-0023", "T-0008", "C-0001", "ADR-0067", "TC-UNIT-0001",
                "i-0217", "PG_LEDGER_MCP-I-0217", "PG_LEDGER_MCP",
                "(I-0131)", "`D-0071`", "SEC-01", "SEC-7", "SEC-001", "SEC-016", "AUD-12", "Wave 6", "wave 12",
                "SYS-001", "SYS-012", "REL-01", "ARC-021", "DOC-012", "W7-SEC-01", "W7-SYS-02", "R9-D0065", "R9-D0095-A",
                "R2-BLOCKING-1", "R5-F2", "I0130-01", "Ledger-Issue: x", "AGS-3446", "ags-3446-solid-plan.md", "AGS3-D-0268",
                "BLOCKING-L3", "(BLOCKING-L1)", "audit F4", "audit D8", "audit2 N3", "Audit U7", "R3 F1", "R5 F1, NB3");
        for (String text : found) {
            assertThat(disclosures("fixed by " + text + ".", names)).as(text).isNotEmpty();
        }
        List<String> kept = List.of("<CODE>-D-0001", "<CODE>-T-0005", "<code>-t-0005", "<CODE>-ADR-0001",
                "<CODE>-TC-UNIT-0001", "STUDIO-T-0012", "WEB-I-0007",
                "E2E-D-0001", "e2e-d-0001", "OLD-D-0001", "AGS-D-0001", "MISSING-I-1000", "SEC-0xx", "S-1-5-18", "SHA-256",
                "UTF-8", "V28", "ISO-8601", "I-018", "D-00001", "waves 6", "AGS-ledger", "an audit row", "the audit of V27",
                "R3, F1", "an independent audit", "README.md", "SECURITY.md", "`guide.md`", "docs/plan.md", "../plan.md",
                "*.ko.md", "<version>.md", "RELEASE_NOTES.md", "x.mdx", "readme.md-like");
        for (String text : kept) {
            assertThat(disclosures("see " + text + ".", Set.of("README.md", "SECURITY.md", "guide.md", "RELEASE_NOTES.md")))
                    .as(text).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6172")
    @Test
    @DisplayName("No cell is left out: a row id of the ledger form, a later cell, and a line of prose are read alike")
    void noCellIsLeftOut() {
        Set<String> names = Set.of();
        assertThat(disclosures("| S-0006-RACE | SERVICE | two registrations | save | one is live | passkeys | yes |", names))
                .containsExactly("1: S-0006");
        assertThat(disclosures("| row-1 | SERVICE | see D-0029 | run | passes | feature | no |", names))
                .containsExactly("1: D-0029");
        assertThat(disclosures("text\n| row-2 | x |\nmore I-0217", names)).containsExactly("3: I-0217");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6173")
    @Test
    @DisplayName("A numbered item of an unpublished plan, decision list, review or principles document is found; the same words without a number are not")
    void aNumberedItemOfAnInternalDocumentIsFound() {
        Set<String> names = Set.of();
        List<String> found = List.of("plan 2 W1", "plan 3 (SETUP)", "Plan 2.5", "solid plan 2.3/2.4", "plan 1 F10", "decision D14",
                "item 17", "9 items 37 and 39", "audit item 15", "review m2 of verifyrules", "3rd review", "principle 4.4",
                "principles 3.3, 3.4", "checklist 35", "finding M1", "findings 1 and 3", "audit finding 2");
        for (String text : found) {
            assertThat(disclosures("source: " + text + ".", names)).as(text).isNotEmpty();
        }
        List<String> kept = List.of("the migration plan", "plan: counters at import", "`LegacyRetireService.plan`",
                "the schema plan SKIPPED", "a decision of the user", "decision 7m of section 1.4", "each item", "the items of a list",
                "the review of a criterion", "ledger_review", "a reviewer", "the principle of least privilege", "the same principle",
                "a checklist", "the findings of the rehearsal", "a finding", "step 6", "section 1.4", "Plan9", "item17");
        for (String text : kept) {
            assertThat(disclosures("see " + text + ".", names)).as(text).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6174")
    @Test
    @DisplayName("A Markdown name that no file of the repository has is an internal plan; a name of a file of the repository is not")
    void aMarkdownNameWithoutAFileIsAnInternalPlan() {
        assertThat(MARKDOWN_NAMES).contains("README.md", "development.md", "RELEASE_NOTES_FORMAT.md", "AGENTS.md",
                "RELEASE_NOTES.md").doesNotContain("luminous-baking-garden.md");
        assertThat(disclosures("Design authority: the approved plan (`luminous-baking-garden.md`).", MARKDOWN_NAMES))
                .containsExactly("1: luminous-baking-garden.md");
        assertThat(disclosures("See `AGENTS.md`, development.md and [the format](../RELEASE_NOTES_FORMAT.md).", MARKDOWN_NAMES))
                .isEmpty();
    }
}
