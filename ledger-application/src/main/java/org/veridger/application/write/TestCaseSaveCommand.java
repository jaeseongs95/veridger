// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.VisibleText;

/**
 * Creates (no {@code id}) or updates a single test case in a project's catalog via {@code ledger_test_case_save} or
 * {@code ledger_batch(op="test_case_save")}. On edit, {@code null} leaves a field unchanged and an empty string clears
 * an optional field; {@code kind} is immutable after creation and {@code title}/{@code purpose} cannot be cleared. A new case
 * can be linked to milestones and to the specifications it checks; later links are made one by one. The test that checks the
 * case is not written here: it carries the number of the case, and the sync of its suite links it.
 */
public record TestCaseSaveCommand(String operationKey, @Nullable String projectId, @Nullable String id,
        @Nullable Long expectedVersion, @Nullable String kind, @Nullable String title, @Nullable String summary,
        @Nullable String purpose, @Nullable String preconditions, @Nullable String inputs, @Nullable String steps, @Nullable String expectedResult,
        @Nullable String postconditions, @Nullable String environment, @Nullable String priority,
        @Nullable List<@Nullable String> tags, @Nullable String state,
        @Nullable List<@Nullable String> milestoneIds, @Nullable List<@Nullable String> milestones,
        @Nullable List<@Nullable String> specIds, @Nullable String reason)
        implements WriteCommand {

    public static final int MAX_MILESTONES = 50;

    public TestCaseSaveCommand {
        // the lists come from the wire as sent: a null element reaches the validation, which List.copyOf would refuse
        tags = tags == null ? null : Collections.unmodifiableList(new ArrayList<>(tags));
        milestoneIds = milestoneIds == null ? null : Collections.unmodifiableList(new ArrayList<>(milestoneIds));
        milestones = milestones == null ? null : Collections.unmodifiableList(new ArrayList<>(milestones));
        specIds = specIds == null ? null : Collections.unmodifiableList(new ArrayList<>(specIds));
    }

    /**
     * The id in the digest of a call: a blank one is none, as for the save itself. An id with a character it may not hold stays
     * as it is, and the save refuses it.
     */
    static @Nullable String digestId(@Nullable String id) {
        String given = VisibleText.token(id);
        return given.isEmpty() ? null : given;
    }

    /** The version in the digest of a call: 0 is how a caller may say that it creates a case, the same call as one without a version. */
    static @Nullable String digestVersion(@Nullable String id, @Nullable Long expectedVersion) {
        return expectedVersion == null || digestId(id) == null && Objects.equals(expectedVersion, 0L) ? null
                : expectedVersion.toString();
    }
}
