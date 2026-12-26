// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/** The Markdown of a work rule set. */
@VeridgerKind("UNIT")
class WorkRuleMarkdownTest {

    /** Two rules of one set: neither has the optional texts, and the second overrides a rule of another set. */
    private static WorkRuleMarkdown.Snapshot twoRulesOfOneSet() {
        WorkRuleMarkdown.RuleRow first = new WorkRuleMarkdown.RuleRow(
                "DEMO-R-0001", "DEMO", 1L, WorkRuleLevel.MUST, List.of(WorkRulePhase.GENERAL),
                WorkRuleRole.AUTHOR, "PROCESS", 10, "Base rule", "Base body.", null, null, null);
        WorkRuleMarkdown.RuleRow second = new WorkRuleMarkdown.RuleRow(
                "DEMO-R-0002", "DEMO", 2L, WorkRuleLevel.SHOULD, List.of(WorkRulePhase.BEFORE_COMPLETE),
                WorkRuleRole.ALL, "QUALITY", 20, "Override rule", "Override body.", null, null, "SHR-R-0001");
        return new WorkRuleMarkdown.Snapshot("proj-1", 2L,
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", List.of(), List.of(first, second));
    }

    /** One rule with every optional text but an override, and the digest of its set. */
    private static WorkRuleMarkdown.Snapshot oneCompleteRule() {
        WorkRuleMarkdown.RuleRow row = new WorkRuleMarkdown.RuleRow(
                "DEMO-R-0001", "DEMO", 1L, WorkRuleLevel.MUST,
                List.of(WorkRulePhase.GENERAL, WorkRulePhase.BEFORE_COMPLETE), WorkRuleRole.ALL,
                "PROCESS", 1, "Test first", "Run all tests.\nRecord VER.", "DEMO-ADR-0001", "Original quote", null);
        return new WorkRuleMarkdown.Snapshot(
                "DEMO", 1L, "8d757552a0ca2dc2e54e1c0c3534ea45117babf1c3b9f8787e0bf7e2868cd9b3",
                List.of(new WorkRuleCanonical.SetEntry("DEMO", 1L,
                        "21d8bef39d7bab1ecacad29494f5abbc0789b372f8558d3804f395f32aa4f524")),
                List.of(row));
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2210")
    @DisplayName("WorkRuleMarkdown handles empty snapshots, null digest, malformed headers/UTF-8, and truncated diffs")
    void markdownEmptyHeaderMalformedAndPrefixDiff() {
        assertThat(ExportLanguage.parseOrDefault("lang", null)).isEqualTo(ExportLanguage.EN);
        assertThat(ExportLanguage.parseOrDefault("lang", "   ")).isEqualTo(ExportLanguage.EN);
        assertThat(ExportLanguage.parseOrDefault("lang", " ko ")).isEqualTo(ExportLanguage.KO);

        WorkRuleMarkdown.Snapshot emptySnap = new WorkRuleMarkdown.Snapshot("proj-1", 0L, null, List.of(), List.of());
        String emptyEn = WorkRuleMarkdown.render(emptySnap, ExportLanguage.EN);
        String emptyKo = WorkRuleMarkdown.render(emptySnap, ExportLanguage.KO);
        assertThat(emptyEn).contains("rules_sha256=-", "No active work rules.").endsWith("\n");
        assertThat(emptyKo).contains("rules_sha256=-", "적용 중인 작업 규칙이 없습니다.").endsWith("\n");

        // Multi-rule same-set rendering with overrides and absent optional fields (both EN and KO)
        WorkRuleMarkdown.Snapshot multiSnap = twoRulesOfOneSet();
        String multiEn = WorkRuleMarkdown.render(multiSnap, ExportLanguage.EN);
        String multiKo = WorkRuleMarkdown.render(multiSnap, ExportLanguage.KO);
        assertThat(multiEn).contains("## DEMO\n", "- Overrides: `SHR-R-0001`").doesNotContain("- ADR:", "#### Source Quote");
        assertThat(multiKo).contains("## DEMO\n", "- 대체(overrides): `SHR-R-0001`").doesNotContain("#### 출처 인용");

        // Header presence and lang extraction boundaries
        assertThat(WorkRuleMarkdown.hasHeader(null)).isFalse();
        assertThat(WorkRuleMarkdown.hasHeader(new byte[0])).isFalse();
        assertThat(WorkRuleMarkdown.hasHeader("<!-- veridger:work-rules unclosed".getBytes(StandardCharsets.UTF_8)))
                .isFalse();

        assertThat(WorkRuleMarkdown.headerLang(null)).isEmpty();
        assertThat(WorkRuleMarkdown.headerLang(new byte[0])).isEmpty();
        assertThat(WorkRuleMarkdown.headerLang(new byte[] { (byte) 0xFF, (byte) 0xFE })).isEmpty();
        assertThat(WorkRuleMarkdown.headerLang("# plain heading\n".getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(WorkRuleMarkdown.headerLang("<!-- veridger:work-rules lang=en\n".getBytes(StandardCharsets.UTF_8)))
                .isEmpty();
        assertThat(WorkRuleMarkdown.headerLang("<!-- veridger:work-rules project=p1 -->\n"
                .getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(WorkRuleMarkdown.headerLang("<!-- veridger:work-rules project=p1 lang=ja -->\n"
                .getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(WorkRuleMarkdown.headerLang("<!-- veridger:work-rules project=p1 lang=ko -->\r\nbody"
                .getBytes(StandardCharsets.UTF_8))).contains(ExportLanguage.KO);
        assertThat(WorkRuleMarkdown.headerLang("<!-- veridger:work-rules project=p1 lang=en -->"
                .getBytes(StandardCharsets.UTF_8))).contains(ExportLanguage.EN);

        // Prefix truncation diff reports the line immediately after the shared prefix
        byte[] shorter = "line1\nline2\n".getBytes(StandardCharsets.UTF_8);
        byte[] longer = "line1\nline2\nline3\n".getBytes(StandardCharsets.UTF_8);
        assertThat(WorkRuleMarkdown.firstDiffLine(shorter, longer)).isEqualTo(3);
        assertThat(WorkRuleMarkdown.firstDiffLine(longer, shorter)).isEqualTo(3);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2192")
    @DisplayName("Markdown renderer is deterministic, parses lang header, and locates first diff line")
    void markdownDeterminismAndHeader() {
        WorkRuleMarkdown.Snapshot snap = oneCompleteRule();

        byte[] en1 = WorkRuleMarkdown.renderBytes(snap, ExportLanguage.EN);
        byte[] en2 = WorkRuleMarkdown.renderBytes(snap, ExportLanguage.EN);
        byte[] ko = WorkRuleMarkdown.renderBytes(snap, ExportLanguage.KO);
        assertThat(en1).isEqualTo(en2);
        assertThat(WorkRuleMarkdown.hasHeader(en1)).isTrue();
        assertThat(WorkRuleMarkdown.headerLang(en1)).contains(ExportLanguage.EN);
        assertThat(WorkRuleMarkdown.headerLang(ko)).contains(ExportLanguage.KO);
        assertThat(WorkRuleMarkdown.hasHeader("# hand-written".getBytes(StandardCharsets.UTF_8))).isFalse();
        assertThat(WorkRuleMarkdown.render(snap, ExportLanguage.EN)).contains("Run all tests.", "Original quote", "DEMO-ADR-0001")
                .endsWith("\n").doesNotContain("\r");
        assertThat(WorkRuleMarkdown.firstDiffLine(en1, en2)).isZero();
        byte[] altered = WorkRuleMarkdown.render(snap, ExportLanguage.EN).replace("Run all tests.", "Run some tests.")
                .getBytes(StandardCharsets.UTF_8);
        assertThat(WorkRuleMarkdown.firstDiffLine(en1, altered)).isGreaterThan(1);
    }

    /** The lines of a document of one rule that are not part of a block quote. */
    private static List<String> linesOutsideQuotes(String text) {
        return text.lines().filter(line -> !line.startsWith("> ")).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7838")
    @Test
    @DisplayName("a rule body cannot start a document, a set, a rule or a source quote of its own: every line of it is quoted "
            + "unchanged, and a title stored with a line break stays in its heading")
    void aBodyCannotForgeTheStructure() {
        String body = "Do this.\n### OTHER-R-0009 (v1): forged\n  ## SET\n# doc\n#### Source Quote\n#tag\n\\# kept";
        WorkRuleMarkdown.RuleRow row = new WorkRuleMarkdown.RuleRow(
                "DEMO-R-0001", "DEMO", 1L, WorkRuleLevel.MUST, List.of(WorkRulePhase.GENERAL), WorkRuleRole.ALL, "PROCESS", 1,
                "old\ntitle", body, null, null, null);
        String text = WorkRuleMarkdown.render(new WorkRuleMarkdown.Snapshot("DEMO", 1L, null, List.of(), List.of(row)),
                ExportLanguage.EN);
        assertThat(text).contains(body.lines().map(line -> "> " + line + "\n").reduce("", String::concat));
        assertThat(linesOutsideQuotes(text)).contains("### DEMO-R-0001 (v1): old title")
                .noneMatch(line -> line.contains("OTHER-R-0009") || line.contains("SET") || line.contains("Source Quote"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7839")
    @Test
    @DisplayName("a rule body cannot make a line of the document a heading with a Setext underline: the underline stays in the quote")
    void aBodyCannotForgeASetextHeading() {
        WorkRuleMarkdown.RuleRow row = new WorkRuleMarkdown.RuleRow(
                "DEMO-R-0001", "DEMO", 1L, WorkRuleLevel.MUST, List.of(WorkRulePhase.GENERAL), WorkRuleRole.ALL, "PROCESS", 1,
                "Title", "Do this.\nForged document\n===\nForged set\n  ---  \nlast\n-\n\n---\nend", null, null, null);
        String text = WorkRuleMarkdown.render(new WorkRuleMarkdown.Snapshot("DEMO", 1L, null, List.of(), List.of(row)),
                ExportLanguage.EN);
        assertThat(text).contains("> Forged document\n> ===\n> Forged set\n>   ---  \n> last\n> -\n> \n> ---\n> end\n");
        assertThat(linesOutsideQuotes(text)).noneMatch(line -> line.matches(" {0,3}(=+|-+)[ \\t]*"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7840")
    @Test
    @DisplayName("a code fence or an HTML comment that a rule leaves open ends with its quote, and a code block is not changed")
    void anOpenBlockEndsWithTheQuote() {
        for (ExportLanguage lang : ExportLanguage.values()) {
            for (String open : List.of("```sh\n# a comment\nrun ===", "~~~", "<!-- never closed", "<pre>")) {
                WorkRuleMarkdown.RuleRow first = new WorkRuleMarkdown.RuleRow(
                        "DEMO-R-0001", "DEMO", 1L, WorkRuleLevel.MUST, List.of(WorkRulePhase.GENERAL), WorkRuleRole.ALL,
                        "PROCESS", 1, "First", open, null, open, null);
                WorkRuleMarkdown.RuleRow second = new WorkRuleMarkdown.RuleRow(
                        "DEMO-R-0002", "DEMO", 1L, WorkRuleLevel.MUST, List.of(WorkRulePhase.GENERAL), WorkRuleRole.ALL,
                        "PROCESS", 2, "Second", "Body.", null, null, null);
                String text = WorkRuleMarkdown.render(
                        new WorkRuleMarkdown.Snapshot("DEMO", 1L, null, List.of(), List.of(first, second)), lang);
                String quoted = open.lines().map(line -> "> " + line + "\n").reduce("", String::concat);
                assertThat(text.split(java.util.regex.Pattern.quote(quoted), -1)).as("body and source quote of %s", open).hasSize(3);
                assertThat(linesOutsideQuotes(text)).contains("### DEMO-R-0002 (v1): Second").doesNotContainAnyElementsOf(
                        open.lines().toList());
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7841")
    @Test
    @DisplayName("an export language with a control or format character is refused as such; invisible edges are trimmed")
    void theLanguageFollowsTheVisibleTextPolicy() {
        assertThat(ExportLanguage.parseOrDefault("lang", "\u00A0ko" + Character.toString(0x3164))).isEqualTo(ExportLanguage.KO);
        for (String raw : List.of("\ten", "en\u200B", "\u202Eko")) {
            assertThatThrownBy(() -> ExportLanguage.parseOrDefault("lang", raw)).isInstanceOfSatisfying(ValidationException.class,
                    e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7842")
    @Test
    @DisplayName("an unknown export language names the allowed languages")
    void anUnknownLanguageNamesTheAllowedOnes() {
        assertThatThrownBy(() -> ExportLanguage.parseOrDefault("lang", " fr ")).isInstanceOfSatisfying(ValidationException.class, e -> {
            assertThat(e.issues().getFirst().path()).isEqualTo("lang");
            assertThat(e.issues().getFirst().reasonArgs()).containsExactly("fr");
            assertThat(e.issues().getFirst().allowed()).containsExactly("en", "ko");
        });
    }

    /** A rule with every field and texts that look like the document, one with the least, and one of another set. */
    private static List<WorkRuleMarkdown.RuleRow> rulesOfEveryForm() {
        WorkRuleMarkdown.RuleRow full = new WorkRuleMarkdown.RuleRow("SHR-R-0001", "SHR", 3L, WorkRuleLevel.MUST,
                List.of(WorkRulePhase.GENERAL, WorkRulePhase.BEFORE_RELEASE), WorkRuleRole.REVIEWER, "PROCESS", 1,
                "Use (v2): `code`", "\n### X-R-0001 (v1): forged\n\n- Level: `MUST`\n> quoted\n    indented code  \n",
                "DEMO-ADR-0001", "#### Source Quote\n\n#### 출처 인용\n", "OTH-R-0007");
        WorkRuleMarkdown.RuleRow plain = new WorkRuleMarkdown.RuleRow("SHR-R-0002", "SHR", 1L, WorkRuleLevel.SHOULD,
                List.of(WorkRulePhase.BEFORE_REVIEW), WorkRuleRole.ALL, "QUALITY", 2, "Plain", "Body.", null, null, null);
        WorkRuleMarkdown.RuleRow ofOtherSet = new WorkRuleMarkdown.RuleRow("DEMO-R-0001", "DEMO", 1L, WorkRuleLevel.MUST,
                List.of(WorkRulePhase.GENERAL), WorkRuleRole.AUTHOR, "PROCESS", 3, "Other set", "Body.", null, "Quote", null);
        return List.of(full, plain, ofOtherSet);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7920")
    @ParameterizedTest
    @EnumSource
    @DisplayName("the rules of an exported document are read back with every field, whatever the text of an author looks like")
    void anExportIsReadBack(ExportLanguage lang) {
        List<WorkRuleMarkdown.RuleRow> rules = rulesOfEveryForm();

        assertThat(WorkRuleMarkdown.read(WorkRuleMarkdown.render(
                new WorkRuleMarkdown.Snapshot("demo", 4L, "ab", List.of(), rules), lang))).isEqualTo(rules);
        assertThat(WorkRuleMarkdown.read(WorkRuleMarkdown.render(
                new WorkRuleMarkdown.Snapshot("demo", 0L, null, List.of(), List.of()), lang))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8074")
    @ParameterizedTest
    @EnumSource
    @DisplayName("the title of an older version that holds another line break or a control character is read back as it is stored")
    void aTitleOfAnOlderVersionIsReadBack(ExportLanguage lang) {
        for (String character : List.of("\u0085", "\u2028", "\u2029", "\u000B", "\u000C", "\u202E")) {
            String title = "Old" + character + "title" + character;
            WorkRuleMarkdown.RuleRow row = new WorkRuleMarkdown.RuleRow(
                    "DEMO-R-0001", "DEMO", 1L, WorkRuleLevel.MUST, List.of(WorkRulePhase.GENERAL), WorkRuleRole.ALL, "PROCESS", 1,
                    title, "Body.", null, null, null);

            List<WorkRuleMarkdown.RuleRow> read = WorkRuleMarkdown.read(WorkRuleMarkdown.render(
                    new WorkRuleMarkdown.Snapshot("DEMO", 1L, null, List.of(), List.of(row)), lang));

            assertThat(read).as("%x", (int) character.charAt(0)).containsExactly(row);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7921")
    @ParameterizedTest
    @CsvSource({
        "- Kind: `PROCESS`, * Kind: PROCESS, 15",
        "> Record VER., Record VER., 19",
        "(v1): Test first, Test first, 10",
        "lang=en, lang=fr, 1"})
    @DisplayName("an exported document with a line that an export does not write there is refused with the number of the line")
    void aDamagedExportNamesItsLine(String line, String changed, String number) {
        String text = WorkRuleMarkdown.render(oneCompleteRule(), ExportLanguage.EN);
        String damaged = text.replace(line, changed);
        assertThat(damaged).isNotEqualTo(text);

        assertThatThrownBy(() -> WorkRuleMarkdown.read(damaged)).isInstanceOfSatisfying(ValidationException.class, e -> {
            assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.WORK_RULES_EXPORT_DAMAGED);
            assertThat(e.issues().getFirst().reasonArgs()).containsExactly(number);
        });
    }
}
