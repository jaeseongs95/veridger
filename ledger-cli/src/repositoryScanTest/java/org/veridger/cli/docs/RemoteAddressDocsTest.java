// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.core.io.ClassPathResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * the guides and the messages say, in both languages, that the address of {@code mcp-check} and of the OAuth sign-in
 * is {@code https}, and plain {@code http} for a loopback host only (a token never goes to a remote host in the clear).
 */
@VeridgerKind("UNIT")
class RemoteAddressDocsTest {

    private static Properties load(String name) throws IOException {
        Properties properties = new Properties();
        try (InputStream stream = new ClassPathResource(name).getInputStream()) {
            properties.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
        return properties;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6201")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("the usage text, the refusal text, the sign-in texts and the guides name https and the loopback hosts in both languages")
    void theTextsTellTheAddressRule(Language language) throws IOException {
        String suffix = language == Language.KO ? ".ko.md" : ".md";
        Properties bundle = load(language == Language.KO ? "messages_ko.properties" : "messages.properties");

        assertThat(bundle.getProperty("usage.mcp-check")).contains("https").contains("localhost").contains("127.0.0.0/8")
                .contains("::1");
        assertThat(bundle.getProperty("error.INVALID_OPTION_VALUE")).contains("https").contains("127.0.0.0/8").contains("::1");
        assertThat(bundle.getProperty("error.MCP_OAUTH_METADATA_FAILED")).contains("https").contains("256 KiB");
        assertThat(bundle.getProperty("mcp.oauth.ignored")).isNotBlank().doesNotContain("{0}");

        String administration = Repository.read("docs/administration" + suffix);
        assertThat(administration.lines().filter(line -> line.startsWith("| `mcp-check` |")).toList()).hasSize(1)
                .allSatisfy(row -> assertThat(row).contains("`https`").contains("`http`").contains("`127.0.0.0/8`")
                        .contains("`::1`"));

        String mcp = Repository.read("docs/mcp" + suffix);
        assertThat(mcp).contains("`https`").contains("`127.0.0.0/8`").contains("`MCP_OAUTH_METADATA_FAILED`")
                .contains("256 KiB").contains("`405`").contains("`400`").contains("`state`");
    }
}
