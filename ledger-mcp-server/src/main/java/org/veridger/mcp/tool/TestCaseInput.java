// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.TestCasePriority;

/**
 * One automated test case of a v2 manifest on the wire: its kind, stable runner reference, title, purpose, optional QA
 * specification fields, framework, source path, tags, and whether its source turns it off.
 */
public record TestCaseInput(
        @JsonProperty("kind") @CommonCode(group = CodeGroup.TEST_CASE_KIND) String kind,
        @JsonProperty("test_ref") String testRef,
        @JsonProperty("title") String title,
        @JsonProperty("purpose") String purpose,
        @JsonProperty("preconditions") String preconditions,
        @JsonProperty("steps") String steps,
        @JsonProperty("expected_result") String expectedResult,
        @JsonProperty("priority") @Choice(fixed = "", from = TestCasePriority.class) String priority,
        @JsonProperty("framework") String framework,
        @JsonProperty("path") String path,
        @JsonProperty("tags") List<String> tags,
        @JsonProperty("disabled") Boolean disabled) {

    /** The cases as the application takes them; a missing entry stays missing (the operation refuses it with its place). */
    public static @Nullable List<TestSyncCommand.@Nullable CaseInput> inputs(
            @Nullable List<@Nullable TestCaseInput> cases) {
        if (cases == null) {
            return null;
        }
        List<TestSyncCommand.@Nullable CaseInput> out = new ArrayList<>(cases.size());
        for (@Nullable TestCaseInput c : cases) {
            out.add(c == null ? null : new TestSyncCommand.CaseInput(c.kind(), c.testRef(), c.title(),
                    c.purpose(), c.preconditions(), c.steps(), c.expectedResult(), c.priority(), c.framework(),
                    c.path(), c.tags(), c.disabled()));
        }
        return Collections.unmodifiableList(out);
    }
}
