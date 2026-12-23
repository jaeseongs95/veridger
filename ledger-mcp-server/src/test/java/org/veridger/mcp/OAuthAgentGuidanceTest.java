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
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** What an agent reads about {@code _hostAttestation} matches both ways of connecting: the client hook and OAuth. */
@VeridgerKind("UNIT")
class OAuthAgentGuidanceTest {

    private static ResourceBundle bundle(String name) throws IOException {
        try (InputStream stream = OAuthAgentGuidanceTest.class.getResourceAsStream("/messages/" + name)) {
            return new PropertyResourceBundle(Objects.requireNonNull(stream));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6583")
    @Test
    @DisplayName("ODX-06: the server instructions and the description of _hostAttestation (English and Korean) say that a hook "
            + "client gets it from the hook and an OAuth client leaves it out, and that the writes of an OAuth client act as "
            + "the oauth: author of its access token within its grants")
    void odx06_attestationGuidanceCoversOAuthClients() throws IOException {
        String english = bundle("mcp.properties").getString("param.host_attestation");
        String korean = bundle("mcp_ko.properties").getString("param.host_attestation");
        assertThat(english).contains("Set by the hook").contains("never manually").contains("OAuth clients omit it")
                .contains("artifact_download_chunk");
        assertThat(korean).contains("훅이 자동으로 넣으며").contains("직접 쓰지 않는다").contains("OAuth 클라이언트는 생략")
                .contains("artifact_download_chunk");

        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        String instructions = Objects.requireNonNull(yaml.getObject())
                .getProperty("spring.ai.mcp.server.instructions");
        assertThat(instructions).contains("_hostAttestation (auto-filled by a client hook of the server's major version; never set manually; OAuth clients "
                + "omit it, their calls act as the oauth: author of the access token within its grants)");
    }
}
