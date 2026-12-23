// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.DetailService;
import org.veridger.mcp.tool.ReadOutputs;
import tools.jackson.databind.json.JsonMapper;

/**
 * CVL-30: the output of {@code ledger_criterion} (and of the criterion details of {@code ledger_get}) carries the archived 12.x
 * links of the criterion to other versions as {@code archived_version_links}, read-only, and leaves the key out when there is
 * none, so the output of every other criterion is as before.
 */
@VeridgerKind("UNIT")
class CriterionArchivedLinksWireTest {

    private static final Instant AT = Instant.parse("2026-12-07T10:00:00Z");
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static DetailService.CriterionDetail detail(List<DetailService.ArchivedVersionLink> archived) {
        return new DetailService.CriterionDetail("P1-C-1", "p1", "1.0", "v-1", null, "G1", "gate", "UNKNOWN", 1L,
                "claude:a", null, List.of(), List.of(), List.of(), List.of(), archived, AT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6575")
    @Test
    @DisplayName("CVL-30: archived_version_links lists each archived link with version_name, version_id, milestone_id, milestone, source and restored_at, and is left out when the criterion has none")
    void theOutputCarriesTheArchivedLinksOnlyWhenThereAreSome() {
        ReadOutputs.Criterion with = ReadOutputs.criterion(detail(List.of(
                new DetailService.ArchivedVersionLink("2.0", "v-2", "v-2", "2.0.0", "BACKUP", AT),
                new DetailService.ArchivedVersionLink("2.0-rc", null, "v-2", "2.0.0", "HISTORY", AT))));
        ReadOutputs.Criterion without = ReadOutputs.criterion(detail(List.of()));

        assertThat(with.archivedVersionLinks()).containsExactly(
                new ReadOutputs.ArchivedVersionLink("2.0", "v-2", "v-2", "2.0.0", "BACKUP", AT),
                new ReadOutputs.ArchivedVersionLink("2.0-rc", null, "v-2", "2.0.0", "HISTORY", AT));
        String json = MAPPER.writeValueAsString(with);
        assertThat(json).contains("\"archived_version_links\":[{\"version_name\":\"2.0\",\"version_id\":\"v-2\","
                + "\"milestone_id\":\"v-2\",\"milestone\":\"2.0.0\",\"source\":\"BACKUP\",\"restored_at\":");
        assertThat(json).contains("{\"version_name\":\"2.0-rc\",\"version_id\":null,\"milestone_id\":\"v-2\"");
        assertThat(MAPPER.writeValueAsString(without)).doesNotContain("archived_version_links")
                .contains("\"recent_changes\":[]");
    }
}
