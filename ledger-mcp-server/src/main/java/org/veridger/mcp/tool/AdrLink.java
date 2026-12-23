// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.domain.rule.HistoryEntity;

/**
 * One link of {@code ledger_adr_save} on the wire: {@code kind} is {@code issue}, {@code spec}, {@code task} or
 * {@code milestone}, {@code id} is the record id or (for {@code milestone}) the {@code milestone_id} or milestone name,
 * and {@code remove} removes the link.
 */
public record AdrLink(
        @JsonProperty("kind") @Choice(from = HistoryEntity.class, only = {"ISSUE", "SPEC", "TASK", "MILESTONE"})
        String kind,
        @JsonProperty("id") String id,
        @JsonProperty("remove") Boolean remove) {

    /** The link as the application takes it; a missing entry stays missing (and is refused there). */
    public AdrSaveCommand.LinkInput toInput() {
        return new AdrSaveCommand.LinkInput(kind, id, remove);
    }

    /** The links as the application takes them; no list stays no list (nothing to change). */
    public static @Nullable List<AdrSaveCommand.LinkInput> inputs(@Nullable List<AdrLink> links) {
        // the schema of the tool refuses a null entry before the call reaches here
        return links == null ? null : links.stream().map(AdrLink::toInput).toList();
    }
}
