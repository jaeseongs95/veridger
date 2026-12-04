// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.domain.rule.ToolContract;

/**
 * I-0113 and S-0010: the attachment steps of {@code docs/mcp.md} and {@code docs/mcp.ko.md} name the tool that returns the file
 * content (not {@code artifact_read}, which answers the plan and the ticket only), and the documents tell the version marker of the
 * tool descriptions and how a release moves it. The text is read as it is written (a wrapped line is one sentence).
 */
class McpToolDocsTest {

    private static final Pattern PARAGRAPH_BREAK = Pattern.compile("\\R\\s*\\R");
    private static final Pattern WRAP = Pattern.compile("\\s*\\R\\s*");

    private static String file(Language language) {
        return language == Language.KO ? "docs/mcp.ko.md" : "docs/mcp.md";
    }

    /** The paragraphs of the document outside code fences and tables, a wrapped line joined to one. */
    private static List<String> paragraphs(Language language) {
        List<String> result = new ArrayList<>();
        for (String block : PARAGRAPH_BREAK.split(Repository.read(file(language)))) {
            String stripped = block.strip();
            if (!stripped.startsWith("|") && !stripped.startsWith("```")) {
                result.add(WRAP.matcher(stripped).replaceAll(" "));
            }
        }
        return result;
    }

    /** The bullet of the attachment section that starts with the bold title, without the following bullets. */
    private static String bullet(Language language, String title) {
        for (String paragraph : paragraphs(language)) {
            int start = paragraph.indexOf("- **" + title + "**");
            if (start >= 0) {
                int next = paragraph.indexOf(" - **", start + 1);
                return next < 0 ? paragraph.substring(start) : paragraph.substring(start, next);
            }
        }
        throw new AssertionError(file(language) + " has no bullet " + title);
    }

    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("I0113-01: the download steps name artifact_read for the plan and artifact_download_chunk for the content, and say that artifact_read returns no content")
    void theDownloadStepsNameBothTools(Language language) {
        String download = bullet(language, language == Language.KO ? "원본 다운로드." : "Download an original.");
        String mcpOnly = bullet(language, language == Language.KO ? "MCP 도구로 전송." : "MCP-only transfer.");

        assertThat(ToolContract.all()).contains("artifact_read", "artifact_download_chunk");
        assertThat(download).contains("`artifact_read`", "`artifact_download_chunk`", "`attachments-download`");
        assertThat(mcpOnly).contains("`artifact_download_chunk`", "`downloadTicket`", "`offsetBytes`", "`size`", "`totalBytes`");
        assertThat(download).contains(language == Language.KO ? "파일 내용은 돌려주지 않습니다" : "never the file content");
    }

    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("I0113-02: a paragraph that tells to request data, size and totalBytes names artifact_download_chunk, the tool that has them")
    void theFieldsOfAPageAreAttributedToTheTool(Language language) {
        List<String> naming = paragraphs(language).stream()
                .filter(paragraph -> paragraph.contains("\"totalBytes\"") || paragraph.contains("byte-range")
                        || paragraph.contains("바이트 구간"))
                .toList();

        assertThat(naming).isNotEmpty().allSatisfy(paragraph -> assertThat(paragraph).contains("`artifact_download_chunk`"));
    }

    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("S0010-08: the reference tells the version marker of the tool descriptions, the stale rule and the release step that moves the declared versions")
    void theVersionMarkerAndTheReleaseStepAreDocumented(Language language) {
        String text = String.join("\n", paragraphs(language));

        assertThat(text).contains("[Veridger ", "`<tool>.descriptionVersion`", "`<tool>.descriptionSha256`",
                "`ToolAdapter`", "ledger-mcp-server/src/main/resources/messages/mcp.properties", "`ToolCatalog`",
                "`tools/list`");
        assertThat(text).contains(language == Language.KO ? "낡은 정의" : "stale definition");
        assertThat(text).contains(language == Language.KO ? "다시 연결하거나 새 세션을 여세요" : "connect again or open a new session");
        assertThat(text).contains(language == Language.KO ? "릴리스마다" : "At every release");
        assertThat(text).contains("SHA-256", "inspectToolDescription");
    }
}
