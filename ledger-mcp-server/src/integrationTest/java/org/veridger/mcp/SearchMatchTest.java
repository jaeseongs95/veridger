// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.SchemaView;
import org.veridger.mcp.support.Seed;
import org.veridger.mcp.support.SharedSeed;
import org.veridger.mcp.tool.ReadOutputs;

/**
 * MCC-PRN-04 (plan 2.8): the keyword {@code match} of {@code ledger_search} offers the values ANY and ALL (the enum of the
 * input schema), ANY finds an item that has one of the keywords and ALL one that has all of them, and any other value is refused
 * as an unknown value (VALIDATION_FAILED on {@code match} with the allowed values). The re-registration of the catalogue when
 * the revision of the codes moves is {@code CatalogChangeTest}.
 */
@VeridgerKind("INT")
@McpServerTest
class SearchMatchTest {

    private static List<String> found(McpSession session, Args search) {
        return session.readItems(session.call("ledger_search", search), ReadOutputs.Hit.class).items().stream()
                .map(ReadOutputs.Hit::id).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0567")
    @Test
    @DisplayName("MCC-PRN-04: the schema of ledger_search offers the match values ANY and ALL")
    void mccPrn04_theSchemaOffersAnyAndAll(McpSession session) {
        SchemaView input = SchemaView.of(session.mapper(), session.tool("ledger_search").inputSchema());

        assertThat(input.properties()).containsKey("match");
        assertThat(input.properties().get("match").allowed()).containsExactlyInAnyOrder("ANY", "ALL");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9665")
    @Test
    @DisplayName("MCC-PRN-04: match ANY (also the default) finds an item with one of the keywords, ALL only an item with all of them")
    void mccPrn04_anyAndAllMatchDifferently(McpSession session, SharedSeed shared) {
        Seed seed = shared.data();
        Args both = Args.of().with("project", seed.project()).with("keywords", List.of("open", "issue"));

        List<String> any = found(session, both.with("match", "ANY"));
        List<String> all = found(session, both.with("match", "ALL"));
        List<String> byDefault = found(session, both);

        assertThat(any).contains(seed.issue(), seed.resolved(), seed.verified());
        assertThat(all).containsExactly(seed.issue());
        assertThat(byDefault).containsExactlyInAnyOrderElementsOf(any);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9666")
    @Test
    @DisplayName("MCC-PRN-04: any other match value is refused as VALIDATION_FAILED on match, naming ANY and ALL, and finds nothing")
    void mccPrn04_anotherValueIsRefused(McpSession session, SharedSeed shared) {
        Seed seed = shared.data();

        for (String value : List.of("NONE", "SOME", "BOTH")) {
            ToolError error = session.failed("ledger_search",
                    Args.of().with("project", seed.project()).with("keywords", List.of("open")).with("match", value));

            assertThat(error.code()).as("match %s", value).isEqualTo("VALIDATION_FAILED");
            assertThat(error.issues()).as("match %s", value).anySatisfy(issue -> {
                assertThat(issue.path()).isEqualTo("match");
                assertThat(issue.allowed()).containsExactlyInAnyOrder("ANY", "ALL");
            });
        }
    }
}
