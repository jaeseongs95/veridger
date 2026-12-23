// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * Create (expected version absent or 0) or edit (expected version of the row) an issue, specification, task, or
 * milestone criterion. A new issue, specification or task can be linked to a milestone named by its name
 * ({@code milestone}), its id ({@code milestoneId}) or both (which must then name the same milestone).
 */
public record SaveCommand(String operationKey, String entity, @Nullable String id, @Nullable Long expectedVersion,
        @Nullable FieldsInput fields, @Nullable String reason, @Nullable String milestone, @Nullable String milestoneId)
        implements WriteCommand {

    public SaveCommand(String operationKey, String entity, @Nullable String id, @Nullable Long expectedVersion,
            @Nullable FieldsInput fields, @Nullable String reason) {
        this(operationKey, entity, id, expectedVersion, fields, reason, null, null);
    }

    public SaveCommand(String operationKey, String entity, @Nullable String id, @Nullable Long expectedVersion,
            @Nullable FieldsInput fields, @Nullable String reason, @Nullable String milestone) {
        this(operationKey, entity, id, expectedVersion, fields, reason, milestone, null);
    }

    public boolean isCreate() {
        if (expectedVersion != null && expectedVersion < 0) {
            throw ValidationException.invalid("expected_version", ValidationReason.MUST_NOT_BE_NEGATIVE);
        }
        return expectedVersion == null || expectedVersion == 0;
    }

    public String requireId() {
        if (id == null || id.isBlank()) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED_TO_EDIT);
        }
        return id;
    }

    @Nullable String mentionedProject() {
        return fields == null ? null : fields.projectId().orNull();
    }
}
