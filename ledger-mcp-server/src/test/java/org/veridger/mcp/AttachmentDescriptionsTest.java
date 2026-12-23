// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import java.util.PropertyResourceBundle;
import java.util.ResourceBundle;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Attachment tool descriptions after HTTP ticket transfer: a local file travels with the CLI,
 * and artifact_chunk and artifact_download_chunk are only for clients that have no HTTP path to the server. The test reads
 * the message bundles directly, so it needs no database.
 */
@VeridgerKind("UNIT")
class AttachmentDescriptionsTest {

    private static final String ENGLISH_ONLY = "Only for clients that have no HTTP path to the server.";
    private static final String KOREAN_ONLY = "서버로 가는 HTTP 경로가 없는 클라이언트 전용이다.";

    private static ResourceBundle messages(String path) throws IOException {
        try (InputStream stream = AttachmentDescriptionsTest.class.getResourceAsStream(path)) {
            return new PropertyResourceBundle(Objects.requireNonNull(stream));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6566")
    @Test
    @DisplayName("ATA-047: artifact_chunk is the path of a client without HTTP, never of a local file; begin and read name the CLI")
    void englishDescriptionsSendLocalFilesThroughTheCli() throws IOException {
        ResourceBundle english = messages("/messages/mcp.properties");

        assertThat(english.getString("tool.artifact_chunk")).startsWith(ENGLISH_ONLY)
                .contains("Do not use it for local files", "ledger-cli attachments-upload plan", "artifact_begin",
                        "attachments-upload send", "262144", "ARTIFACT_BUSY", "retry the same chunk later",
                        "Retry by uploadId, sequence and chunkSha256");
        assertThat(english.getString("tool.artifact_begin")).contains("Do not read local files into base64",
                "artifact_chunk", "attachments-upload plan", "attachments-upload send", "operationKey",
                "artifact_finish", "64 MiB");
        assertThat(english.getString("tool.artifact_read")).contains("Do not page the file with artifact_download_chunk",
                "attachments-download");
        assertThat(english.getString("tool.artifact_download_chunk")).startsWith(ENGLISH_ONLY)
                .contains("attachments-download");
        assertThat(english.getString("tool.artifact_status")).contains("artifact_chunk");
        assertThat(english.getString("param.artifact_data")).contains("only for clients that have no HTTP path");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6567")
    @Test
    @DisplayName("ATA-047: the Korean descriptions say the same about artifact_chunk, artifact_begin and artifact_read")
    void koreanDescriptionsSayTheSame() throws IOException {
        ResourceBundle korean = messages("/messages/mcp_ko.properties");

        assertThat(korean.getString("tool.artifact_chunk")).startsWith(KOREAN_ONLY)
                .contains("로컬 파일에는 쓰지 않는다", "ledger-cli attachments-upload plan", "artifact_begin",
                        "attachments-upload send", "262144", "ARTIFACT_BUSY");
        assertThat(korean.getString("tool.artifact_begin")).contains("로컬 파일을 Base64로 읽어", "artifact_chunk",
                "attachments-upload plan", "attachments-upload send");
        assertThat(korean.getString("tool.artifact_read")).contains("artifact_download_chunk로 파일을 쪽 단위로 읽지 않는다",
                "attachments-download");
        assertThat(korean.getString("tool.artifact_download_chunk")).startsWith(KOREAN_ONLY)
                .contains("attachments-download");
        assertThat(korean.getString("param.artifact_data")).contains("HTTP 경로가 없는 클라이언트");
    }
}
