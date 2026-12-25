// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.system.purpose.Ledger;
import org.veridger.system.purpose.Session;
import org.veridger.system.purpose.SharedInstallation;
import tools.jackson.databind.JsonNode;

/** An agent that works through the resident program of its computer: it finds the same server as one that reaches it directly. */
@VeridgerKind("E2E")
@ExtendWith(SharedInstallation.class)
class AgentAddressSystemTest {

    private static final String PROJECT = "agentaddress";

    private final InstalledProduct product;

    AgentAddressSystemTest(InstalledProduct product) {
        this.product = product;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0119")
    @Test
    @DisplayName("an agent with the address and the header of connect sees the tools that the server itself gives, and its signed write is recorded with the session as the author")
    void anAgentWorksThroughTheResidentProgram() throws Exception {
        Session session;
        try (Ledger ledger = Ledger.of(product)) {
            ledger.project(PROJECT, Map.of());
            session = ledger.session(PROJECT, List.of("read", "issue_create"));
        }
        try (McpConnection agent = product.connectThroughTheHook();
                McpConnection direct = McpConnection.open(product.mcpAddress(), product.agentToken())) {
            assertThat(agent.client().listTools().tools()).isNotEmpty().isEqualTo(direct.client().listTools().tools());

            JsonNode written = agent.data("ledger_issue_save", product.signed(session.vendor(), session.id(), "ledger_issue_save",
                    Map.of("operationKey", UUID.randomUUID().toString(), "project_id", PROJECT, "title", "Written through the program",
                            "category", "ARC", "severity", "P2", "symptom", "The agent has no token of the server",
                            "root_cause", "", "reason", "This step shows who wrote the issue")));

            assertThat(written.path("author").asString()).isEqualTo(session.vendor() + ":" + session.id());
            JsonNode read = direct.data("ledger_issue", product.signed(session.vendor(), session.id(), "ledger_issue",
                    Map.of("id", written.path("id").asString())));
            assertThat(read.path("title").asString()).isEqualTo("Written through the program");
        }
    }
}
