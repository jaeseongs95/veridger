// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.error;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** Error tokens of category CONFLICT. */
@RequiredArgsConstructor
public enum ConflictCode implements ErrorCode {
    VERSION_CONFLICT("error.VERSION_CONFLICT"),
    /**
     * A value without a version was changed after the page that was sent showed it; nothing was saved, and the owner looks at the
     * value again and decides again. Arguments: entity type, entity id.
     */
    CHANGED_SINCE_READ("error.CHANGED_SINCE_READ"),
    OPERATION_CONFLICT("error.OPERATION_CONFLICT"),
    DUPLICATE_KEY("error.DUPLICATE_KEY"),
    /**
     * Another request changed the number counter of a project between the statement that takes an explicit number and the read
     * that follows it: the explicit id is neither accepted nor ahead, and the request is to be sent again. Argument: the project code.
     */
    ID_COUNTER_CHANGED("error.ID_COUNTER_CHANGED"),
    /**
     * Concurrent requests moved or modified the target entity while pinning it in canonical lock order; send the request
     * again. Arguments: entity type, entity id.
     */
    CONCURRENT_MODIFICATION("error.CONCURRENT_MODIFICATION"),
    KEY_REPLACEMENT_NOT_CONFIRMED("error.KEY_REPLACEMENT_NOT_CONFIRMED"),
    /** A grant for an author that has no live session key: no write of this author could be accepted. Argument: the author. */
    SESSION_KEY_REQUIRED("error.SESSION_KEY_REQUIRED"),
    /** A chunk that is out of order, or another chunk of the number that was received. */
    ARTIFACT_CHUNK_CONFLICT("error.ARTIFACT_CHUNK_CONFLICT"),
    /** Another request holds the file lock of the upload; nothing waits and nothing is retried. */
    ARTIFACT_BUSY("error.ARTIFACT_BUSY"),
    /** A chunk was appended and not recorded (an unapplied tail), or bytes are missing at the finish; send the missing chunk again. */
    ARTIFACT_INCOMPLETE("error.ARTIFACT_INCOMPLETE"),
    /** The operation key of the author belongs to an upload with another file name, size or SHA-256. Argument: the key. */
    ARTIFACT_OPERATION_CONFLICT("error.ARTIFACT_OPERATION_CONFLICT"),
    /** A size limit, the budget or the number of open uploads is exceeded. Argument: which one. */
    ARTIFACT_LIMIT("error.ARTIFACT_LIMIT"),
    /** The received size or the SHA-256 of the received bytes is not the declared one; the bytes are kept. */
    ARTIFACT_HASH_MISMATCH("error.ARTIFACT_HASH_MISMATCH"),
    /** The SHA-256 of a chunk is not the one sent with it. */
    CHUNK_HASH_MISMATCH("error.CHUNK_HASH_MISMATCH"),
    /** The upload expired (it had no chunk for the whole upload-ttl). */
    ARTIFACT_EXPIRED("error.ARTIFACT_EXPIRED"),
    /**
     * The free space of the attachment disk, less the bytes to write, is below {@code disk-margin-bytes}: the owner has to free the
     * disk (not a product limit, see ARTIFACT_LIMIT). Arguments: the bytes to write, the usable bytes, the margin; the same three are the
     * details {@code requestedBytes}, {@code usableBytes} and {@code marginBytes}.
     */
    ARTIFACT_STORAGE_FULL("error.ARTIFACT_STORAGE_FULL"),
    /**
     * {@code artifact_chunk} is off: the owner of the server has not set {@code ledger.attachments.transfer.mcp-chunks}, so no file
     * bytes are taken through the MCP tool and nothing is stored. The files go with {@code ledger-cli attachments-upload} over HTTP.
     */
    ARTIFACT_MCP_CHUNK_DISABLED("error.ARTIFACT_MCP_CHUNK_DISABLED"),
    /** The consent screen binding does not match an active pending consent; refresh the consent page. */
    OAUTH_CONSENT_CHANGED("error.OAUTH_CONSENT_CHANGED"),
    /** A signing key rotation request is already pending or requested too recently. */
    OAUTH_KEY_ROTATE_LIMIT("error.OAUTH_KEY_ROTATE_LIMIT"),
    /**
     * {@code ledger_rules_ack} sent a revision number or SHA-256 that does not match the project's current head
     * revision. Arguments: project id, current revision, current SHA-256 (or {@code -}).
     */
    RULES_REV_MISMATCH("error.RULES_REV_MISMATCH"),
    /**
     * Publishing, linking, or applying a work rule set globally would exceed the active rule count limit (200 per set)
     * or the effective ruleset canonical byte limit (65,536 bytes). Arguments: limit description.
     */
    RULES_LIMIT("error.RULES_LIMIT"),
    /**
     * Accepting a work-rule proposal would replace the staged draft that its rule already has: the draft and the proposal stay as
     * they are. Argument: the rule id.
     */
    DRAFT_EXISTS("error.DRAFT_EXISTS"),
    /** Creating a session permission preset would exceed the maximum number of presets ({@code 50}). Argument: limit. */
    GRANT_PRESET_LIMIT("error.GRANT_PRESET_LIMIT");

    @Getter
    private final String messageKey;

    @Override
    public ErrorCategory category() {
        return ErrorCategory.CONFLICT;
    }
}
