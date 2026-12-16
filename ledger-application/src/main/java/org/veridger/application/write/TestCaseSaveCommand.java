// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Creates (no {@code id}) or updates a single test case in a project's catalog via {@code ledger_test_case_save} or
 * {@code ledger_batch(op="test_case_save")}. On edit, {@code null} leaves a field unchanged and an empty string clears
 * an optional field; {@code kind} is immutable after creation and {@code title}/{@code purpose} cannot be cleared.
 */
public record TestCaseSaveCommand(String operationKey, String projectId, String id, Long expectedVersion, String kind,
        String title, String purpose, String preconditions, String steps, String expectedResult, String priority,
        String testRef, String framework, String sourcePath, List<String> tags, String state,
        List<String> milestoneIds, List<String> milestones, String reason) implements WriteCommand {

    public static final int MAX_MILESTONES = 50;

    public TestCaseSaveCommand {
        tags = tags == null ? null : Collections.unmodifiableList(new ArrayList<>(tags));
        milestoneIds = milestoneIds == null ? null : Collections.unmodifiableList(new ArrayList<>(milestoneIds));
        milestones = milestones == null ? null : Collections.unmodifiableList(new ArrayList<>(milestones));
    }

    public boolean isCreate() {
        return id == null || id.isBlank();
    }
}
