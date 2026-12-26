// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Security and rendering contract tests for {@link SafeMarkdown} plus static template audit ensuring every
 * {@code th:utext} usage across all admin templates routes exclusively through {@code markdown.render(...)}.
 */
@VeridgerKind("UNIT")
class MarkdownSecurityTest {

    private static final Path TEMPLATES_DIR = Path.of("src", "main", "resources", "templates");
    private static final Pattern TH_UTEXT = Pattern.compile("th:utext=\"([^\"]+)\"");
    private static final Pattern SAFE_MARKDOWN_EXPR = Pattern.compile(
            "^\\$\\{markdown\\.(?:render\\([A-Za-z0-9_.()]+\\)|renderBelow\\([A-Za-z0-9_.()]+, [2-5]\\))}$");
    private static final Pattern LIVE_UNSAFE_ATTR = Pattern.compile(
            "<[^>]*(?:onerror|onload|style)\\s*=", Pattern.CASE_INSENSITIVE);

    private final SafeMarkdown markdown = new SafeMarkdown();

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5794")
    @Test
    @DisplayName("Null and blank text render to empty string")
    void nullAndBlankRenderEmpty() {
        assertThat(markdown.render(null)).isEmpty();
        assertThat(markdown.render("")).isEmpty();
        assertThat(markdown.render("   \n\t  ")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5795")
    @Test
    @DisplayName("Single newline becomes <br /> (softbreak) and blank lines separate paragraphs")
    void lineBreaksAndParagraphs() {
        String html = markdown.render("First line\nSecond line\n\nSecond paragraph");
        assertThat(html).contains("<p>First line<br />");
        assertThat(html).contains("Second line</p>");
        assertThat(html).contains("<p>Second paragraph</p>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5796")
    @Test
    @DisplayName("Headings shift down by 2 levels (# -> h3, ## -> h4, ### -> h5, ####..###### -> h6)")
    void headingsAreShiftedIntoCardHierarchy() {
        String html = markdown.render("# H1\n\n## H2\n\n### H3\n\n#### H4\n\n##### H5\n\n###### H6");
        assertThat(html).contains("<h3>H1</h3>", "<h4>H2</h4>", "<h5>H3</h5>", "<h6>H4</h6>",
                "<h6>H5</h6>", "<h6>H6</h6>");
        assertThat(html).doesNotContain("<h1", "<h2");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7060")
    @Test
    @DisplayName("a text under a deeper section heading starts its own headings one level below it, never above it; "
            + "a level outside 2 to 5 is refused")
    void headingsStartBelowTheHeadingOfTheirSection() {
        assertThat(markdown.renderBelow("# H1\n\n## H2", 4)).contains("<h5>H1</h5>", "<h6>H2</h6>")
                .doesNotContain("<h3", "<h4");
        assertThat(markdown.renderBelow("# H1", 3)).contains("<h4>H1</h4>");
        assertThat(markdown.renderBelow("# H1", 2)).isEqualTo(markdown.render("# H1"));
        assertThatThrownBy(() -> markdown.renderBelow("# H1", 6)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> markdown.renderBelow("# H1", 1)).isInstanceOf(IllegalArgumentException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7061")
    @Test
    @DisplayName("GFM tables wrap in .md-table-wrap and give their alignment as data-align without inline style")
    void gfmTablesUseDataAlignWithoutInlineStyles() {
        String md = """
                | Left | Center | Right |
                | :--- | :---: | ---: |
                | a | b | c |
                """;
        String html = markdown.render(md);
        assertThat(html).contains("<div class=\"md-table-wrap\"><table>", "</table></div>");
        assertThat(html).contains("<th data-align=\"left\">Left</th>", "<th data-align=\"center\">Center</th>",
                "<th data-align=\"right\">Right</th>", "<td data-align=\"left\">a</td>", "<td data-align=\"center\">b</td>",
                "<td data-align=\"right\">c</td>");
        assertThat(html).doesNotContain("style=", " align=", "class=\"md-align");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7062")
    @Test
    @DisplayName("data-align has only the values left, center and right, and nothing a writer types becomes an attribute of a cell")
    void theAlignmentOfACellNeverHoldsTypedText() {
        String html = markdown.render("""
                | data-align="top" | <b data-align="top">x</b> | {data-align="top"} | plain |
                | :--- | :---: | ---: | --- |
                | " data-align="top | <td data-align="top"> | [a](/b "data-align='top'") | plain |
                """);

        List<String> cells = Pattern.compile("<t[hd]\\b[^>]*>").matcher(html).results().map(MatchResult::group).toList();
        assertThat(cells).containsExactly("<th data-align=\"left\">", "<th data-align=\"center\">",
                "<th data-align=\"right\">", "<th>", "<td data-align=\"left\">", "<td data-align=\"center\">",
                "<td data-align=\"right\">", "<td>");
        assertThat(html).doesNotContain("<b ", "data-align=\"top\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5798")
    @Test
    @DisplayName("GFM strikethrough, task lists, lists, blockquote, and fenced code blocks render cleanly")
    void gfmExtensionsRenderCleanly() {
        String md = """
                ~~old~~ **bold** *italic* `code`

                - [x] Done item
                - [ ] Todo item

                > Quoted note

                ```java
                int x = 1 < 2 ? 1 : 0;
                ```
                """;
        String html = markdown.render(md);
        assertThat(html).contains("<del>old</del>", "<strong>bold</strong>", "<em>italic</em>", "<code>code</code>");
        assertThat(html).contains("type=\"checkbox\"", "disabled=\"\"", "aria-label=\"Done item\"",
                "aria-label=\"Todo item\"");
        assertThat(html).contains("<blockquote>");
        assertThat(html).contains("<pre><code", "1 &lt; 2");
        assertThat(html).doesNotContain("style=");
        // Single tilde Korean range notation must never be mistaken for GFM strikethrough
        String koreanRanges = markdown.render("WS-1~WS-6 범위 작업 및 잔여 8건(ITEM13~15)과 ~~취소선~~ 확인");
        assertThat(koreanRanges).contains("WS-1~WS-6").contains("ITEM13~15").contains("<del>취소선</del>");
        assertThat(koreanRanges).doesNotContain("<del>WS-6");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7063")
    @Test
    @DisplayName("the box of a task is named by the text of its own item: its lines joined by a space, a link and code "
            + "kept as text, and without the items of a list nested in it, which name their own boxes")
    void theBoxOfATaskIsNamedByTheTextOfItsItem() {
        String html = markdown.render("""
                - [ ] First line
                  second line
                - [x] Parent item with [a link](https://example.test/x) and `code`
                  - [ ] Child item
                  - [x] Done child
                """);

        assertThat(html).contains("aria-label=\"First line second line\"",
                "aria-label=\"Parent item with a link and code\"", "aria-label=\"Child item\"", "aria-label=\"Done child\"");
        assertThat(html).doesNotContain("First linesecond line", "Child itemDone child");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7064")
    @Test
    @DisplayName("the box of a task whose item has no text is named in the language of the page, English or Korean")
    void theBoxOfAnUnnamedTaskIsNamedInTheLanguageOfThePage() {
        String emptyTasks = "- [x] ![](https://example.test/a.png)\n- [ ] ![](https://example.test/b.png)";
        try {
            LocaleContextHolder.setLocale(Locale.ENGLISH);
            String english = markdown.render(emptyTasks);
            LocaleContextHolder.setLocale(Locale.KOREAN);
            String korean = markdown.render(emptyTasks);

            assertThat(english).contains("aria-label=\"Completed task\"", "aria-label=\"Open task\"")
                    .doesNotContain("style=");
            assertThat(korean).contains("aria-label=\"완료한 작업\"", "aria-label=\"열린 작업\"")
                    .doesNotContain("Completed task", "Open task");
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7065")
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "- [ ] ![](https://example.test/a.png \"Title only\") | Title only",
        "- [ ] Press <kbd>Enter</kbd> now | Press &lt;kbd&gt;Enter&lt;/kbd&gt; now",
        "- [ ] <b></b> | &lt;b&gt;&lt;/b&gt;",
        "- [ ] a&nbsp;&nbsp;b | a b"
    })
    @DisplayName("the box of a task is named by what a reader sees of its item: the title of an image without alternative text, "
            + "raw HTML as the text it is shown as, and invisible characters as one space")
    void theBoxOfATaskIsNamedByItsVisibleText(String item, String name) {
        assertThat(markdown.render(item)).contains("aria-label=\"" + name + "\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7066")
    @Test
    @DisplayName("the box of a task whose item holds only invisible characters is named as a task without text")
    void theBoxOfATaskWithoutAVisibleCharacterIsNamedAsUnnamed() {
        try {
            LocaleContextHolder.setLocale(Locale.ENGLISH);
            assertThat(markdown.render("- [ ] &nbsp;")).contains("aria-label=\"Open task\"");
            assertThat(markdown.render("- [x] ![&#x3164;](https://example.test/a.png \"&nbsp;\")"))
                    .contains("aria-label=\"Completed task\"");
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7067")
    @ParameterizedTest
    @ValueSource(strings = {"&#x200B;", "&zwnj;", "&zwj;", "&lrm;", "&rlm;", "&shy;", "&#xFEFF;", "&#x2060;"})
    @DisplayName("an invisible character written as an entity is no name: the task is named as one without text, an image falls "
            + "back to its title, and in a word the character leaves no trace")
    void anInvisibleCharacterWrittenAsAnEntityIsNoName(String entity) {
        try {
            LocaleContextHolder.setLocale(Locale.ENGLISH);
            assertThat(markdown.render("- [ ] " + entity)).contains("aria-label=\"Open task\"");
            assertThat(markdown.render("- [ ] ![" + entity + "](https://example.test/a.png)"))
                    .contains("aria-label=\"Open task\"");
            assertThat(markdown.render("- [ ] ![" + entity + "](https://example.test/a.png \"Fallback\")"))
                    .contains("aria-label=\"Fallback\"");
            assertThat(markdown.render("- [ ] a" + entity + "b")).contains("aria-label=\"ab\"");
            LocaleContextHolder.setLocale(Locale.KOREAN);
            assertThat(markdown.render("- [ ] " + entity)).contains("aria-label=\"열린 작업\"");
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7068")
    @ParameterizedTest
    @ValueSource(strings = {"&#x202E;", "&#x2066;", "&#x200B;", "&zwj;", "&shy;", "&#xFEFF;", "&#7;", "&#xE000;"})
    @DisplayName("a character that no field may hold leaves no trace in the rendered text when an entity spells it, and an address "
            + "that holds one is no link; written as code the entity stays as it is")
    void aForbiddenCharacterWrittenAsAnEntityIsNotRendered(String entity) {
        assertThat(markdown.render("a" + entity + "b")).isEqualTo("<p>ab</p>\n");
        assertThat(markdown.render("- [ ] a" + entity + "b")).contains("aria-label=\"ab\" /> ab</li>");
        assertThat(markdown.render("[a" + entity + "b](https://example.test/x \"c" + entity + "d\")"))
                .contains("title=\"cd\"", ">ab</a>");
        assertThat(markdown.render("[ab](/" + entity + "/example.test)")).isEqualTo("<p>ab</p>\n");
        assertThat(markdown.render("`" + entity + "`")).contains("<code>" + entity.replace("&", "&amp;") + "</code>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7069")
    @Test
    @DisplayName("the alternative text of an image over two lines keeps the space between them")
    void theLinesOfAnAlternativeTextStayApart() {
        assertThat(markdown.render("![first\nsecond](https://example.test/a.png)")).contains("<p>first second</p>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5799")
    @ParameterizedTest
    @ValueSource(strings = {
        "<script>alert(1)</script>",
        "<img src=x onerror=alert(1)>",
        "<svg onload=alert(1)></svg>",
        "<iframe src=\"https://evil.example\"></iframe>",
        "<a href=\"javascript:alert(1)\">click</a>",
        "<div style=\"position:fixed;inset:0\">overlay</div>"
    })
    @DisplayName("Raw HTML tags and XSS payloads are escaped and never emitted as live markup")
    void rawHtmlIsEscaped(String payload) {
        String html = markdown.render(payload);
        assertThat(html).doesNotContain("<script", "<img", "<svg", "<iframe", "<div", "<a ");
        assertThat(LIVE_UNSAFE_ATTR.matcher(html).find()).isFalse();
        assertThat(html).contains("&lt;");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5800")
    @ParameterizedTest
    @ValueSource(strings = {
        "[bad](javascript:alert(1))",
        "[bad](JAVASCRIPT:alert(1))",
        "[bad](java\tscript:alert(1))",
        "[bad](data:text/html,<script>alert(1)</script>)",
        "[bad](vbscript:msgbox(1))",
        "[bad](//evil.example/phish)",
        "[bad](/\\evil.example/phish)",
        "[bad](ftp://files.example/a)",
        "[bad](&#106;avascript:alert(1))",
        "[bad](&#x6a;avascript:alert(1))",
        "[bad][ref]\n\n[ref]: javascript:alert(1)"
    })
    @DisplayName("Unsafe link protocols, entity-encoded schemes, reference links, and protocol-relative URLs are stripped")
    void unsafeLinkProtocolsAreStripped(String md) {
        String html = markdown.render(md);
        assertThat(html).contains("bad");
        assertThat(html).doesNotContain("<a ", "href=", "javascript:", "data:", "vbscript:", "ftp:");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5801")
    @Test
    @DisplayName("Unsafe autolink schemes are stripped to plain text without <a> or href")
    void unsafeAutolinksAreStrippedToPlainText() {
        String html = markdown.render("<javascript:alert(1)> and <data:text/html,hi>");
        assertThat(html).doesNotContain("<a ", "href=");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5802")
    @Test
    @DisplayName("Link href and title attributes escape quotes and angle brackets to prevent attribute injection")
    void linkTitleAndHrefAttributesAreEscaped() {
        String html = markdown.render("[docs](https://example.org/docs?a=1&b=2 \"say \\\"hi\\\" & <script>\")");
        assertThat(html).contains("href=\"https://example.org/docs?a=1&amp;b=2\"");
        assertThat(html).contains("title=\"say &quot;hi&quot; &amp; &lt;script&gt;\"");
        assertThat(html).doesNotContain("<script>", "onmouseover=");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5803")
    @Test
    @DisplayName("Allowed http/https links receive rel=\"noopener noreferrer\" and preserve optional title; bare or control-char URLs are rejected")
    void safeLinksRenderWithNoopener() {
        String html = markdown.render("[docs](https://example.org/docs \"API Docs\") and [issue](/issues/P-I-0001) and [http](http://example.test/a)");
        assertThat(html).contains("<a href=\"https://example.org/docs\" title=\"API Docs\" rel=\"noopener noreferrer\">docs</a>");
        assertThat(html).contains("<a href=\"/issues/P-I-0001\">issue</a>");
        assertThat(html).contains("<a href=\"http://example.test/a\" rel=\"noopener noreferrer\">http</a>");
        assertThat(html).doesNotContain("target=");

        assertThat(SafeMarkdown.isAllowedHref(null)).isFalse();
        assertThat(SafeMarkdown.isAllowedHref("   ")).isFalse();
        for (String scheme : List.of("http", "https")) {
            assertThat(SafeMarkdown.isAllowedHref(scheme + "://")).as("%s without a host", scheme).isFalse();
        }
        assertThat(SafeMarkdown.isAllowedHref("/path\u0007bell")).isFalse();
        assertThat(SafeMarkdown.isAllowedHref("/path\u007fdel")).isFalse();
        assertThat(SafeMarkdown.isAllowedHref("/path\\back")).isFalse();
        assertThat(SafeMarkdown.isAllowedHref("relative/no-slash")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5804")
    @Test
    @DisplayName("Markdown image syntax never emits <img> tags and falls back to escaped alt or title text")
    void markdownImagesDoNotEmitImgTags() {
        String html = markdown.render("![Tracker pixel <script>](https://tracker.example/p.png)");
        assertThat(html).doesNotContain("<img", "tracker.example", "<script>");
        assertThat(html).contains("Tracker pixel");

        String nested = markdown.render("![Status `ok` **bold**](https://tracker.example/s.png)");
        assertThat(nested).doesNotContain("<img", "tracker.example").contains("Status ok bold");

        String titleOnly = markdown.render("![](https://tracker.example/t.png \"Fallback Title\")");
        assertThat(titleOnly).doesNotContain("<img", "tracker.example").contains("Fallback Title");

        String empty = markdown.render("![](https://tracker.example/e.png)");
        assertThat(empty).doesNotContain("<img", "tracker.example");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5805")
    @Test
    @DisplayName("Every th:utext across all admin templates routes exclusively through markdown.render(...)")
    void everyTemplateUtextUsesSafeMarkdown() throws IOException {
        List<String> violations = new ArrayList<>();
        int checked = 0;
        try (Stream<Path> files = Files.list(TEMPLATES_DIR)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".html")).sorted().toList()) {
                String content = Files.readString(file, StandardCharsets.UTF_8);
                Matcher matcher = TH_UTEXT.matcher(content);
                while (matcher.find()) {
                    checked++;
                    String expr = matcher.group(1).strip();
                    if (!SAFE_MARKDOWN_EXPR.matcher(expr).matches()) {
                        violations.add(file.getFileName() + ": th:utext=\"" + expr + "\"");
                    }
                }
            }
        }
        assertThat(checked).as("th:utext usages audited across admin templates").isPositive();
        assertThat(violations).as("th:utext expressions bypassing markdown.render(...)").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7070")
    @Test
    @DisplayName("the pages of work rules show the body of a rule or of a proposal as rendered Markdown, never as its "
            + "source text (only the field that edits it holds the source)")
    void ruleBodiesAreShownRendered() throws IOException {
        Pattern sourceShown = Pattern.compile("<(?!textarea\\b)(\\w+)[^>]*th:text=\"\\$\\{[^\"]*\\.body\\(\\)[^\"]*}\"");
        List<String> shown = new ArrayList<>();
        for (String name : List.of("project-rules.html", "rule-fragments.html", "rule-set-detail.html")) {
            Matcher matcher = sourceShown.matcher(Files.readString(TEMPLATES_DIR.resolve(name), StandardCharsets.UTF_8));
            while (matcher.find()) {
                shown.add(name + ": " + matcher.group());
            }
        }
        assertThat(shown).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5806")
    @Test
    @DisplayName("Pathological GFM tables never amplify output or throw maxCells parser exceptions")
    void pathologicalGfmTablesStayBoundedAndNeverThrow() {
        // 250-column header with 1,500 short rows (~375,000 padded cells in 4 KB input)
        String header = "|" + "a|".repeat(250);
        String delim = "|" + "-|".repeat(250);
        String body = "|x|\n".repeat(1500);
        String amp4k = header + "\n" + delim + "\n" + body;
        String html4k = markdown.render(amp4k);
        assertThat(html4k).isNotEmpty();
        assertThat(html4k.length()).isLessThanOrEqualTo(SafeMarkdown.outputBudgetFor(amp4k.length()));
        assertThat(html4k).doesNotContain("<table>");

        // 500-column table over >1,000,000 padded cells (~8 KB input, previously threw IllegalArgumentException)
        String bigHeader = "|" + "a|".repeat(500);
        String bigDelim = "|" + "-|".repeat(500);
        String bigBody = "|x|\n".repeat(2500);
        String amp8k = bigHeader + "\n" + bigDelim + "\n" + bigBody;
        String html8k = markdown.render(amp8k);
        assertThat(html8k).isNotEmpty();
        assertThat(html8k.length()).isLessThanOrEqualTo(SafeMarkdown.outputBudgetFor(amp8k.length()));
        assertThat(html8k).doesNotContain("<table>");

        // Blockquote-wrapped pathological table is also caught
        String quotedAmp = "> " + header + "\n> " + delim + "\n" + "> |x|\n".repeat(20);
        String htmlQuoted = markdown.render(quotedAmp);
        assertThat(htmlQuoted).isNotEmpty().doesNotContain("<table>");

        // Oversized input (> MAX_INPUT_CHARS) falls back safely to escaped plain text without raw HTML
        String huge = "<script>x</script>\n" + "a".repeat(SafeMarkdown.MAX_INPUT_CHARS + 100);
        String htmlHuge = markdown.render(huge);
        assertThat(htmlHuge).startsWith("<p>&lt;script&gt;x&lt;/script&gt;<br />").endsWith("…</p>\n");
        assertThat(htmlHuge).doesNotContain("<script>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5807")
    @Test
    @DisplayName("Output expansion budget falls back to escaped plain text when rendered HTML exceeds cap")
    void outputBudgetFallsBackToEscapedPlainText() {
        // the HTML of 3,000 task-list items is longer than MAX_OUTPUT_CHARS, triggering fallback
        String taskSpam = "- [x] <b>a</b>\n".repeat(3000);
        String html = markdown.render(taskSpam);
        assertThat(html).startsWith("<p>- [x] &lt;b&gt;a&lt;/b&gt;<br />");
        assertThat(html).doesNotContain("type=\"checkbox\"", "<b>");

        // Valid GFM table within cell and output budget still renders as <table>
        String validTable = "| A | B |\n|---|---|\n" + "| 1 | 2 |\n".repeat(20);
        assertThat(markdown.render(validTable)).contains("<div class=\"md-table-wrap\"><table>");

        // Plain-text fallback escapes &, <, >, ", ' and newlines
        String allChars = "a & b <c> \"d\" 'e'\n" + "z".repeat(SafeMarkdown.MAX_INPUT_CHARS + 5);
        String plain = markdown.render(allChars);
        assertThat(plain).startsWith("<p>a &amp; b &lt;c&gt; &quot;d&quot; &#39;e&#39;<br />");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7071")
    @Test
    @DisplayName("A delimiter-like line or a quoted one above a large table does not hide the table from the cell estimate")
    void aDelimiterLikeLineCannotHideALargerTableBelowIt() {
        String header = "|" + "a|".repeat(250);
        String delim = "|" + "-|".repeat(250);
        String hidden = "|-|\n" + header + "\n" + delim + "\n" + "|x|\n".repeat(1500);
        assertThat(SafeMarkdown.exceedsTableCellBudget(hidden)).isTrue();
        String quoted = "> |-|\n> " + header + "\n> " + delim + "\n" + "> |x|\n".repeat(1500);
        assertThat(SafeMarkdown.exceedsTableCellBudget(quoted)).isTrue();

        String small = "|-|\n| A | B |\n|---|---|\n" + "| 1 | 2 |\n".repeat(20);
        assertThat(SafeMarkdown.exceedsTableCellBudget(small)).isFalse();
        assertThat(markdown.render(small)).contains("<table>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7866")
    @Test
    @DisplayName("The cell estimate counts the columns of a delimiter row, whose cells hold hyphens with an optional colon "
            + "at either end, and takes a line of another form for text")
    void onlyADelimiterRowCountsForTheCellEstimate() {
        for (String text : List.of("|a|-|", "||", "| |", "| : | - |", "| -a- | --- |", "| - |   |", "| -:- | --- |")) {
            assertThat(SafeMarkdown.exceedsTableCellBudget("h\n" + text + "\n" + "r\n".repeat(SafeMarkdown.MAX_TABLE_CELLS)))
                    .as("text: %s", text).isFalse();
        }
        // a table has its columns times its lines, header and delimiter row included: 2 x (2 + 998) cells are the most allowed
        for (String row : List.of(":---: | :---", "  \t---  \t |  :---: ", "|\t-\t|\t-\t|", "|- | -|")) {
            assertThat(SafeMarkdown.exceedsTableCellBudget("h\n" + row + "\n" + "r\n".repeat(998))).as("fits: %s", row).isFalse();
            assertThat(SafeMarkdown.exceedsTableCellBudget("h\n" + row + "\n" + "r\n".repeat(999))).as("over: %s", row).isTrue();
        }
        String threeColumns = "h\n| :--: | --: | :-- |\n";
        assertThat(SafeMarkdown.exceedsTableCellBudget(threeColumns + "r\n".repeat(664))).as("3 x 666 cells").isFalse();
        assertThat(SafeMarkdown.exceedsTableCellBudget(threeColumns + "r\n".repeat(665))).as("3 x 667 cells").isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7072")
    @ParameterizedTest
    @ValueSource(ints = {0x3000, 0x2003, 0x2028, 0x1680})
    @DisplayName("only spaces and tabs make a blank line: a line of another white space is a row of the table above it, so it "
            + "does not end the cell estimate, and the text is rendered and previewed without the table")
    void aLineOfOtherWhiteSpaceDoesNotEndTheTable(int whiteSpace) {
        String head = "|" + "a|".repeat(500) + "\n|" + "-|".repeat(500) + "\n";
        String table = head + Character.toString(whiteSpace) + "\n" + "|x|\n".repeat(2500);
        assertThat(SafeMarkdown.exceedsTableCellBudget(table)).isTrue();
        assertThat(markdown.render(table)).isNotEmpty().doesNotContain("<table>");
        assertThat(SafeMarkdown.plainText(table)).startsWith("|a|a|");
        String quoted = "> " + table.replace("\n", "\n> ");
        assertThat(SafeMarkdown.exceedsTableCellBudget(quoted)).isTrue();

        String ended = head + " \t\n" + "|x|\n".repeat(2500);
        assertThat(SafeMarkdown.exceedsTableCellBudget(ended)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7972")
    @ParameterizedTest
    @ValueSource(ints = {0x202E, 0x2066, 0x200B, 0xFEFF, 0x7})
    @DisplayName("a preview of a text that is too long for the parser, or that is nothing but marks, shows none of the characters that show nothing")
    void aPreviewWithoutTheParserHoldsNoInvisibleCharacter(int invisible) {
        String character = Character.toString(invisible);
        String visible = "a".repeat(SafeMarkdown.MAX_INPUT_CHARS - 1);
        assertThat(SafeMarkdown.plainText(character + visible + "b")).isEqualTo(visible);
        assertThat(SafeMarkdown.plainText("***" + character)).isEqualTo("***");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7073")
    @Test
    @DisplayName("a quote mark behind four spaces or a tab is a row of the table above it, and one behind fewer ends the table")
    void anIndentedQuoteMarkDoesNotEndTheTable() {
        String head = "|" + "a|".repeat(500) + "\n|" + "-|".repeat(500) + "\n";
        String rows = "|x|\n".repeat(2500);
        assertThat(SafeMarkdown.exceedsTableCellBudget(head + "    >\n" + rows)).isTrue();
        assertThat(SafeMarkdown.exceedsTableCellBudget(head + "\t>\n" + rows)).isTrue();
        assertThat(SafeMarkdown.exceedsTableCellBudget(head + "   >\n" + rows)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7074")
    @Test
    @DisplayName("The plain-text fallback stays within the output ceiling for text that escapes to five or seven times its length, and never ends on half a character")
    void thePlainTextFallbackStaysWithinTheOutputCeiling() {
        String ampersands = "&".repeat(SafeMarkdown.MAX_INPUT_CHARS);
        String html = markdown.render(ampersands);
        assertThat(html.length()).isLessThanOrEqualTo(SafeMarkdown.MAX_OUTPUT_CHARS);
        assertThat(html).startsWith("<p>&amp;&amp;").endsWith("&amp;…</p>\n");

        String lines = "\n".repeat(10) + "x\n".repeat(SafeMarkdown.MAX_INPUT_CHARS);
        assertThat(markdown.render(lines).length()).isLessThanOrEqualTo(SafeMarkdown.MAX_OUTPUT_CHARS);

        // 20,000 escaped ampersands put the ceiling in the middle of an emoji (an odd number of chars after them)
        String emoji = "&".repeat(20_000) + "\uD83D\uDE00".repeat(20_000);
        String cut = markdown.render(emoji);
        assertThat(cut.length()).isLessThanOrEqualTo(SafeMarkdown.MAX_OUTPUT_CHARS);
        assertThat(cut).endsWith("\uD83D\uDE00…</p>\n");
    }
}
