// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;

/**
 * The OAuth part of the management API on an installation whose OAuth surface is off, which is the default
 * ({@link OAuthSurfaceOffTest}): it answers as the console and the commands do. With the surface on: {@link OAuthApiTest}.
 */
@VeridgerKind("INT")
@AdminTest
class OAuthApiWhileOffTest {

    @Autowired
    private MockMvc mvc;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10213")
    @Test
    @DisplayName("with ledger.admin.oauth.enabled unset the API registers, lists and revokes a client, lists the connections and reads the settings, as the console and the commands do")
    void theApiAnswersWhileOAuthIsOff() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/oauth");

        String clientId = JsonPath.read(owner.perform(owner.json("/api/oauth-clients", csrf, """
                {"clientName": "Beforehand %s", "redirectUris": ["http://127.0.0.1:41000/cb"]}
                """.formatted(UUID.randomUUID()))).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), "$.client.clientId");
        assertThat(read(owner, "/api/oauth-clients?limit=100")).contains(clientId);
        owner.perform(owner.json("/api/oauth-clients/" + clientId + "/revoke", csrf, null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.revokedGrants").value(0));
        assertThat(read(owner, "/api/oauth-clients?limit=100")).doesNotContain(clientId);
        assertThat(read(owner, "/api/oauth-grants")).contains("\"grants\"");
        assertThat(read(owner, "/api/oauth-settings")).contains("\"opState\"", "\"shown\"");
    }

    private static String read(Browser owner, String uri) throws Exception {
        return owner.perform(owner.get(uri).accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }
}
