// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * every release note of {@code docs/release-notes/} (from the first release to the one that is being
 * prepared) follows the one form of docs/RELEASE_NOTES_FORMAT.md and keeps the rules of what a public note does not tell.
 * The notes are read as text; nothing is run.
 */
@VeridgerKind("UNIT")
class ReleaseNotesFormTest {

    private static final Pattern SCHEMA_MARKER = Pattern.compile("(?i)schema[- ]version\\s*[:=]\\s*V?(\\d+)");
    private static final Pattern SCHEMA_LINE = Pattern.compile("Schema-Version: V\\d+");
    private static final Pattern PLACEHOLDER = Pattern.compile(
            "There (?:is nothing|are no) .*|Nothing (?:is|was) .*|.{0,40}[은는] 없습니다\\.");

    /** How a former concurrency defect came about: an order of locks, a deadlock or a race, in English and in Korean. */
    private static final Pattern CONCURRENCY_MECHANISM = Pattern.compile("(?i)\\bdead ?locks?\\b|\\block(?:s|ing)? (?:order|ordering)\\b"
            + "|\\border of (?:the )?locks\\b|\\bin the same order as other writes\\b|\\brac(?:e|es|ed|ing)\\b|\\b40P01\\b"
            + "|교착|잠금 순서|경합");

    private static Stream<Arguments> versionLanguageCases() {
        return ReleaseNotes.versions().stream().flatMap(version -> Stream.of(Language.values())
                .map(language -> Arguments.argumentSet(version + " " + language, version, language)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6177")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("the format states the rule of what a public note does not tell (ids, rules of the build, suppressions, the way of an attack), the advisory identifiers, the schema line and the comparison link, in its own language")
    void theFormatStatesTheDisclosureRule(Language language) {
        String part = Markdown.of(Repository.read("docs/RELEASE_NOTES_FORMAT.md")).part(language.partHeading()).text();

        assertThat(part).contains("`SonarQube`", "`@SuppressWarnings`", "`java:S<number>`", "CVE", "GHSA", "`Schema-Version: V<n>`",
                "`" + ReleaseNotes.REPOSITORY_URL + "compare/v<previous>...v<version>`");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6178")
    @ParameterizedTest
    @MethodSource("org.veridger.cli.docs.ReleaseNotes#versionCases")
    @DisplayName("the note starts with the title of its version and the date of the release in ISO form; a line Schema-Version: V<n>, for the reader, is the second line of the note")
    void theTitleAndTheSchemaLine(String version) {
        Markdown note = ReleaseNotes.note(version);

        ReleaseNotes.assertTitle(note, version);
        ReleaseNotes.date(note);
        List<String> lines = note.lines().stream().filter(line -> !line.isBlank()).toList();
        List<String> schemaLines = lines.stream().filter(line -> line.startsWith("Schema-Version:")).toList();
        assertThat(schemaLines).hasSizeLessThanOrEqualTo(1);
        if (!schemaLines.isEmpty()) {
            assertThat(schemaLines.getFirst()).matches(SCHEMA_LINE);
            assertThat(lines.get(1)).isEqualTo(schemaLines.getFirst());
            assertThat(lines.stream().filter(line -> SCHEMA_MARKER.matcher(line).find()).findFirst().orElseThrow())
                    .as("the first mention of a schema version is the line itself").isEqualTo(schemaLines.getFirst());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6179")
    @ParameterizedTest
    @MethodSource("org.veridger.cli.docs.ReleaseNotes#versionCases")
    @DisplayName("each part (English and Korean) has a summary paragraph and sections of the format in their order with Highlights first and Compatibility & Full Changelog last, and both parts have the same sections")
    void bothPartsFollowTheForm(String version) {
        Markdown note = ReleaseNotes.note(version);
        for (Language language : Language.values()) {
            ReleaseNotes.assertCurrentForm(note.part(language.partHeading()), language);
        }

        assertThat(ReleaseNotes.sectionPositions(note.part(Language.KO.partHeading()), Language.KO))
                .isEqualTo(ReleaseNotes.sectionPositions(note.part(Language.EN.partHeading()), Language.EN));
        assertThat(note.headings()).containsExactly(Language.EN.partHeading(), Language.KO.partHeading());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6180")
    @ParameterizedTest
    @MethodSource("org.veridger.cli.docs.ReleaseNotes#versionCases")
    @DisplayName("the English and the Korean part of the note name the same code (the same code spans and the same code blocks)")
    void bothPartsNameTheSameCode(String version) {
        Markdown note = ReleaseNotes.note(version);

        assertThat(note.part(Language.KO.partHeading()).codeSpans()).isEqualTo(note.part(Language.EN.partHeading()).codeSpans());
        assertThat(note.part(Language.KO.partHeading()).fences()).isEqualTo(note.part(Language.EN.partHeading()).fences());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6181")
    @Test
    @DisplayName("the dates of the notes do not go back from one version to the next")
    void theDatesDoNotGoBack() {
        LocalDate before = LocalDate.MIN;
        for (String version : ReleaseNotes.versions()) {
            LocalDate date = ReleaseNotes.date(ReleaseNotes.note(version));

            assertThat(date).as("date of %s", version).isAfterOrEqualTo(before);
            before = date;
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6182")
    @ParameterizedTest
    @MethodSource("versionLanguageCases")
    @DisplayName("the last section of each part names the comparison with the tag of the version before it (the first release names the list of its commits)")
    void theComparisonNamesThePreviousTag(String version, Language language) {
        List<String> versions = ReleaseNotes.versions();
        int index = versions.indexOf(version);
        String link = index == 0 ? ReleaseNotes.REPOSITORY_URL + "commits/v" + version
                : ReleaseNotes.REPOSITORY_URL + "compare/v" + versions.get(index - 1) + "...v" + version;
        Markdown part = ReleaseNotes.note(version).part(language.partHeading());

        assertThat(ReleaseNotes.section(part, language.sections().getLast())).containsPattern(Pattern.quote(link) + "(?![0-9A-Za-z])");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6183")
    @ParameterizedTest
    @MethodSource("org.veridger.cli.docs.ReleaseNotes#versionCases")
    @DisplayName("no note names an internal id (an id of the ledger, a test case id, an audit mark), a raw severity, a rule of SonarQube, java:S<number> or @SuppressWarnings")
    void noNoteNamesAnInternalId(String version) {
        String text = ReleaseNotes.note(version).text();

        assertThat(ReleaseNotes.disclosures(text)).as("what %s must not tell", version).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6184")
    @Test
    @DisplayName("the check finds ids, marks and rule names, and does not find a notation of the product (SHA-256, UTF-8, V28, <CODE>-D-0001, a header, a licence)")
    void theCheckFindsWhatItSaysAndNothingElse() {
        List<String> kept = List.of("SHA-256", "UTF-8", "AES-256", "TLS-1.3", "V28", "`V27` and `V28`", "<CODE>-D-0001", "<CODE>-S-0001", "<CODE>-T-0001", "<CODE>-D-00002", "S-1-5-18", "S-1-5-19", "S-1-5-32-544",
                "<PROJECT_CODE>-T-NNNN", "AGPL-3.0-or-later", "X-Veridger-Download", "E2E", "SHA256SUMS", "OpenSSH 8.0", "ISO-8601",
                "Java 25", "11.0.2", "#52", "P-256", "HMAC-SHA256", "PBKDF2-HMAC-SHA-256", "LGPL-2", "AGPL-3");
        for (String text : kept) {
            assertThat(ReleaseNotes.disclosures(text)).as(text).isEmpty();
        }
        List<String> found = new ArrayList<>(List.of("I-0131", "S-0008", "T-0014", "D-0080", "PG_LEDGER_MCP-I-0138", "PG_LEDGER_MCP-T-0002", "ARC-021",
                "INS-023", "DOC-025", "I0136-01", "ASB-LOCK-05", "VER-44", "E-01", "S-C01", "R9-D0095-F", "SEC-01", "W6-01",
                "CRITICAL", "SonarQube", "Sonar rule", "@SuppressWarnings(\"unchecked\")", "java:S1234"));
        for (String text : found) {
            assertThat(ReleaseNotes.disclosures("fixed in " + text + ".")).as(text).isNotEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6185")
    @ParameterizedTest
    @MethodSource("org.veridger.cli.docs.ReleaseNotes#versionCases")
    @DisplayName("the Korean part links the Korean document when the document has one, and the English part never links a Korean one")
    void theLinksFollowTheLanguage(String version) {
        Markdown note = ReleaseNotes.note(version);
        for (String link : note.part(Language.KO.partHeading()).links()) {
            String path = documentOf(link);
            if (path.endsWith(".md") && !path.endsWith(".ko.md")) {
                assertThat(Repository.exists(koreanOf(path))).as("a Korean document for the link %s", link).isFalse();
            }
        }
        for (String link : note.part(Language.EN.partHeading()).links()) {
            assertThat(documentOf(link)).as("link %s of the English part", link).doesNotEndWith(".ko.md");
        }
    }

    /** The path of a link that points to a file of the repository (relative to docs/release-notes), or an empty text. */
    private static String documentOf(String link) {
        if (link.startsWith("http") || link.startsWith("#") || link.startsWith("mailto:")) {
            return "";
        }
        String path = link.contains("#") ? link.substring(0, link.indexOf('#')) : link;
        return java.nio.file.Path.of(ReleaseNotes.DIRECTORY).resolve(path).normalize().toString().replace('\\', '/');
    }

    private static String koreanOf(String path) {
        return path.substring(0, path.length() - ".md".length()) + ".ko.md";
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6186")
    @ParameterizedTest
    @MethodSource("org.veridger.cli.docs.ReleaseNotes#versionCases")
    @DisplayName("every line of a note has its backticks in pairs")
    void theBackticksAreInPairs(String version) {
        List<String> odd = new ArrayList<>();
        for (String line : ReleaseNotes.note(version).prose()) {
            if (!line.contains("``") && line.chars().filter(c -> c == '`').count() % 2 != 0) {
                odd.add(line);
            }
        }

        assertThat(odd).as("lines of %s with a backtick that is not closed", version).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6187")
    @ParameterizedTest
    @MethodSource("org.veridger.cli.docs.ReleaseNotes#versionCases")
    @DisplayName("no section of a note is a sentence that says there is nothing to report; a section without content is left out")
    void noSectionSaysThereIsNothing(String version) {
        Markdown note = ReleaseNotes.note(version);
        for (Language language : Language.values()) {
            for (Markdown.Subsection section : note.part(language.partHeading()).subsections()) {
                boolean placeholder = section.body().size() == 1 && PLACEHOLDER.matcher(section.body().getFirst().strip()).matches();

                assertThat(placeholder).as("%s of %s (%s)", section.heading(), version, language).isFalse();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6188")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("RNC-01: the rule of disclosure of the format also bars how a former concurrency defect came about (an order of locks, a deadlock, a race), in its own language")
    void theFormatBarsTheMechanismOfAConcurrencyDefect(Language language) {
        String part = Markdown.of(Repository.read("docs/RELEASE_NOTES_FORMAT.md")).part(language.partHeading()).text();

        assertThat(part).contains(language == Language.EN
                ? "how a former concurrency defect came about (an order of locks, a deadlock, a race)"
                : "예전 동시성 결함이 생긴 경위(잠금 순서, 교착, 경합)");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6189")
    @ParameterizedTest
    @MethodSource("org.veridger.cli.docs.ReleaseNotes#versionCases")
    @DisplayName("RNC-02: no note tells how a former concurrency defect came about: no order of locks, deadlock or race, in either part")
    void noNoteTellsTheMechanismOfAConcurrencyDefect(String version) {
        List<String> found = CONCURRENCY_MECHANISM.matcher(ReleaseNotes.note(version).text()).results().map(MatchResult::group).toList();

        assertThat(found).as("what %s must not tell", version).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6190")
    @Test
    @DisplayName("RNC-03: the check of RNC-02 finds each wording of a lock order, a deadlock and a race, and passes words of the product that only look alike")
    void theConcurrencyCheckFindsWhatItSaysAndNothingElse() {
        for (String text : List.of("ends in a deadlock", "a dead lock", "Deadlocks", "the lock order", "locks order", "locking order", "lock ordering",
                "against the order of the locks", "in the same order as other writes", "loses a race", "races", "raced", "racing", "SQLState 40P01",
                "교착 상태", "잠금 순서", "경합한 연결")) {
            assertThat(CONCURRENCY_MECHANISM.matcher("A write " + text + " here.").find()).as(text).isTrue();
        }
        for (String text : List.of("a trace", "braces", "grace window", "ledger.admin.lockout.global-delay", "it never locks or refuses", "unlocks",
                "in this order", "the order of the cards", "embrace", "40P0", "순서대로", "잠금 해제")) {
            assertThat(CONCURRENCY_MECHANISM.matcher("A write " + text + " here.").find()).as(text).isFalse();
        }
    }
}
