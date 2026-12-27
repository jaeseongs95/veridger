// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * Points at a wrong history row with a CORRECT row. {@code attachmentId} is the optional id of an attachment of the
 * author that the CORRECT row points to (checked in the transaction of the write). A correction of a return that asked test cases
 * back takes that request back, for all of them or only for those of {@code cases} ({@link CaseDemands}).
 */
public record CorrectCommand(String operationKey, @Nullable Long historyId, @Nullable String reason,
        @Nullable String attachmentId, @Nullable List<@Nullable String> cases)
        implements WriteCommand {

    /** A correction of the whole entry. */
    public CorrectCommand(String operationKey, @Nullable Long historyId, @Nullable String reason,
            @Nullable String attachmentId) {
        this(operationKey, historyId, reason, attachmentId, null);
    }

    /** A correction without an attachment. */
    public CorrectCommand(String operationKey, @Nullable Long historyId, @Nullable String reason) {
        this(operationKey, historyId, reason, null);
    }

    /**
     * The id of the history row to correct.
     *
     * @throws ValidationException when it is missing
     */
    public long requireHistoryId() {
        if (historyId == null) {
            throw ValidationException.invalid("history_id", ValidationReason.REQUIRED);
        }
        return historyId;
    }
}
