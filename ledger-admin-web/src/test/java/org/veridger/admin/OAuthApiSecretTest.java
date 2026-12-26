// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.api.OAuthClientsApiController.ClientView;
import org.veridger.admin.api.OAuthClientsApiController.CreatedClient;
import org.veridger.domain.rule.OAuthRegistrationKind;

/** The web framework writes the answer of a handler to its debug log as text. */
@VeridgerKind("UNIT")
class OAuthApiSecretTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7919")
    @Test
    @DisplayName("the text of the answer to a registered client, which the debug log of the web framework writes, names the client and not its secret")
    void theTextOfTheAnswerHidesTheSecret() {
        ClientView client = new ClientView("oc_1", "Studio", List.of("https://client.example.test/cb"),
                OAuthRegistrationKind.MANUAL, "client_secret_basic", Instant.EPOCH, "token:owner");

        assertThat(new CreatedClient(client, "ocs_the-secret")).asString().contains("oc_1").doesNotContain("the-secret");
    }
}
