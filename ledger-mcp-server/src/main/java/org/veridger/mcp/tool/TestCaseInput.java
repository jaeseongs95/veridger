// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.veridger.application.write.TestSyncCommand;

/**
 * One case of a manifest on the wire: its stable key, the framework, a name for people, the source path, tags, and whether its
 * source turns it off.
 */
public record TestCaseInput(@JsonProperty("key") String key, @JsonProperty("framework") String framework,
        @JsonProperty("name") String name, @JsonProperty("path") String path, @JsonProperty("tags") List<String> tags,
        @JsonProperty("disabled") Boolean disabled) {

    /** The cases as the application takes them; a missing entry stays missing (the operation refuses it with its place). */
    public static List<TestSyncCommand.CaseInput> inputs(List<TestCaseInput> cases) {
        return cases == null ? null : cases.stream()
                .map(c -> c == null ? null : new TestSyncCommand.CaseInput(c.key(), c.framework(), c.name(), c.path(),
                        c.tags(), c.disabled()))
                .toList();
    }
}
