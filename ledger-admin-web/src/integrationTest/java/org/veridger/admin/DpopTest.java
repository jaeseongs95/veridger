// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.application.admin.GrantService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * ADM-057 (security audit U3): a {@code DPoP} header, or the {@code DPoP} authorization scheme, never turns the token of
 * an MCP agent into the owner. The admin knows the bearer scheme only; a DPoP proof here is text without a meaning.
 */
@VeridgerKind("INT")
@AdminTest
class DpopTest {

    private static final String PROOF = "eyJ0eXAiOiJkcG9wK2p3dCIsImFsZyI6IkVTMjU2In0.eyJqdGkiOiJ4In0.c2ln";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private GrantService grants;

    @Autowired
    private Seeds seeds;

    private ResultActions get(Browser browser, String authorization) throws Exception {
        return browser.perform(browser.get("/api/session").accept(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, authorization).header("DPoP", PROOF));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7622")
    @Test
    @DisplayName("ADM-057: the agent token with a DPoP header is still AGENT_TOKEN_FORBIDDEN")
    void adm057_agentBearerWithAProof() throws Exception {
        get(new Browser(mvc), "Bearer " + AdminTestSettings.AGENT_TOKEN).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AGENT_TOKEN_FORBIDDEN"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7623")
    @Test
    @DisplayName("ADM-057: the DPoP authorization scheme is not accepted at all, for the agent token and for the admin token")
    void adm057_dpopSchemeIsNotAccepted() throws Exception {
        get(new Browser(mvc), "DPoP " + AdminTestSettings.AGENT_TOKEN).andExpect(status().isUnauthorized());
        get(new Browser(mvc), "DPoP " + AdminTestSettings.TOKEN).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7624")
    @Test
    @DisplayName("ADM-057: an agent cannot issue a grant: by bearer, also with a DPoP header, it is 401; in the DPoP scheme "
            + "the request is no bearer request and the CSRF check refuses it with 403")
    void adm057_noGrantByAnAgentToken() throws Exception {
        Seeds.Seeded project = seeds.project();
        int before = grants.liveAll().size();

        for (String authorization : new String[] {"Bearer " + AdminTestSettings.AGENT_TOKEN,
            "DPoP " + AdminTestSettings.AGENT_TOKEN}) {
            Browser agent = new Browser(mvc);
            agent.perform(agent.form("/grants/author", Form.of("author", "claude:dpop-agent", "project",
                    project.project(), "scopes", "issue_create"), null).accept(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.AUTHORIZATION, authorization).header("DPoP", PROOF))
                    .andExpect(status().is(authorization.startsWith("Bearer") ? 401 : 403));
        }

        assertThat(grants.liveAll()).hasSize(before);
    }
}
