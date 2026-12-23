// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.WriteStatus;
import org.veridger.mcp.tool.WorkRuleOutputs;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Deserialized {@code data} payload of {@code ledger_batch}.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record BatchResults(@JsonProperty("status") WriteStatus status, @JsonProperty("count") int count,
        @JsonProperty("author") String author, @JsonProperty("login") String login,
        @JsonProperty("results") List<Entry> results,
        @JsonProperty("rules_notice") @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice) {

    public BatchResults(WriteStatus status, int count, String author, String login,
            @Nullable List<Entry> results, @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice) {
        this.status = status;
        this.count = count;
        this.author = author;
        this.login = login;
        this.results = results == null ? List.of() : List.copyOf(results);
        this.rulesNotice = rulesNotice == null ? null : List.copyOf(rulesNotice);
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Entry(@Nullable WriteStatus status, @Nullable String entity, @Nullable String id,
            @Nullable Long version, @Nullable Long historyId, @Nullable String author, @Nullable String login,
            @Nullable String from, @Nullable String to, @Nullable String targetEntity, @Nullable String targetId,
            @Nullable Long deliverableId, @Nullable String targetState, @Nullable String ownerActorId,
            @Nullable Long transitionHistoryId, @Nullable Long caseId, @Nullable String issue,
            @Nullable Boolean removed, @Nullable Long corrects) {
    }
}
