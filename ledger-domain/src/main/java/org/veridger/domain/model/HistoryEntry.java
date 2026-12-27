// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.LifecycleState;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.VisibleText;

/**
 * One row of the append-only history. {@code changes} is the diff of the changed fields, {@code beforeData} the
 * full row as it was just before an EDIT, TRANSITION or UNLINK (absent for every other operation and for imported
 * rows). The record is immutable. The lengths are checked on construction, and when the row is written also the rules between its
 * values and the characters of its texts, which are Jakarta constraints: the table itself has no CHECK, and a stored row that is
 * older than the rule on the characters stays readable.
 */
@Table("history")
public record HistoryEntry(@Id @Nullable Long id, @Column("occurred_at") Instant at, ActorId authorId, String login,
        ActorAssurance actorAssurance, HistoryEntity entity, String entityId, HistoryOp op, @Nullable String fromState,
        @Nullable String toState, JsonDocument changes, @Nullable JsonDocument beforeData, String reason,
        @Nullable String evidenceUri, @Nullable Sha256 evidenceSha256, @Nullable Long correctsId,
        @Nullable OperationKey operationKey, @Nullable String sourceRef, @Nullable String attachmentId,
        @Nullable String ownerKey, @Nullable String projectId) implements SelfConsistent {

    /** The longest {@code entity_id}, in characters (code points): the length of the column {@code history.entity_id}. */
    public static final int MAX_ENTITY_ID_LENGTH = 300;
    /** The longest {@code project_id}, in characters (code points): the length of the column {@code history.project_id}. */
    public static final int MAX_PROJECT_ID_LENGTH = 64;

    private static final Set<HistoryOp> OPS_WITH_BEFORE_DATA = EnumSet.of(HistoryOp.EDIT, HistoryOp.TRANSITION,
            HistoryOp.UNLINK);
    private static final String OPS_WITH_BEFORE_DATA_TEXT = OPS_WITH_BEFORE_DATA.stream().map(HistoryOp::name)
            .collect(Collectors.joining(", "));

    /**
     * A row without an attachment (an imported row and every row written before attachments existed). {@code attachmentId} is the
     * id of a row of {@code attachment}, a plain column without a foreign key: the write that makes the row checks it.
     */
    public HistoryEntry(@Nullable Long id, Instant at, ActorId authorId, String login, ActorAssurance actorAssurance,
            HistoryEntity entity, String entityId, HistoryOp op, @Nullable String fromState, @Nullable String toState,
            @Nullable JsonDocument changes, @Nullable JsonDocument beforeData, String reason,
            @Nullable String evidenceUri, @Nullable Sha256 evidenceSha256, @Nullable Long correctsId,
            @Nullable OperationKey operationKey, @Nullable String sourceRef) {
        this(id, at, authorId, login, actorAssurance, entity, entityId, op, fromState, toState, changes, beforeData,
                reason, evidenceUri, evidenceSha256, correctsId, operationKey, sourceRef, null);
    }

    /**
     * A row that does not store its owner ({@code owner_key} null): a row of an entity itself, and a row whose owner was not certain
     * when the column was filled (a row written before the column existed, or imported from an older ledger). {@code ownerKey} is
     * the id of the entity that a case, link or deliverable row belongs to, stored in a plain column without a foreign key. The
     * write fills it from its command, and the history list reads it to find the project and version of the row.
     */
    public HistoryEntry(@Nullable Long id, Instant at, ActorId authorId, String login, ActorAssurance actorAssurance,
            HistoryEntity entity, String entityId, HistoryOp op, @Nullable String fromState, @Nullable String toState,
            @Nullable JsonDocument changes, @Nullable JsonDocument beforeData, String reason,
            @Nullable String evidenceUri, @Nullable Sha256 evidenceSha256, @Nullable Long correctsId,
            @Nullable OperationKey operationKey, @Nullable String sourceRef, @Nullable String attachmentId) {
        this(id, at, authorId, login, actorAssurance, entity, entityId, op, fromState, toState, changes, beforeData,
                reason, evidenceUri, evidenceSha256, correctsId, operationKey, sourceRef, attachmentId, null, null);
    }

    /** A row without {@code projectId} (existing callers and tests before V30). */
    public HistoryEntry(@Nullable Long id, Instant at, ActorId authorId, String login, ActorAssurance actorAssurance,
            HistoryEntity entity, String entityId, HistoryOp op, @Nullable String fromState, @Nullable String toState,
            @Nullable JsonDocument changes, @Nullable JsonDocument beforeData, String reason,
            @Nullable String evidenceUri, @Nullable Sha256 evidenceSha256, @Nullable Long correctsId,
            @Nullable OperationKey operationKey, @Nullable String sourceRef, @Nullable String attachmentId,
            @Nullable String ownerKey) {
        this(id, at, authorId, login, actorAssurance, entity, entityId, op, fromState, toState, changes, beforeData,
                reason, evidenceUri, evidenceSha256, correctsId, operationKey, sourceRef, attachmentId, ownerKey, null);
    }

    @PersistenceCreator
    public HistoryEntry(@Nullable Long id, Instant at, ActorId authorId, String login, ActorAssurance actorAssurance,
            HistoryEntity entity, @Nullable String entityId, HistoryOp op, @Nullable String fromState,
            @Nullable String toState, @Nullable JsonDocument changes, @Nullable JsonDocument beforeData,
            @Nullable String reason, @Nullable String evidenceUri, @Nullable Sha256 evidenceSha256,
            @Nullable Long correctsId, @Nullable OperationKey operationKey, @Nullable String sourceRef,
            @Nullable String attachmentId, @Nullable String ownerKey, @Nullable String projectId) {
        JsonDocument resolvedChanges = changes == null ? JsonDocument.EMPTY_OBJECT : changes;
        String resolvedEntityId = Objects.requireNonNullElse(entityId, "");
        if (beforeData != null && !OPS_WITH_BEFORE_DATA.contains(op)) {
            throw ValidationException.invalid("before_data", ValidationReason.EXISTS_ONLY_FOR, OPS_WITH_BEFORE_DATA_TEXT);
        }
        requireId(resolvedEntityId, "entity_id", MAX_ENTITY_ID_LENGTH);
        if (ownerKey != null) {
            requireId(ownerKey, "owner_key", MAX_ENTITY_ID_LENGTH);
        }
        if (projectId != null) {
            requireId(projectId, "project_id", MAX_PROJECT_ID_LENGTH);
        }
        if (!VisibleText.hasVisibleGlyph(reason)) {
            throw refused("reason", reason, true, ValidationReason.REQUIRED);
        }
        if (sourceRef == null) {
            Reason.requireStoredLength(reason);
        }
        this.id = id;
        this.at = at;
        this.authorId = authorId;
        this.login = login;
        this.actorAssurance = actorAssurance;
        this.entity = entity;
        this.entityId = resolvedEntityId;
        this.op = op;
        this.fromState = fromState;
        this.toState = toState;
        this.changes = resolvedChanges;
        this.beforeData = beforeData;
        this.reason = reason;
        this.evidenceUri = evidenceUri;
        this.evidenceSha256 = evidenceSha256;
        this.correctsId = correctsId;
        this.operationKey = operationKey;
        this.sourceRef = sourceRef;
        this.attachmentId = attachmentId;
        this.ownerKey = ownerKey;
        this.projectId = projectId;
    }

    @Override
    public List<ValidationIssue> inconsistencies() {
        return new Inconsistencies()
                .when((op == HistoryOp.TRANSITION) == (toState == null), "to_state", ValidationReason.SET_EXACTLY_FOR,
                        "TRANSITION")
                .when((op == HistoryOp.CORRECT) == (correctsId == null), "corrects_id", ValidationReason.SET_EXACTLY_FOR,
                        "CORRECT")
                .when(op.importedOnly() && sourceRef == null, "source_ref", ValidationReason.REQUIRED_FOR_IMPORTED_OPERATIONS)
                .when(sourceRef == null && !(actorAssurance == ActorAssurance.DECLARED && authorId instanceof AuthorId),
                        "actor_assurance", ValidationReason.NATIVE_ENTRY_NEEDS_DECLARED_AUTHOR)
                .when(sourceRef == null && op == HistoryOp.TRANSITION && LifecycleState.isVerification(entity, toState)
                        && !Objects.equals(Channel.REVIEWER.login(), login), "login",
                        ValidationReason.VERIFICATION_NEEDS_REVIEWER_CHANNEL)
                .whenDisallowed(entityId, false, "entity_id")
                .whenDisallowed(ownerKey, false, "owner_key")
                .whenDisallowed(projectId, false, "project_id")
                .whenDisallowed(reason, true, "reason")
                .whenDisallowed(login, false, "login")
                .whenDisallowed(fromState, false, "from_state")
                .whenDisallowed(toState, false, "to_state")
                .whenDisallowed(evidenceUri, false, "evidence_uri")
                .whenDisallowed(sourceRef, false, "source_ref")
                .whenDisallowed(attachmentId, false, "attachment_id")
                .list();
    }

    /** Whether this transition records a review decision or withdraws a previous decision. */
    public boolean involvesVerification() {
        return op == HistoryOp.TRANSITION
                && (LifecycleState.isVerification(entity, toState) || LifecycleState.isVerification(entity, fromState)
                    || (Objects.equals(Channel.REVIEWER.login(), login)
                        && (LifecycleState.isReviewReturn(fromState, toState)
                            || LifecycleState.isReviewReversal(fromState, toState))));
    }

    private static void requireId(String id, String path, int max) {
        if (!VisibleText.hasVisibleGlyph(id) || id.codePointCount(0, id.length()) > max) {
            throw refused(path, id, false, ValidationReason.MUST_BE_CHARS_RANGE, "1", Integer.toString(max));
        }
    }

    /** The failure of a text that cannot be a row: the character it may not hold when there is one, else {@code reason}. */
    private static ValidationException refused(String path, @Nullable String text, boolean multiLine, ValidationReason reason,
            String... reasonArgs) {
        int bad = text == null ? -1 : VisibleText.firstDisallowed(text, multiLine);
        return bad < 0 ? ValidationException.invalid(path, reason, reasonArgs)
                : ValidationException.invalid(path, ValidationReason.CONTAINS_CONTROL_CHAR, VisibleText.codePointName(bad));
    }
}
