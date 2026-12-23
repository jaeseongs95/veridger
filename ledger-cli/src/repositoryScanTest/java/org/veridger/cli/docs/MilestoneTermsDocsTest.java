// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * since the milestones replaced the versions of a project, the READMEs and the documents describe the work and the
 * release readiness of a project per milestone. A sentence that still says "for each version" or "버전별" sends a reader to a
 * screen and a field that no longer exist. The release notes, which tell the history, and the test case catalogue are not read.
 *
 * <p>The check looks for the concept, not for a few fixed sentences. A version that a project owns, that a record is
 * linked to, or that groups the work of a project is reported in any wording; a version of the schema, of a row, of a release
 * or of a runtime is not. Some lines tell the history: how the schema upgrade folds the former release versions of a 12.x
 * database into milestones, or how the release notes are named. They are not read as a description of the current model.
 */
@VeridgerKind("UNIT")
class MilestoneTermsDocsTest {

    /** Phrases of the project versions that the milestones replaced, compared in lower case. */
    private static final List<String> RETIRED = List.of("for each version", "version progress", "project version",
            "versions of the project", "버전별", "프로젝트 버전");

    /** A version word that is not the version of a schema, a row, a release or a runtime. */
    private static final String VERSION = "(?<!schema |row |release |java |major |minor |patch |contract |token |jar )versions?\\b";

    /** Wordings of a project that owns versions, or of records and work grouped by version. */
    private static final List<Pattern> PROJECT_VERSION = List.of(
            Pattern.compile("\\bprojects?\\b[^.;:|\\n]{0,40}\\b" + VERSION, Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\b" + VERSION + "[^.;:|\\n]{0,20}\\bof (?:its|the|a|each|this|that) project",
                    Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\b(?:for each|per|by|each) version\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bversions? (?:progress|readiness)\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\b(?:related|linked|link|multiple|several) versions?\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("버전별"),
            Pattern.compile("프로젝트[^.|\\n]{0,10}버전"),
            Pattern.compile("여러 버전"),
            Pattern.compile("버전[^.|\\n]{0,6}(?:에 연결|과 장부|·명세)"));

    /** A line that tells the history of the former release versions or names the release notes per release. */
    private static final Pattern HISTORY_LINE = Pattern.compile("`V32`|12\\.x|Semantic Versioning");

    /** An image of the admin console in a README: its alternative text and its file. */
    private static final Pattern SCREENSHOT = Pattern.compile("!\\[([^]]*)]\\((docs/screenshots/[^)]+)\\)");

    private static List<String> documents() {
        List<String> documents = new ArrayList<>(List.of("README.md", "README.ko.md"));
        for (String name : Repository.filesDirectlyIn("docs")) {
            if (name.endsWith(".md")) {
                documents.add("docs/" + name);
            }
        }
        return documents;
    }

    /** The wordings of the project versions in the text, with the line they stand on; history lines are left out. */
    static List<String> projectVersionPhrases(String text) {
        List<String> found = new ArrayList<>();
        String[] lines = text.split("\\R", -1);
        for (String line : lines) {
            if (HISTORY_LINE.matcher(line).find()) {
                continue;
            }
            for (Pattern pattern : PROJECT_VERSION) {
                Matcher matcher = pattern.matcher(line);
                while (matcher.find()) {
                    found.add(matcher.group());
                }
            }
        }
        return found;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6159")
    @Test
    @DisplayName("no README and no document of docs/ describes the work of a project per version (the milestones replaced the versions)")
    void noDocumentKeepsTheProjectVersions() {
        List<String> documents = documents();

        assertThat(documents).contains("docs/administration.md", "docs/administration.ko.md");
        for (String document : documents) {
            String text = Repository.read(document).toLowerCase(Locale.ROOT);
            for (String phrase : RETIRED) {
                assertThat(text).as("%s says '%s'", document, phrase).doesNotContain(phrase);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6160")
    @Test
    @DisplayName("the READMEs and the administration guide describe the overview per milestone in both languages")
    void theOverviewIsDescribedPerMilestone() {
        assertThat(Repository.read("README.md")).contains("release readiness for each milestone",
                "Project overview with milestone progress");
        assertThat(Repository.read("README.ko.md")).contains("마일스톤별 이슈·명세·작업과 출시 준비 현황", "마일스톤별 진행률");
        assertThat(Repository.read("docs/administration.md"))
                .contains("release-criterion progress for each milestone of the selected project");
        assertThat(Repository.read("docs/administration.ko.md")).contains("선택한 프로젝트의 마일스톤별 출시 기준 진행률");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6161")
    @Test
    @DisplayName("the check finds a project that owns versions in other words and leaves the other versions alone")
    void theCheckFindsTheConceptInOtherWords() {
        for (String sentence : List.of(
                "Projects own versions and the records associated with them.",
                "A record can be linked to multiple versions of its project.",
                "Navigate projects, versions, specifications, issues, tasks, release criteria, and history.",
                "프로젝트는 버전과 장부 항목을 관리합니다.",
                "항목 하나는 같은 프로젝트의 여러 버전에 연결할 수 있습니다.",
                "| 프로젝트·버전·명세·이슈·작업·출시 기준·이력 관리 |",
                "The overview shows Version readiness and Related versions.",
                "Pick Link version on the detail page.",
                "Readiness by version of each project.")) {
            assertThat(projectVersionPhrases(sentence)).as(sentence).isNotEmpty();
        }
        for (String sentence : List.of(
                "Projects own milestones and the records associated with them.",
                "Every project needs PostgreSQL 18 and Java 25; the schema version and the row version are checked.",
                "A project upgrade needs the release version of the jar and a major version of the contract.",
                "Edits carry `expected_version`; a stale version is `VERSION_CONFLICT`.",
                "The schema version that folds the former release versions into milestones (`V32`, from a 12.x database).",
                "- One file per version, named with the version in Semantic Versioning form (`2.0.0`).",
                "스키마 버전과 행 버전을 확인합니다. 프로젝트는 마일스톤을 관리합니다.")) {
            assertThat(projectVersionPhrases(sentence)).as(sentence).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6162")
    @Test
    @DisplayName("no README and no document of docs/ words the project versions in any form")
    void noDocumentWordsTheProjectVersions() {
        for (String document : documents()) {
            assertThat(projectVersionPhrases(Repository.read(document))).as("%s words the project versions", document)
                    .isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6163")
    @Test
    @DisplayName("both READMEs show the same console screenshots, each with an alternative text and a caption of the milestone model")
    void theScreenshotsHaveMilestoneTextsInBothLanguages() {
        List<String> english = screenshots("README.md");
        List<String> korean = screenshots("README.ko.md");

        assertThat(english).hasSize(5);
        assertThat(english).extracting(entry -> entry.split("\n", 3)[1])
                .containsExactlyElementsOf(korean.stream().map(entry -> entry.split("\n", 3)[1]).toList());
        for (String entry : english) {
            String[] parts = entry.split("\n", 3);
            assertThat(Repository.exists(parts[1])).as("%s exists", parts[1]).isTrue();
            assertThat(parts[0]).as("alternative text of %s", parts[1]).isNotBlank();
            assertThat(projectVersionPhrases(parts[0] + "\n" + parts[2])).as("texts of %s", parts[1]).isEmpty();
        }
        for (String entry : korean) {
            String[] parts = entry.split("\n", 3);
            assertThat(parts[0]).as("alternative text of %s", parts[1]).isNotBlank();
            assertThat(projectVersionPhrases(parts[0] + "\n" + parts[2])).as("texts of %s", parts[1]).isEmpty();
        }
        assertThat(String.join("\n", english)).contains("milestone progress");
        assertThat(String.join("\n", korean)).contains("마일스톤별 진행률", "마일스톤 진행률");
    }

    /**
     * The screenshots of a README in order, each as its alternative text, its file and its caption (the heading and the text
     * between the heading and the image), separated by line ends.
     */
    private static List<String> screenshots(String readme) {
        String text = Repository.read(readme);
        List<String> found = new ArrayList<>();
        Matcher matcher = SCREENSHOT.matcher(text);
        while (matcher.find()) {
            int heading = text.lastIndexOf("\n### ", matcher.start());
            String caption = heading < 0 ? "" : text.substring(heading + 1, matcher.start()).strip();
            found.add(matcher.group(1) + "\n" + matcher.group(2) + "\n" + caption);
        }
        return found;
    }
}
