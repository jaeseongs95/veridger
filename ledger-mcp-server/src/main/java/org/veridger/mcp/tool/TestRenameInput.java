// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.veridger.application.write.TestSyncCommand;

/** A rename on the wire: the case that had the key {@code from} now has the key {@code to}. */
public record TestRenameInput(@JsonProperty("from") String from, @JsonProperty("to") String to) {

    public static List<TestSyncCommand.RenameInput> inputs(List<TestRenameInput> renames) {
        return renames == null ? null : renames.stream()
                .map(r -> r == null ? null : new TestSyncCommand.RenameInput(r.from(), r.to())).toList();
    }
}
