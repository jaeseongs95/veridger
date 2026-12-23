// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.application.attachment.AttachmentTransferProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The settings of the transfer of the attachments ({@code ledger.attachments.transfer.*}) bound from a map the way Spring
 * Boot binds them from the environment, without a context: no address and no MCP chunks by default, an address with TLS (or one
 * of this machine without it) reduced to {@code scheme://authority}, and every other address refused at the start.
 */
@VeridgerKind("UNIT")
class AttachmentTransferPropertiesTest {

    private static AttachmentTransferProperties bind(Map<String, Object> values) {
        // a converter of this Binder alone (an editor initializer makes one): the shared one of Boot fills its editors
        // lazily without a lock, test classes run concurrently, and a lost race leaves "no converter" (for example
        // String -> Path) cached for the whole JVM
        return new Binder(List.of(new MapConfigurationPropertySource(values)), null, null, _ -> { })
                .bindOrCreate("ledger.attachments.transfer", Bindable.of(AttachmentTransferProperties.class));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1377")
    @Test
    @DisplayName("without a setting there is no address and artifact_chunk is off; blank is no address")
    void theDefaults() {
        AttachmentTransferProperties none = bind(new HashMap<>());

        assertThat(none.url()).isNull();
        assertThat(none.mcpChunks()).isFalse();
        assertThat(bind(Map.of("ledger.attachments.transfer.url", "  ")).url()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1374")
    @Test
    @DisplayName("the settings bind from their names; the address is reduced to scheme://authority with a lower-case scheme")
    void theSettingsBind() {
        AttachmentTransferProperties set = bind(Map.of("ledger.attachments.transfer.url", " https://ledger.example.org:8443/ ",
                "ledger.attachments.transfer.mcp-chunks", "true"));

        assertThat(set.url()).isEqualTo("https://ledger.example.org:8443");
        assertThat(set.mcpChunks()).isTrue();
        assertThat(new AttachmentTransferProperties("https://mcp.example.org", false).url()).isEqualTo("https://mcp.example.org");
        assertThat(new AttachmentTransferProperties("HTTPS://mcp.example.org", false).url()).isEqualTo("https://mcp.example.org");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1376")
    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:8765", "http://127.0.0.1:8765", "http://[::1]:8765", "HTTP://LOCALHOST"})
    @DisplayName("an http address is accepted for this machine only")
    void httpOfThisMachine(String url) {
        assertThat(new AttachmentTransferProperties(url, false).url()).isNotNull()
                .satisfies(accepted -> assertThat(URI.create(accepted)).hasScheme("http"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1373")
    @ParameterizedTest
    @ValueSource(strings = {"http://example.test", "http://10.0.0.5:8765", "http://localhost.example.test", "ftp://example.test",
            "mcp.example.org", "https://", "https:///nohost", "https://user:secret@example.test", "https://example.test/mcp",
            "https://example.test?a=b", "https://example.test#fragment", "not a url"})
    @DisplayName("every other address (plain http of another host, user information, a path, a query, a fragment, no scheme) stops the start")
    void everyOtherAddressIsRefused(String url) {
        assertThatThrownBy(() -> new AttachmentTransferProperties(url, false)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ledger.attachments.transfer.url").hasMessageNotContaining("secret");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1375")
    @Test
    @DisplayName("a syntactically invalid URI preserves the underlying IllegalArgumentException cause")
    void malformedUriPreservesCause() {
        assertThatThrownBy(() -> new AttachmentTransferProperties("not a url", false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasCauseInstanceOf(IllegalArgumentException.class);
    }
}
