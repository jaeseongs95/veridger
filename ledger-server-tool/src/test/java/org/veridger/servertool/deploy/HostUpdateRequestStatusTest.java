// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.release.UpdateState;

@VeridgerKind("UNIT")
class HostUpdateRequestStatusTest {

    private static final String CLI_HASH = "a".repeat(64);
    private static final String MCP_HASH = "B".repeat(64);
    private static final String ADMIN_HASH = "c".repeat(64);
    private static final String TOOL_HASH = "d".repeat(64);

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7404")
    @Test
    @DisplayName("request parser accepts UTF-8 BOM, normalizes uppercase hex digests, and keeps optional metadata")
    void parsesValidRequestWithBom() {
        String content = "\uFEFF"
                + "targetVersion=17.1.2\n"
                + "tagName=v17.1.2\n"
                + "requestedBy=admin\n"
                + "requestedAt=2026-12-21T07:30:00Z\n"
                + "sha256.ledger-cli.jar=" + CLI_HASH + "\n"
                + "sha256.ledger-mcp-server.jar=" + MCP_HASH + "\n"
                + "sha256.ledger-admin-web.jar=" + ADMIN_HASH + "\n"
                + "sha256.ledger-server-tool.jar=" + TOOL_HASH + "\n";

        HostUpdateRequest parsed = HostUpdateRequest.parse(content.getBytes(StandardCharsets.UTF_8));

        assertThat(parsed.targetVersion().text()).isEqualTo("17.1.2");
        assertThat(parsed.tagName()).isEqualTo("v17.1.2");
        assertThat(parsed.requestedBy()).isEqualTo("admin");
        assertThat(parsed.requestedAt()).isEqualTo("2026-12-21T07:30:00Z");
        assertThat(parsed.sha256ByJar()).containsEntry(DeployLayout.CLI_JAR, CLI_HASH)
                .containsEntry(DeployLayout.MCP_JAR, "b".repeat(64))
                .containsEntry(DeployLayout.ADMIN_JAR, ADMIN_HASH)
                .containsEntry(DeployLayout.SERVER_TOOL_JAR, TOOL_HASH);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7405")
    @Test
    @DisplayName("request parser accepts omitted tagName and derives vMAJOR.MINOR.PATCH")
    void derivesTagNameWhenAbsent() {
        String content = "targetVersion=17.1.2\n"
                + "sha256.ledger-cli.jar=" + CLI_HASH + "\n"
                + "sha256.ledger-mcp-server.jar=" + "b".repeat(64) + "\n"
                + "sha256.ledger-admin-web.jar=" + ADMIN_HASH + "\n"
                + "sha256.ledger-server-tool.jar=" + TOOL_HASH + "\n";

        HostUpdateRequest parsed = HostUpdateRequest.parse(content.getBytes(StandardCharsets.UTF_8));
        assertThat(parsed.tagName()).isEqualTo("v17.1.2");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7406")
    @ParameterizedTest
    @ValueSource(strings = {"", "17.1", "v17.1.2", "17.1.2-rc1", "17.1.2.3"})
    @DisplayName("request parser rejects non-strict targetVersion values")
    void rejectsInvalidTargetVersion(String version) {
        String content = "targetVersion=" + version + "\n"
                + "sha256.ledger-cli.jar=" + CLI_HASH + "\n"
                + "sha256.ledger-mcp-server.jar=" + "b".repeat(64) + "\n"
                + "sha256.ledger-admin-web.jar=" + ADMIN_HASH + "\n"
                + "sha256.ledger-server-tool.jar=" + TOOL_HASH + "\n";

        assertThatThrownBy(() -> HostUpdateRequest.parse(content.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid targetVersion in request.properties");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7407")
    @Test
    @DisplayName("request parser rejects mismatched tagName, a missing digest, one that is no digest, invalid UTF-8, and oversized payload")
    void rejectsMalformedRequests() {
        String mismatchedTag = "targetVersion=17.1.2\n"
                + "tagName=v17.1.1\n"
                + "sha256.ledger-cli.jar=" + CLI_HASH + "\n"
                + "sha256.ledger-mcp-server.jar=" + "b".repeat(64) + "\n"
                + "sha256.ledger-admin-web.jar=" + ADMIN_HASH + "\n"
                + "sha256.ledger-server-tool.jar=" + TOOL_HASH + "\n";
        assertThatThrownBy(() -> HostUpdateRequest.parse(mismatchedTag.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("tagName does not match targetVersion in request.properties");

        for (String digestOfTheServer : List.of("", "sha256.ledger-mcp-server.jar=nothex\n")) {
            String withoutDigest = "targetVersion=17.1.2\n"
                    + "sha256.ledger-cli.jar=" + CLI_HASH + "\n"
                    + digestOfTheServer
                    + "sha256.ledger-admin-web.jar=" + ADMIN_HASH + "\n"
                    + "sha256.ledger-server-tool.jar=" + TOOL_HASH + "\n";
            assertThatThrownBy(() -> HostUpdateRequest.parse(withoutDigest.getBytes(StandardCharsets.UTF_8)))
                    .as("digest line [%s]", digestOfTheServer).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("missing or invalid sha256 digest for ledger-mcp-server.jar");
        }

        assertThatThrownBy(() -> HostUpdateRequest.parse(new byte[] {(byte) 0xFF, (byte) 0xFE}))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("request.properties is not valid UTF-8");

        assertThatThrownBy(() -> HostUpdateRequest.parse(new byte[(int) HostUpdateApplyOptions.MAX_REQUEST_BYTES + 1]))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("request.properties exceeds size cap");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7408")
    @Test
    @DisplayName("status.properties encodes UTF-8 without BOM, LF endings, escaped backslashes, and round-trips via Properties.load")
    void statusMatchesAdminWebReaderContract() throws Exception {
        String rawDetail = "  Migration failed\r\nbackup: C:\\ProgramData\\veridger\\lib\\backup=1\tinfo  ";
        HostUpdateStatus status = HostUpdateStatus.of(
                UpdateState.RECOVERY_REQUIRED,
                "17.2.0",
                Instant.parse("2026-12-21T07:30:45.789Z"),
                rawDetail);

        byte[] encoded = status.toPropertiesBytes();
        assertThat(encoded.length).isGreaterThanOrEqualTo(3);
        assertThat(java.util.Arrays.copyOf(encoded, 3))
                .isNotEqualTo(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});

        String text = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(encoded)).toString();
        assertThat(text).doesNotContain("\r");
        assertThat(text).startsWith("state=RECOVERY_REQUIRED\n");
        assertThat(text).contains("targetVersion=17.2.0\n");
        assertThat(text).contains("updatedAt=2026-12-21T07:30:45Z\n");

        Properties properties = new Properties();
        properties.load(new StringReader(text));
        assertThat(properties.getProperty("state")).isEqualTo("RECOVERY_REQUIRED");
        assertThat(properties.getProperty("targetVersion")).isEqualTo("17.2.0");
        assertThat(properties.getProperty("updatedAt")).isEqualTo("2026-12-21T07:30:45Z");
        assertThat(properties.getProperty("detail"))
                .isEqualTo("Migration failed  backup: C:\\ProgramData\\veridger\\lib\\backup=1 info");

        HostUpdateStatus roundTripped = HostUpdateStatus.parse(encoded);
        assertThat(roundTripped.state()).isEqualTo(UpdateState.RECOVERY_REQUIRED);
        assertThat(roundTripped.targetVersion()).isEqualTo("17.2.0");
        assertThat(roundTripped.updatedAt()).isEqualTo("2026-12-21T07:30:45Z");
        assertThat(roundTripped.detail())
                .isEqualTo("Migration failed  backup: C:\\ProgramData\\veridger\\lib\\backup=1 info");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7409")
    @Test
    @DisplayName("status detail is truncated to 512 chars")
    void truncatesLongDetail() {
        HostUpdateStatus status = HostUpdateStatus.of(
                UpdateState.FAILED, "17.2.0", Instant.parse("2026-12-21T07:30:00Z"), "x".repeat(700));
        assertThat(status.detail()).hasSize(512);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7410")
    @ParameterizedTest
    @EnumSource(UpdateState.class)
    @DisplayName("State.parse round-trips every defined token")
    void stateParseRoundTrips(UpdateState state) {
        assertThat(UpdateState.parse(state.name())).isEqualTo(state);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7411")
    @ParameterizedTest
    @ValueSource(strings = {"", "UPDATED", "BOGUS"})
    @DisplayName("State.parse maps unknown tokens to UNKNOWN")
    void stateParseDefaultsToUnknown(String raw) {
        assertThat(UpdateState.parse(raw)).isEqualTo(UpdateState.UNKNOWN);
    }
}
