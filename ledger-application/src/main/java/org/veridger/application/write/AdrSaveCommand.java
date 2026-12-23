// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.VisibleText;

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
public record AdrSaveCommand(String operationKey, @Nullable String id, @Nullable Long expectedVersion,
        @Nullable String projectId, @Nullable String title, @Nullable String context, @Nullable String decision,
        @Nullable String alternatives, @Nullable String consequences, @Nullable String ownerActorId,
        @Nullable String originRef, @Nullable String status, List<@Nullable String> supersedes,
        @Nullable String supersededBy, List<@Nullable LinkInput> links,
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
    public record LinkInput(@Nullable String kind, @Nullable String id, @Nullable Boolean remove) {

        boolean removing() {
            return Boolean.TRUE.equals(remove);
        }
    }

    public AdrSaveCommand(String operationKey, @Nullable String id, @Nullable Long expectedVersion,
            @Nullable String projectId, @Nullable String title, @Nullable String context, @Nullable String decision,
            @Nullable String alternatives, @Nullable String consequences, @Nullable String ownerActorId,
            @Nullable String originRef, @Nullable String status, @Nullable List<@Nullable String> supersedes,
            @Nullable String supersededBy, @Nullable List<@Nullable LinkInput> links, String reason) {
        // a null element is kept so that the validation names it (REQUIRED or the id format), it is no internal error;
        // List.copyOf would refuse it
        this.operationKey = operationKey;
        this.id = id;
        this.expectedVersion = expectedVersion;
        this.projectId = projectId;
        this.title = title;
        this.context = context;
        this.decision = decision;
        this.alternatives = alternatives;
        this.consequences = consequences;
        this.ownerActorId = ownerActorId;
        this.originRef = originRef;
        this.status = status;
        this.supersedes = supersedes == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(supersedes));
        this.supersededBy = supersededBy;
        this.links = links == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(links));
        this.reason = reason;
    }

    public boolean isCreate() {
        return VisibleText.isBlank("id", id);
    }
}
