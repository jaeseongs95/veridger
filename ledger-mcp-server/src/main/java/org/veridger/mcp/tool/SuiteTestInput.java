// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.domain.rule.CodeGroup;

/**
 * One test of a suite on the wire, as its source declares it: its name, the kind its class states, the numbers of the test
 * cases it checks (none for a test without a number), where it is and whether its source turns it off.
 */
public record SuiteTestInput(@JsonProperty("name") @Nullable String name,
        @JsonProperty("case_kind") @CommonCode(group = CodeGroup.TEST_CASE_KIND) @Nullable String caseKind,
        @JsonProperty("case_ids") @Nullable List<@Nullable String> caseIds,
        @JsonProperty("framework") @Nullable String framework, @JsonProperty("path") @Nullable String path,
        @JsonProperty("disabled") @Nullable Boolean disabled) {

    /** The tests as the application takes them; a missing entry stays missing (the operation refuses it with its place). */
    public static @Nullable List<TestSyncCommand.@Nullable TestInput> inputs(
            @Nullable List<@Nullable SuiteTestInput> tests) {
        if (tests == null) {
            return null;
        }
        List<TestSyncCommand.@Nullable TestInput> out = new ArrayList<>(tests.size());
        for (@Nullable SuiteTestInput t : tests) {
            out.add(t == null ? null : new TestSyncCommand.TestInput(t.name(), t.caseKind(), t.caseIds(), t.framework(),
                    t.path(), t.disabled()));
        }
        return Collections.unmodifiableList(out);
    }
}
