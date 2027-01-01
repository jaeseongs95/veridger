// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.VisibleText;

/**
 * Create (expected version absent or 0) or edit (expected version of the row) an issue, specification, or
 * task. A new issue, specification or task can be linked to a milestone named by its name
 * ({@code milestone}), its id ({@code milestoneId}) or both (which must then name the same milestone).
 */
public record SaveCommand(@Nullable String operationKey, String entity, @Nullable String id,
        @Nullable Long expectedVersion,
        @Nullable FieldsInput fields, @Nullable String reason, @Nullable String milestone, @Nullable String milestoneId)
        implements WriteCommand {

    public static SaveCommand of(@Nullable String operationKey, String entity, @Nullable String id,
            @Nullable Long expectedVersion,
            @Nullable FieldsInput fields, @Nullable String reason) {
        return new SaveCommand(operationKey, entity, id, expectedVersion, fields, reason, null, null);
    }

    public static SaveCommand of(@Nullable String operationKey, String entity, @Nullable String id,
            @Nullable Long expectedVersion,
            @Nullable FieldsInput fields, @Nullable String reason, @Nullable String milestone) {
        return new SaveCommand(operationKey, entity, id, expectedVersion, fields, reason, milestone, null);
    }

    public boolean isCreate() {
        if (expectedVersion != null && expectedVersion < 0) {
            throw ValidationException.invalid("expected_version", ValidationReason.MUST_NOT_BE_NEGATIVE);
        }
        return expectedVersion == null || expectedVersion == 0;
    }

    /** The id that the caller names, or {@code null} when it is absent or blank. */
    @Nullable String explicitId() {
        return VisibleText.isBlank("id", id) ? null : id;
    }

    public String requireId() {
        String explicit = explicitId();
        if (explicit == null) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED_TO_EDIT);
        }
        return explicit;
    }

    @Nullable String mentionedProject() {
        return fields == null ? null : fields.projectId().orNull();
    }
}
