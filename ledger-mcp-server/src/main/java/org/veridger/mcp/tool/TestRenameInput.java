// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.TestSyncCommand;

/** A rename on the wire: the case that had the key {@code from} now has the key {@code to}. */
public record TestRenameInput(@JsonProperty("from") String from, @JsonProperty("to") String to) {

    public static @Nullable List<TestSyncCommand.@Nullable RenameInput> inputs(
            @Nullable List<@Nullable TestRenameInput> renames) {
        if (renames == null) {
            return null;
        }
        List<TestSyncCommand.@Nullable RenameInput> out = new ArrayList<>(renames.size());
        for (@Nullable TestRenameInput r : renames) {
            out.add(r == null ? null : new TestSyncCommand.RenameInput(r.from(), r.to()));
        }
        return Collections.unmodifiableList(out);
    }
}
