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
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The sources of the repository name nothing of the internal records of the work either: no Java source below a {@code src}
 * folder and no Gradle build script holds an id of the ledger, a test method named after one (a letter of a kind of record
 * and four digits, or a review round and its finding, in front of the name), a display name that opens with a round label,
 * or a test value tagged with a review round. The one exception is the number of the test case that a test declares with
 * {@code @VeridgerCase}: the product reads it from the source. The checks that look for such ids keep them as samples, so they
 * are left out.
 */
@VeridgerKind("UNIT")
class SourceLedgerIdsTest {

    private static final Set<String> SKIPPED_DIRECTORIES = Set.of(".git", ".gradle", ".idea", "build", "node_modules");

    /** The checks whose samples are the forms they look for. */
    private static final Set<String> SAMPLE_HOLDERS = Set.of("PublicDocsLedgerIdsTest.java", "ReleaseNotesFormTest.java", "ReleaseNotes.java",
            "SourceLedgerIdsTest.java");

    private static final List<Pattern> FORBIDDEN = List.of(
            Pattern.compile("(?<![A-Za-z0-9_<>-])[IDSTC]-\\d{4}(?![A-Za-z0-9])", Pattern.CASE_INSENSITIVE),
            // a string that is the number alone is a value of a test (the id of a sample record), no reference to a decision
            Pattern.compile("(?<![A-Za-z0-9_<>-])(?!(?<=\")ADR-\\d{4}\")ADR-\\d{4}(?![A-Za-z0-9])", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(?<![A-Za-z0-9_<>-])TC-[A-Z][A-Z0-9_]*-\\d{4,}(?![A-Za-z0-9])", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bPG_LEDGER_MCP\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(?<![A-Za-z0-9_-])I\\d{4}-\\d+(?![A-Za-z0-9])", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(?<![A-Za-z0-9_-])R\\d+-(?:D\\d+(?:-[A-Z])?|F\\d+|BLOCKING-\\d+)(?![A-Za-z0-9])",
                    Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bvoid\\s+(?:[IDSTC]0\\d{3}[a-z]?\\d*(?:_\\d+[a-z]?)*|[rR]\\d{1,2}[A-Z]\\d{0,4})_\\w*\\s*\\(",
                    Pattern.CASE_INSENSITIVE),
            Pattern.compile("@DisplayName\\(\"-?R\\d+:"),
            Pattern.compile("\"(?:FREE-)?R\\d{1,2}-?[A-Z]{1,2}\\d-", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\"FREE-R\\d", Pattern.CASE_INSENSITIVE));

    /** The declaration of the test case of a test: the annotation with the number of a test case, or a list of them, and nothing else. */
    private static final String CASE_NUMBER = "\"[A-Z][A-Z0-9_]*-TC-[A-Z0-9_]+-\\d{4,}\"";
    private static final Pattern CASE_DECLARATION = Pattern.compile("@VeridgerCase\\((?:" + CASE_NUMBER
            + "|\\{" + CASE_NUMBER + "(?:, " + CASE_NUMBER + ")*\\})\\)");

    static List<String> sources() {
        Path root = Repository.resolve("");
        List<String> sources = new ArrayList<>();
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
                    String relative = root.relativize(file).toString().replace('\\', '/');
                    boolean javaSource = name.endsWith(".java") && relative.contains("/src/");
                    if ((javaSource || name.endsWith(".gradle.kts")) && !SAMPLE_HOLDERS.contains(name)) {
                        sources.add(relative);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return sources;
    }

    /** What the text names of the internal records, each with the number of its line. */
    static List<String> disclosures(String text) {
        List<String> found = new ArrayList<>();
        String[] lines = text.split("\\R", -1);
        for (int index = 0; index < lines.length; index++) {
            String line = CASE_DECLARATION.matcher(lines[index]).replaceAll("");
            for (Pattern pattern : FORBIDDEN) {
                Matcher matcher = pattern.matcher(line);
                while (matcher.find()) {
                    found.add((index + 1) + ": " + matcher.group());
                }
            }
        }
        return found;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6212")
    @Test
    @DisplayName("No Java source and no Gradle build script names an id, a review round or a finding of the internal records")
    void noSourceNamesAnInternalRecord() {
        List<String> found = sources().parallelStream().flatMap(source -> disclosures(Repository.read(source)).stream()
                .map(disclosure -> source + ":" + disclosure)).toList();

        assertThat(found).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6213")
    @Test
    @DisplayName("The sources read include the main and test code of every module and the build scripts, and leave out the sample holders")
    void theSourcesAreEveryModuleAndBuildScript() {
        List<String> sources = sources();

        assertThat(sources).contains("build.gradle.kts", "settings.gradle.kts")
                .anyMatch(source -> source.startsWith("ledger-database/src/test/java/"))
                .anyMatch(source -> source.startsWith("ledger-mcp-server/src/main/java/"))
                .noneMatch(source -> source.endsWith("/SourceLedgerIdsTest.java"))
                .noneMatch(source -> source.contains("/build/"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6214")
    @Test
    @DisplayName("The check finds a test method, a display name and a test value named after a review round or a ledger id, and keeps plain names")
    void theCheckFindsEveryFormAndNothingElse() {
        List<String> found = List.of("void i0101_01_createsByName() {", "void d0095e01_parenthesesAreAccepted(String home) {",
                "void t001407_theCountersChange(LedgerTestContext ctx) {", "void t0022_10_keysetPage() {",
                "void r4F1_specParentRefusesCrossProject() {", "void R7B1_batchNeverDeadlocks() {",
                "void r9d0069_runsAreNotCancelled() {",
                "@DisplayName(\"-R1: the issues are read at once\")", "@DisplayName(\"R2: the chains\")",
                "s.create(\"task\", \"FREE-R1-\" + id, fields)", "\"FREE-R6F2-\" + id", "\"r7b1-i-\" + idx", "\"r4f3-idem-\" + round",
                "\"r2-b1-issue\"", "// see S-0999", "// see ADR-0067", "@DisplayName(\"ADR-0067: the floor\")",
                "// the test of TC-UNIT-0001", "\"I0217-01\"", "\"R9-D0065\"", "PG_LEDGER_MCP",
                "// @VeridgerCase of PG_LEDGER_MCP-TC-UNIT-0001", "@VeridgerCase(\"PG_LEDGER_MCP-T-0001\")",
                "@VeridgerCase(\"PG_LEDGER_MCP-TC-UNIT-0001\") // see S-0999",
                "@VeridgerCase({\"PG_LEDGER_MCP-TC-UNIT-0001\", \"PG_LEDGER_MCP-T-0001\"})");
        for (String text : found) {
            assertThat(disclosures(text)).as(text).isNotEmpty();
        }
        List<String> kept = List.of("void createsByName() {", "void v430_01_issuesFilterByTaskId() {",
                "void rem001_linkWaitsAndRechecks(Scenario s) {", "void issuesAndCases() {", "@DisplayName(\"REM-001: a link\")",
                "\"FREE-LINK-\" + id", "\"batch-i-\" + idx", "\"<CODE>-T-0005\"", "\"STUDIO-T-0012\"",
                "\"STUDIO-ADR-0012\"", "\"ADR-0001\"", "\"SHA-256\"",
                "\"UTF-8\"", "@VeridgerCase(\"PG_LEDGER_MCP-TC-UNIT-0001\")",
                "@VeridgerCase({\"PG_LEDGER_MCP-TC-UNIT-0001\", \"PG_LEDGER_MCP-TC-UNIT-0002\"})", "V28", "\"r1\"", "\"round-1\"");
        for (String text : kept) {
            assertThat(disclosures(text)).as(text).isEmpty();
        }
    }
}
