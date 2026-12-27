// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.Deprecation;
import org.veridger.domain.rule.Deprecation.Kind;
import org.veridger.domain.rule.Deprecations;

/**
 * CMP-23, CMP-24: a deprecation is announced in the release note of the release that made it: the {@code Deprecated} section
 * of both parts names the deprecated part (in a code span) and its replacement, as the format requires
 * ({@code docs/RELEASE_NOTES_FORMAT.md}), and the format states that rule in both languages.
 */
@VeridgerKind("UNIT")
class DeprecationNotesTest {

    /** The languages whose {@code Deprecated} section does not name the part and its replacement. */
    static List<Language> missing(Markdown note, Deprecation entry) {
        List<Language> missing = new ArrayList<>();
        for (Language language : Language.values()) {
            String heading = language == Language.EN ? "Deprecated" : "지원 중단 예정";
            String section = ReleaseNotes.section(note.part(language.partHeading()), heading);
            // a replacement that is a sentence and no name of a part is translated in the Korean part
            String replacement = language == Language.KO && Deprecations.NO_LIMIT.equals(entry.replacement())
                    ? "없음(상한 없음)" : entry.replacement();
            if (!section.contains("`" + entry.name() + "`") || !section.contains(replacement)) {
                missing.add(language);
            }
        }
        return missing;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6078")
    @Test
    @DisplayName("CMP-23 every deprecation of this release is in the Deprecated section of both parts of the note of the release that made it, with its replacement")
    void everyDeprecationIsInItsNote() {
        for (Deprecation entry : Deprecations.PRODUCT.all()) {
            String file = ReleaseNotes.DIRECTORY + "/" + entry.since() + ".md";
            assertThat(Repository.exists(file)).as("the note of %s, which deprecated %s", entry.since(), entry.name()).isTrue();
            assertThat(missing(ReleaseNotes.note(entry.since()), entry)).as(entry.name()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6079")
    @Test
    @DisplayName("CMP-23 the check finds a deprecation named in both Deprecated sections, and misses one that a part leaves out or names in another section")
    void theCheckReadsTheDeprecatedSections() {
        Deprecation entry = new Deprecation(Kind.TOOL, "ledger_old", "15.1.0", "ledger_new");
        String both = """
                # veridger 15.1.0 (2027-01-01)

                ## English

                Summary.

                ### Highlights

                - New.

                ### Deprecated

                - `ledger_old` is deprecated; use `ledger_new`. It is removed in 16.0.0.

                ## 한국어

                요약.

                ### 핵심 변경사항

                - 새것.

                ### 지원 중단 예정

                - `ledger_old`는 지원 중단 예정입니다. `ledger_new`를 쓰십시오. 16.0.0에서 제거합니다.
                """;
        assertThat(missing(Markdown.of(both), entry)).isEmpty();
        assertThat(missing(Markdown.of(both.replace("- `ledger_old`는", "- 이전 도구는")), entry))
                .containsExactly(Language.KO);
        assertThat(missing(Markdown.of(both.replace("### Deprecated", "### Changed")), entry)).containsExactly(Language.EN);
        assertThat(missing(Markdown.of(both.replace("use `ledger_new`", "use another tool")), entry))
                .containsExactly(Language.EN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6080")
    @Test
    @DisplayName("CMP-24 the sections of the format hold the Deprecated section in both languages; the release note format states in both languages that a deprecation names its replacement and the major version that removes it, and points to the compatibility policy")
    void theFormatStatesTheRule() {
        assertThat(Language.EN.sections()).contains("Deprecated");
        assertThat(Language.KO.sections()).contains("지원 중단 예정");
        String format = Repository.read("docs/RELEASE_NOTES_FORMAT.md");
        String english = format.substring(0, format.indexOf("## 한국어"));
        String korean = format.substring(format.indexOf("## 한국어"));
        assertThat(english).contains("compatibility.md", "Deprecations", "next major version");
        assertThat(korean).contains("compatibility.ko.md", "Deprecations", "다음 주 버전");
    }
}
