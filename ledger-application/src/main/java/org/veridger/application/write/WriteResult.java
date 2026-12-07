// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Result of a write operation, persisted in {@code request_receipt} and replayed idempotently.
 */
public sealed interface WriteResult {

    record SaveResult(WriteStatus status, String entity, String id, long version, long historyId, String author,
            String login) implements WriteResult {
    }

    record TransitionResult(WriteStatus status, String entity, String id, String from, String to, long version,
            long historyId, String author, String login,
            @JsonInclude(JsonInclude.Include.NON_NULL) Boolean reviewReturn,
            @JsonInclude(JsonInclude.Include.NON_NULL) Boolean reviewReversal) implements WriteResult {

        /** A result of an ordinary transition or of a return (no reversal). */
        public TransitionResult(WriteStatus status, String entity, String id, String from, String to, long version,
                long historyId, String author, String login, Boolean reviewReturn) {
            this(status, entity, id, from, to, version, historyId, author, login, reviewReturn, null);
        }
    }

    record RecordDeliverableResult(WriteStatus status, String targetEntity, String targetId, long deliverableId,
            String targetState, String ownerActorId, long version, long historyId, Long transitionHistoryId,
            String author, String login) implements WriteResult {
    }

    record RecordCaseResult(WriteStatus status, String entity, String id, long caseId, String issue,
            long historyId, String author, String login) implements WriteResult {
    }

    record LinkResult(WriteStatus status, String entity, String id, boolean removed, long historyId,
            String author, String login) implements WriteResult {
    }

    record CorrectResult(WriteStatus status, long corrects, long historyId, String author, String login)
            implements WriteResult {
    }

    /**
     * The answer of a milestone operation; {@code sortOrder} is the place of the milestone in its project after the operation
     * (absent in an answer stored before 15.0.0 and replayed).
     */
    record MilestoneResult(String projectId, String milestoneId, String name, boolean created, Long sortOrder,
            int linked, int unlinked, String author, String reason) implements WriteResult {
    }
}
