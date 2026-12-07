// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.ArrayList;
import java.util.List;
import org.veridger.application.write.AdrSaveCommand;

/**
 * One link of {@code ledger_adr_save} on the wire: {@code kind} is {@code issue}, {@code spec}, {@code task} or
 * {@code milestone}, {@code id} the id of the record or the name of the milestone, and {@code remove} removes the link.
 */
public record AdrLink(@JsonProperty("kind") String kind, @JsonProperty("id") String id,
        @JsonProperty("remove") Boolean remove) {

    /** The link as the application takes it; a missing entry stays missing (and is refused there). */
    public AdrSaveCommand.LinkInput toInput() {
        return new AdrSaveCommand.LinkInput(kind, id, remove);
    }

    /** The links as the application takes them; no list stays no list (nothing to change), a null entry stays null. */
    public static List<AdrSaveCommand.LinkInput> inputs(List<AdrLink> links) {
        if (links == null) {
            return null;
        }
        // a null entry stays null, so that the validation names it (REQUIRED at links)
        List<AdrSaveCommand.LinkInput> inputs = new ArrayList<>();
        for (AdrLink link : links) {
            inputs.add(link == null ? null : link.toInput());
        }
        return inputs;
    }
}
