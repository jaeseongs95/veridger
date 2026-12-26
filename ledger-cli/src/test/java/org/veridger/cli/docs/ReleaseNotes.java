// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.junit.jupiter.params.provider.Arguments;

/**
 * The release notes of {@code docs/release-notes/} as the documentation tests read them, and the checks of the one form that
 * every note follows (docs/RELEASE_NOTES_FORMAT.md): the title with the ISO date, a summary paragraph, the sections in their
 * order, and the same sections in both languages.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ReleaseNotes {

    static final String DIRECTORY = "docs/release-notes";
    static final String REPOSITORY_URL = "https://github.com/jaeseongs95/veridger/";
    private static final Pattern VERSION = Pattern.compile("(\\d+)\\.(\\d+)\\.(\\d+)\\.md");
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    /** An identifier of capital letters and digits, then parts joined by hyphens: the form of test case ids. */
    private static final Pattern ID_TOKEN = Pattern
            .compile("(?<![A-Za-z0-9_-])[A-Z][A-Z0-9]*(?:-[A-Z0-9]+)+(?![A-Za-z0-9_-])");

    /** Standard technical/protocol prefixes that legitimately pair with digits in public release notes. */
    private static final Set<String> ALLOWED_STANDARD_PREFIXES = Set.of("SHA", "AES", "UTF", "SQL", "HTTP", "PKCS",
            "ASN", "FIPS", "NIST", "RFC", "CVE", "CWE", "BASE", "GHSA", "AGPL", "LGPL", "GPL", "ISO");

    /** Internal test case id patterns (ledger-derived, review/wave/rehearsal, and area-prefixed case ids). */
    private static final Pattern LEDGER_CASE_ID = Pattern.compile("^[IDST]\\d{4}[A-Z]?-[A-Z]?\\d{1,3}[A-Z]?$");
    private static final Pattern ROUND_CASE_ID = Pattern.compile("^(?:R\\d+|W\\d+|REH\\d+|AUDIT)-[A-Z0-9-]+$");
    private static final Pattern AREA_CASE_ID = Pattern
            .compile("^(?:[A-Z][A-Z0-9]{1,5}(?:-[A-Z0-9]{1,6})?-[A-Z]{0,2}\\d{2,3}[A-Z]?|E-\\d{2}|S-[A-Z]\\d{2})$");

    /** The internal ids, the audit marks and the names of tools of the build that a release note never contains. */
    private static final List<Pattern> FORBIDDEN = List.of(
            Pattern.compile("(?<![A-Za-z0-9_<>-])[IDSTC]-\\d{3,5}(?![A-Za-z0-9])"),
            Pattern.compile("(?<![A-Za-z0-9_-])SEC-\\d{1,3}(?![A-Za-z0-9])"),
            Pattern.compile("(?<![A-Za-z0-9_-])W\\d+-[A-Za-z0-9-]+"),
            Pattern.compile("\\bWave \\d"),
            Pattern.compile("PG_LEDGER_MCP-"),
            Pattern.compile("\\bCRITICAL\\b"),
            Pattern.compile("(?i)sonar"),
            Pattern.compile("@SuppressWarnings"),
            Pattern.compile("java:S\\d+"));

    /** The versions that have a note, oldest first (numeric order of the three numbers). */
    static List<String> versions() {
        List<String> versions = new ArrayList<>();
        for (String name : Repository.filesDirectlyIn(DIRECTORY)) {
            if (VERSION.matcher(name).matches()) {
                versions.add(name.substring(0, name.length() - ".md".length()));
            }
        }
        versions.sort(Comparator.comparingLong(ReleaseNotes::order));
        return versions;
    }

    private static long order(String version) {
        String[] numbers = version.split("\\.");
        return Long.parseLong(numbers[0]) * 1_000_000_000L + Long.parseLong(numbers[1]) * 1_000_000L
                + Long.parseLong(numbers[2]);
    }

    static Stream<Arguments> versionCases() {
        return versions().stream().map(version -> Arguments.argumentSet(version, version));
    }

    static Markdown note(String version) {
        return Markdown.of(Repository.read(DIRECTORY + "/" + version + ".md"));
    }

    /** The title line: the first line that is not blank. */
    static String title(Markdown note) {
        return note.lines().stream().filter(line -> !line.isBlank()).findFirst().orElse("");
    }

    /** The name of the product in the title of a note: the name that it had when the version was published. */
    static String product(String version) {
        int major = Integer.parseInt(version.substring(0, version.indexOf('.')));
        if (major < 3) {
            return "pg-ledger-mcp";
        }
        return major == 3 ? "agent-ledger-mcp" : "veridger";
    }

    static void assertTitle(Markdown note, String version) {
        assertThat(title(note)).matches("# " + Pattern.quote(product(version)) + " " + Pattern.quote(version)
                + " \\(\\d{4}-\\d{2}-\\d{2}\\)");
    }

    /** The date of the title, which {@link #assertTitle} has checked. */
    static LocalDate date(Markdown note) {
        Matcher matcher = DATE.matcher(title(note));
        assertThat(matcher.find()).as("a date in the title %s", title(note)).isTrue();
        return LocalDate.parse(matcher.group());
    }

    /**
     * A part of a note (one language) in the form of the format: a summary paragraph, then level-3 sections that are a
     * selection of the sections of the language in their order, with the first and the last one always present, each with
     * content.
     */
    static void assertCurrentForm(Markdown part, Language language) {
        List<String> order = language.sections();
        List<Markdown.Subsection> sections = part.subsections();
        List<String> headings = sections.stream().map(Markdown.Subsection::heading).toList();

        assertThat(part.lead()).as("summary paragraph of the %s part", language).isNotEmpty();
        assertThat(headings).as("sections of the %s part", language).isNotEmpty().doesNotHaveDuplicates();
        assertThat(order).as("sections of the %s part are sections of the format", language).containsAll(headings);
        int last = -1;
        for (String heading : headings) {
            int index = order.indexOf(heading);
            assertThat(index).as("%s comes after the section before it", heading).isGreaterThan(last);
            last = index;
        }
        assertThat(headings.getFirst()).isEqualTo(order.getFirst());
        assertThat(headings.getLast()).isEqualTo(order.getLast());
        assertThat(sections).allSatisfy(section -> assertThat(section.body()).as(section.heading()).isNotEmpty());
        assertThat(part.hasHangul()).isEqualTo(language.writtenInHangul());
    }

    /** The positions in the order of the format of the sections that a part has, to compare the two languages. */
    static List<Integer> sectionPositions(Markdown part, Language language) {
        return part.subsections().stream().map(section -> language.sections().indexOf(section.heading())).toList();
    }

    /** The body of one section of a part joined into one text, or an empty text when the part has no such section. */
    static String section(Markdown part, String heading) {
        return part.subsections().stream().filter(section -> Objects.equals(heading, section.heading()))
                .map(section -> String.join("\n", section.body())).findFirst().orElse("");
    }

    static boolean isTestCaseId(String token) {
        if (LEDGER_CASE_ID.matcher(token).matches() || ROUND_CASE_ID.matcher(token).matches()) {
            return true;
        }
        if (AREA_CASE_ID.matcher(token).matches()) {
            String prefix = token.substring(0, token.indexOf('-'));
            return !ALLOWED_STANDARD_PREFIXES.contains(prefix);
        }
        return false;
    }

    static List<String> idTokens(String text) {
        List<String> tokens = new ArrayList<>();
        Matcher matcher = ID_TOKEN.matcher(text);
        while (matcher.find()) {
            tokens.add(matcher.group());
        }
        return tokens;
    }

    /** What a release note must not contain, found in the text: internal ids, test case ids, audit marks, rule names and suppressions. */
    static List<String> disclosures(String text) {
        List<String> found = new ArrayList<>();
        for (Pattern pattern : FORBIDDEN) {
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                found.add(matcher.group());
            }
        }
        for (String token : idTokens(text)) {
            if (isTestCaseId(token)) {
                found.add(token);
            }
        }
        return found;
    }
}
