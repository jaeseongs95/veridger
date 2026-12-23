// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.ToolContract;

/**
 * The attachment steps of {@code docs/mcp.md} and {@code docs/mcp.ko.md} name the tool that returns the file content (not
 * {@code artifact_read}, which answers the plan and the ticket only). The documents also tell the version marker of the tool
 * descriptions, which follows the build, and the SHA-256 fingerprint, the one review gate of the descriptions. The text is
 * read as it is written (a wrapped line is one sentence).
 */
@VeridgerKind("UNIT")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6154")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("the download steps name artifact_read for the plan and artifact_download_chunk for the content, and say that artifact_read returns no content")
    void theDownloadStepsNameBothTools(Language language) {
        String download = bullet(language, language == Language.KO ? "원본 다운로드." : "Download an original.");
        String mcpOnly = bullet(language, language == Language.KO ? "MCP 도구로 전송." : "MCP-only transfer.");

        assertThat(ToolContract.all()).contains("artifact_read", "artifact_download_chunk");
        assertThat(download).contains("`artifact_read`", "`artifact_download_chunk`", "`attachments-download`");
        assertThat(mcpOnly).contains("`artifact_download_chunk`", "`downloadTicket`", "`offsetBytes`", "`size`", "`totalBytes`");
        assertThat(download).contains(language == Language.KO ? "파일 내용은 돌려주지 않습니다" : "never the file content");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6155")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("a paragraph that tells to request data, size and totalBytes names artifact_download_chunk, the tool that has them")
    void theFieldsOfAPageAreAttributedToTheTool(Language language) {
        List<String> naming = paragraphs(language).stream()
                .filter(paragraph -> paragraph.contains("\"totalBytes\"") || paragraph.contains("byte-range")
                        || paragraph.contains("바이트 구간"))
                .toList();

        assertThat(naming).isNotEmpty().allSatisfy(paragraph -> assertThat(paragraph).contains("`artifact_download_chunk`"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6156")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("the reference tells the version marker of the tool descriptions, the stale rule and that the marker comes from the version of the build")
    void theVersionMarkerIsDocumented(Language language) {
        String text = String.join("\n", paragraphs(language));

        assertThat(text).contains("[Veridger ", "`ToolCatalog`", "`tools/list`");
        assertThat(text).contains(language == Language.KO ? "낡은 정의" : "stale definition");
        assertThat(text).contains(language == Language.KO ? "다시 연결하거나 새 세션을 여세요" : "connect again or open a new session");
        assertThat(text).contains(language == Language.KO ? "표기는 빌드 판본입니다" : "The marker is the version of the build");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6157")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("the reference makes the SHA-256 fingerprint the only review gate of the descriptions, says what the marker and the fingerprint do not ensure, and names no per-tool version key")
    void theFingerprintIsTheOnlyReviewGate(Language language) {
        String document = Repository.read(file(language));
        String text = String.join("\n", paragraphs(language));

        assertThat(document).doesNotContain("descriptionVersion");
        assertThat(document).doesNotContain("descriptionSha256");
        assertThat(text).contains("`<tool>=", "`ToolAdapter`",
                "ledger-mcp-server/src/test/resources/tool-description-fingerprints.properties", "SHA-256",
                "inspectToolDescription -Ptool=<name>");
        if (language == Language.KO) {
            assertThat(text).contains("유일한 게이트", "도구마다 판본을 선언하지도 않습니다", "릴리스마다 빌드 판본만",
                    "설명 문구만 고치는 것은 그 자체가 검토", "새 해시를 출력하지 않습니다");
            assertThat(document).contains("| 보장하지 않는 것 | 설명을 다시 읽었다는 사실 | 도구 뒤 서비스만 바뀐 경우");
        } else {
            assertThat(text).contains("only gate for reviewing the descriptions", "no tool declares a version of its own",
                    "move the version of the build and nothing per tool", "Editing only the text of a description is a review",
                    "does not print the new hash");
            assertThat(document).contains("| Does not ensure | that a description was read again | that a description still matches a change made only in the services");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6158")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("the reference says that the central processing of the served schema has a fingerprint of its own that fails for every tool, and what it covers")
    void theSchemaProcessingFingerprintIsDocumented(Language language) {
        String document = Repository.read(file(language));
        String text = String.join("\n", paragraphs(language));

        assertThat(text).contains("`catalog.schemaProcessing`", "`SchemaDocument`", "`org.veridger.mcp.catalog`",
                "`org.veridger.mcp.reflection`", "`gradle/libs.versions.toml`");
        if (language == Language.KO) {
            assertThat(text).contains("모든 도구의 설명을 제공되는 스키마와 대조해 읽을 때까지 그 시험이 실패합니다");
            assertThat(document).contains("모든 도구에 대해 한꺼번에, 제공 스키마의 중앙 처리가 바뀔 때",
                    "열거형을 채우는 활성 공통 코드가 바뀐 경우");
        } else {
            assertThat(text).contains("its test fails for all tools at once until their descriptions were read against the schema they are served");
            assertThat(document).contains("for every tool at once, the central processing of the served schema changes",
                    "or the active common codes that fill an enumeration");
        }
    }
}
