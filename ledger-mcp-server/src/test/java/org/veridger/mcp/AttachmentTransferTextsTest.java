// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Objects;
import java.util.PropertyResourceBundle;
import java.util.ResourceBundle;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * the texts that tell a client how to send a file after the transfer address and the owner's switch of
 * {@code artifact_chunk}: the descriptions of the tools and of their inputs, the instructions of the server and the refusal
 * {@code ARTIFACT_MCP_CHUNK_DISABLED} say that the CLI uses the {@code transferUrl} of the data object (and {@code --url} only when it is
 * null), that {@code artifact_chunk} is off unless the owner allows it, and give the three steps of the CLI. The test reads the message
 * bundles and the settings file directly, so it needs no database.
 */
@VeridgerKind("UNIT")
class AttachmentTransferTextsTest {

    private static final Pattern HANGUL = Pattern.compile("\\p{IsHangul}");
    private static final String SETTING = "ledger.attachments.transfer.mcp-chunks";

    private static ResourceBundle messages(String path) throws IOException {
        try (InputStream stream = AttachmentTransferTextsTest.class.getResourceAsStream(path)) {
            return new PropertyResourceBundle(Objects.requireNonNull(stream));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6569")
    @Test
    @DisplayName("the English texts say that artifact_chunk is refused unless the owner allows it, that the CLI takes the transferUrl of the data object, and that artifact_finish and artifact_status resume with the CLI")
    void englishTexts() throws IOException {
        ResourceBundle english = messages("/messages/mcp.properties");

        assertThat(english.getString("tool.artifact_chunk")).startsWith("Only for clients that have no HTTP path to the server.")
                .contains("ARTIFACT_MCP_CHUNK_DISABLED", SETTING, "stores nothing");
        assertThat(english.getString("tool.artifact_begin")).contains("transferUrl", "only when transferUrl is omitted",
                "--url=<server address>", "the server refuses artifact_chunk unless its owner allows it");
        assertThat(english.getString("tool.artifact_read")).contains("transferUrl", "only when transferUrl is omitted",
                "--url=<server address>", "attachments-download");
        assertThat(english.getString("tool.artifact_finish")).contains("rerun attachments-upload send")
                .doesNotContain("artifact_chunk", "unless the server runs on this machine");
        assertThat(english.getString("tool.artifact_status")).contains("attachments-upload send", "only where the owner allowed artifact_chunk");
        assertThat(english.getString("param.artifact_data")).contains("only where the owner allowed artifact_chunk");
        assertThat(english.getString("param.attachment_id"))
                .contains("only when the answer of artifact_begin has no transferUrl")
                .doesNotContain("unless the server runs on this machine");
        assertThat(english.getString("tool.artifact_begin")).doesNotContain("unless the server runs on this machine");
        assertThat(english.getString("tool.artifact_read")).doesNotContain("unless the server runs on this machine");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6570")
    @Test
    @DisplayName("the Korean texts say the same")
    void koreanTexts() throws IOException {
        ResourceBundle korean = messages("/messages/mcp_ko.properties");

        assertThat(korean.getString("tool.artifact_chunk")).startsWith("서버로 가는 HTTP 경로가 없는 클라이언트 전용이다.")
                .contains("ARTIFACT_MCP_CHUNK_DISABLED", SETTING, "아무것도 저장하지 않는다");
        assertThat(korean.getString("tool.artifact_begin")).contains("transferUrl", "--url=<서버 주소>", "artifact_chunk를 거절한다");
        assertThat(korean.getString("tool.artifact_read")).contains("transferUrl", "--url=<서버 주소>", "attachments-download");
        assertThat(korean.getString("tool.artifact_finish")).contains("attachments-upload send를 다시 실행하면")
                .doesNotContain("artifact_chunk");
        assertThat(korean.getString("tool.artifact_status")).contains("attachments-upload send", "artifact_chunk를 허용한 곳에서만");
        assertThat(korean.getString("param.artifact_data")).contains("artifact_chunk를 허용한");
        assertThat(korean.getString("param.attachment_id")).contains("transferUrl이 없을 때만")
                .doesNotContain("이 컴퓨터에서 돌지 않으면");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6571")
    @Test
    @DisplayName("the instructions of the server tell the transferUrl and that artifact_chunk is refused unless the owner allows it; the refusal names the three steps and the switch, in English and Korean")
    void instructionsAndTheRefusal() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        String instructions = Objects.requireNonNull(yaml.getObject())
                .getProperty("spring.ai.mcp.server.instructions");
        assertThat(instructions).contains("transferUrl", "--url=<server address>", "the server refuses it unless its owner allows it")
                .doesNotContain("unless the server runs on this machine");

        ResourceBundle english = ResourceBundle.getBundle("messages/ledger-errors", Locale.ROOT);
        ResourceBundle korean = ResourceBundle.getBundle("messages/ledger-errors", Locale.KOREAN);
        for (ResourceBundle bundle : new ResourceBundle[] {english, korean}) {
            assertThat(bundle.getString("error.ARTIFACT_MCP_CHUNK_DISABLED")).contains("ledger-cli attachments-upload plan",
                    "artifact_begin", "ledger-cli attachments-upload send", "--staging", "transferUrl", "--url=", "artifact_finish",
                    "attachmentId", SETTING);
        }
        assertThat(HANGUL.matcher(english.getString("error.ARTIFACT_MCP_CHUNK_DISABLED")).find()).isFalse();
        assertThat(HANGUL.matcher(korean.getString("error.ARTIFACT_MCP_CHUNK_DISABLED")).find()).isTrue();
    }
}
