// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Creates (no {@code id}) or changes an architecture decision record: its text while it is proposed, its status, the
 * records it supersedes or the record that superseded it, and its links. A field that is {@code null} is not changed; an
 * empty text clears an optional field.
 *
 * @param status       the status the record ends in; null keeps it (a new record is {@code PROPOSED})
 * @param supersedes   the accepted records of the project that this record supersedes; the record ends {@code ACCEPTED}
 * @param supersededBy the accepted record that supersedes this one; the record ends {@code SUPERSEDED}
 * @param links        the links to add or remove
 */
public record AdrSaveCommand(String operationKey, String id, Long expectedVersion, String projectId, String title,
        String context, String decision, String alternatives, String consequences, String ownerActorId,
        String originRef, String status, List<@Nullable String> supersedes, String supersededBy,
        List<@Nullable LinkInput> links,
        String reason) implements WriteCommand {

    /** The most links one call may add or remove. */
    public static final int MAX_LINKS = 50;

    /** The most records one call may supersede. */
    public static final int MAX_SUPERSEDES = 20;

    /**
     * One link to add, or to remove when {@code remove} is true.
     *
     * @param kind {@code issue}, {@code spec}, {@code task} or {@code milestone}
     * @param id   the id of the record, or the name of the milestone
     */
    public record LinkInput(String kind, String id, Boolean remove) {

        boolean removing() {
            return Boolean.TRUE.equals(remove);
        }
    }

    public AdrSaveCommand {
        // a null element is kept so that the validation names it (REQUIRED or the id format), it is no internal error;
        // List.copyOf would refuse it
        supersedes = supersedes == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(supersedes));
        links = links == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(links));
    }

    public boolean isCreate() {
        return id == null || id.isBlank();
    }
}
