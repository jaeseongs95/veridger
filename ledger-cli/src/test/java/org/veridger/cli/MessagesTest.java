// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class MessagesTest {

    private static Properties load(String name) throws IOException {
        Properties properties = new Properties();
        try (InputStream stream = new ClassPathResource(name).getInputStream()) {
            properties.load(new java.io.InputStreamReader(stream, java.nio.charset.StandardCharsets.UTF_8));
        }
        return properties;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6237")
    @Test
    @DisplayName("CLI-001 every error code, command and fixed text has a message in the default and the Korean bundle")
    void everyKeyIsDefinedInBothBundles() throws IOException {
        List<String> required = new ArrayList<>(List.of("usage.header", "secret-set.prompt", "secret-set.stored",
                "migrate.applied", "migrate.current", "driver-register.registered", "project-add.added", "code-set.set",
                "codes.line", "codes.line.relation", "grant.issued", "grant.never", "revoke.revoked", "grants.none", "grants.line", "mcp-check.ok",
                "attachments-check.summary", "attachments-check.files", "attachments-check.missing", "attachments-check.damaged",
                "attachments-check.unreferenced", "attachments-check.purged", "attachments-rekey.done", "attachments-key-create.created"));
        for (ErrorCode code : ErrorCode.values()) {
            required.add(code.messageKey());
        }
        for (CliCommand command : CliCommand.values()) {
            required.add(command.usageKey());
        }

        Properties base = load("messages.properties");
        Properties korean = load("messages_ko.properties");

        assertThat(base.stringPropertyNames()).containsAll(required);
        assertThat(korean.stringPropertyNames()).isEqualTo(base.stringPropertyNames());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6238")
    @Test
    @DisplayName("SFR-016 the messages of the refusals of the read rule name the path or the secret ({0}) in both languages, and the owner of an existing file is no reason of a refusal any more (no FOREIGN_OWNER)")
    void readRuleMessagesNameTheirSubject() throws IOException {
        for (ErrorCode code : List.of(ErrorCode.EMPTY_SECRET_FILE, ErrorCode.UNEXPECTED_FILE_TYPE)) {
            assertThat(load("messages.properties").getProperty(code.messageKey())).as("en %s", code).contains("{0}");
            assertThat(load("messages_ko.properties").getProperty(code.messageKey())).as("ko %s", code).contains("{0}");
        }
        assertThat(ErrorCode.values()).extracting(Enum::name).doesNotContain("FOREIGN_OWNER");
        assertThat(load("messages.properties").stringPropertyNames()).doesNotContain("error.FOREIGN_OWNER");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6239")
    @Test
    @DisplayName("CLI-OAUTH-01 the OAuth refusals tell the failed server metadata and the failed browser sign-in apart in both languages, and the unusable private storage is a warning that names the folder and the reason ({0}, {1})")
    void oauthFailureKindsAreToldApart() throws IOException {
        for (String bundle : List.of("messages.properties", "messages_ko.properties")) {
            Properties properties = load(bundle);
            String metadata = properties.getProperty(ErrorCode.MCP_OAUTH_METADATA_FAILED.messageKey());
            String signIn = properties.getProperty(ErrorCode.MCP_OAUTH_FAILED.messageKey());
            assertThat(metadata).as(bundle).isNotBlank().isNotEqualTo(signIn);
            assertThat(signIn).as(bundle).isNotBlank();
            assertThat(properties.getProperty("mcp.oauth.cache.unavailable")).as(bundle).contains("{0}").contains("{1}");
            assertThat(metadata + signIn).as(bundle).doesNotContain("{0}");
        }
        assertThat(load("messages.properties").getProperty(ErrorCode.MCP_OAUTH_METADATA_FAILED.messageKey()))
                .contains("metadata");
        assertThat(load("messages.properties").getProperty(ErrorCode.MCP_OAUTH_FAILED.messageKey())).contains("browser")
                .doesNotContain("metadata");
        assertThat(load("messages_ko.properties").getProperty(ErrorCode.MCP_OAUTH_METADATA_FAILED.messageKey()))
                .contains("메타데이터");
        assertThat(load("messages_ko.properties").getProperty(ErrorCode.MCP_OAUTH_FAILED.messageKey())).contains("브라우저")
                .doesNotContain("메타데이터");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6240")
    @Test
    @DisplayName("PCS-001 the removed commands leave no error code and no key in either bundle: no seal-host, tls-issue, tls-renew and no TLS error")
    void pcs001_noKeyOfTheRemovedCommands() throws IOException {
        assertThat(ErrorCode.values()).extracting(Enum::name).noneMatch(name -> name.startsWith("TLS_"));
        for (String bundle : List.of("messages.properties", "messages_ko.properties")) {
            assertThat(load(bundle).stringPropertyNames()).as(bundle).noneMatch(key -> key.startsWith("usage.seal-host")
                    || key.startsWith("usage.tls-") || key.startsWith("seal-host.") || key.startsWith("tls.") || key.startsWith("error.TLS_"));
        }
    }
}
