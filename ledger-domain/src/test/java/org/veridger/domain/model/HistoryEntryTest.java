// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.util.List;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.DomainFixtures;
import org.veridger.domain.Expect;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ImportedActorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;

/** DOM-024: a row of the history. */
@VeridgerKind("UNIT")
class HistoryEntryTest {

    private static final OperationKey REQUEST = new OperationKey(UUID.randomUUID().toString());

    private static HistoryEntry entry(HistoryOp op, @Nullable String to, @Nullable Long corrects,
            @Nullable JsonDocument before, String login, ActorId author, ActorAssurance assurance,
            @Nullable String sourceRef) {
        return new HistoryEntry(null, DomainFixtures.NOW, author, login, assurance, HistoryEntity.ISSUE,
                "E2E-I-0001", op, to == null ? null : "OPEN", to, null, before, REASON, null, null, corrects, REQUEST,
                sourceRef, null);
    }

    private static HistoryEntry author(HistoryOp op, @Nullable String to, @Nullable Long corrects,
            @Nullable JsonDocument before) {
        return entry(op, to, corrects, before, Channel.AUTHOR.login(), AuthorId.of("claude:me"),
                ActorAssurance.DECLARED, null);
    }

    private static HistoryEntry deliverableEntry(String entityId) {
        return new HistoryEntry(null, DomainFixtures.NOW, AuthorId.of("claude:me"), Channel.AUTHOR.login(),
                ActorAssurance.DECLARED, HistoryEntity.DELIVERABLE, entityId, HistoryOp.CREATE, null, null, null, null,
                REASON, null, null, null, REQUEST, null, null);
    }

    private static HistoryEntry ownedEntry(@Nullable String ownerKey) {
        return new HistoryEntry(null, DomainFixtures.NOW, AuthorId.of("claude:me"), Channel.AUTHOR.login(),
                ActorAssurance.DECLARED, HistoryEntity.SPEC_TASK, "S1|T1", HistoryOp.LINK, null, null, null, null,
                REASON, null, null, null, REQUEST, null, null, ownerKey);
    }

    private static HistoryEntry projectEntry(@Nullable String projectId) {
        return new HistoryEntry(null, DomainFixtures.NOW, AuthorId.of("claude:me"), Channel.AUTHOR.login(),
                ActorAssurance.DECLARED, HistoryEntity.ISSUE, "E2E-I-0001", HistoryOp.CREATE, null, null, null, null,
                REASON, null, null, null, REQUEST, null, null, null, projectId);
    }

    private static final String REASON = "a reason of enough length";

    @DisplayName("DOM-024: history entry invariants")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2252")
    void dom024_historyEntryInvariants() {
        JsonDocument before = JsonDocument.of("{\"version\":1}");
        author(HistoryOp.TRANSITION, "RESOLVED", null, before);
        Expect.assertNotStorable(author(HistoryOp.TRANSITION, null, null, before), "to_state", ValidationReason.SET_EXACTLY_FOR);
        Expect.assertNotStorable(author(HistoryOp.EDIT, "RESOLVED", null, before), "to_state", ValidationReason.SET_EXACTLY_FOR);
        author(HistoryOp.CORRECT, null, 7L, null);
        Expect.assertNotStorable(author(HistoryOp.CORRECT, null, null, null), "corrects_id", ValidationReason.SET_EXACTLY_FOR);
        Expect.assertNotStorable(author(HistoryOp.EDIT, null, 7L, before), "corrects_id", ValidationReason.SET_EXACTLY_FOR);
        for (HistoryOp op : new HistoryOp[] {HistoryOp.EDIT, HistoryOp.UNLINK}) {
            author(op, null, null, before);
        }
        for (HistoryOp op : new HistoryOp[] {HistoryOp.CREATE, HistoryOp.LINK}) {
            assertThatThrownBy(() -> author(op, null, null, before))
                    .satisfies(refusal("before_data", ValidationReason.EXISTS_ONLY_FOR, "EDIT, TRANSITION, UNLINK"));
            author(op, null, null, null);
        }
        assertThatThrownBy(() -> author(HistoryOp.CORRECT, null, 7L, before))
                .satisfies(refusal("before_data", ValidationReason.EXISTS_ONLY_FOR, "EDIT, TRANSITION, UNLINK"));
        ActorId imported = new ImportedActorId("someone-imported");
        entry(HistoryOp.IMPORT, null, null, null, "postgres", imported, ActorAssurance.IMPORTED_LOGIN, "import:42");
        Expect.assertNotStorable(entry(HistoryOp.IMPORT, null, null, null, "postgres", imported,
                ActorAssurance.IMPORTED_LOGIN, null), "source_ref", ValidationReason.REQUIRED_FOR_IMPORTED_OPERATIONS);
        assertThatThrownBy(() -> entry(HistoryOp.IMPORT, null, null, before, "postgres", imported,
                ActorAssurance.IMPORTED_LOGIN, "import:42"))
                        .satisfies(refusal("before_data", ValidationReason.EXISTS_ONLY_FOR, "EDIT, TRANSITION, UNLINK"));
        Expect.assertNotStorable(entry(HistoryOp.EDIT, null, null, null, "ledger_author", imported,
                ActorAssurance.DECLARED, null), "actor_assurance", ValidationReason.NATIVE_ENTRY_NEEDS_DECLARED_AUTHOR);
        Expect.assertFailsWith(ValidationCode.REASON_INVALID, () -> new HistoryEntry(null, DomainFixtures.NOW,
                AuthorId.of("claude:me"), "ledger_author", ActorAssurance.DECLARED, HistoryEntity.ISSUE,
                "E2E-I-0001", HistoryOp.EDIT, null, null, null, null, "short", null, null, null, REQUEST, null,
                null));
        Expect.assertNotStorable(entry(HistoryOp.TRANSITION, "VERIFIED", null, before, Channel.AUTHOR.login(),
                AuthorId.of("claude:me"), ActorAssurance.DECLARED, null),
                        "login", ValidationReason.VERIFICATION_NEEDS_REVIEWER_CHANNEL);
        entry(HistoryOp.TRANSITION, "VERIFIED", null, before, Channel.REVIEWER.login(), AuthorId.of("claude:me"),
                ActorAssurance.DECLARED, null);
        assertThat(author(HistoryOp.CREATE, null, null, null).changes()).isEqualTo(JsonDocument.EMPTY_OBJECT);
        assertThat(HistoryEntry.class.isRecord()).isTrue();
    }

    /** The entity id of a history row is 300 characters (code points, as the column counts them), not 300 UTF-16 units. */
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2256")
    void theEntityIdOfAHistoryRowIsCountedInCharacters() {
        String longest = "r".repeat(HistoryEntry.MAX_ENTITY_ID_LENGTH);
        assertThat(HistoryEntry.MAX_ENTITY_ID_LENGTH).isEqualTo(300);
        assertThat(deliverableEntry(longest).entityId()).isEqualTo(longest);
        assertThatThrownBy(() -> deliverableEntry(longest + "x"))
                .satisfies(refusal("entity_id", ValidationReason.MUST_BE_CHARS_RANGE, "1", "300"));
        String astral = Character.toString(0x1F600).repeat(HistoryEntry.MAX_ENTITY_ID_LENGTH);
        assertThat(astral).hasSize(2 * HistoryEntry.MAX_ENTITY_ID_LENGTH);
        assertThat(deliverableEntry(astral).entityId()).isEqualTo(astral);
        assertThatThrownBy(() -> deliverableEntry(astral + "x"))
                .satisfies(refusal("entity_id", ValidationReason.MUST_BE_CHARS_RANGE, "1", "300"));
    }

    /** the owner of a history row is one entity id (1 to 300 characters) or none; a row built without one has none. */
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2255")
    @DisplayName("the owner of a history row is one entity id of 1 to 300 characters or none")
    void theOwnerOfAHistoryRowIsOneEntityIdOrNone() {
        assertThat(ownedEntry("S1").ownerKey()).isEqualTo("S1");
        assertThat(ownedEntry(null).ownerKey()).isNull();
        assertThat(ownedEntry("r".repeat(HistoryEntry.MAX_ENTITY_ID_LENGTH)).ownerKey())
                .hasSize(HistoryEntry.MAX_ENTITY_ID_LENGTH);
        assertThatThrownBy(() -> ownedEntry("")).satisfies(refusal("owner_key", ValidationReason.MUST_BE_CHARS_RANGE, "1", "300"));
        assertThatThrownBy(() -> ownedEntry("  "))
                .satisfies(refusal("owner_key", ValidationReason.MUST_BE_CHARS_RANGE, "1", "300"));
        assertThatThrownBy(() -> ownedEntry("r".repeat(HistoryEntry.MAX_ENTITY_ID_LENGTH + 1)))
                .satisfies(refusal("owner_key", ValidationReason.MUST_BE_CHARS_RANGE, "1", "300"));
        assertThat(deliverableEntry("spec:S1@code_change:r").ownerKey()).isNull();
        assertThat(author(HistoryOp.CREATE, null, null, null).ownerKey()).isNull();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2257")
    @DisplayName("HistoryEntry projectId allows null or 1..64 code points and defaults to null on the 20-arg constructor")
    void projectIdAllowsNullOrOneToSixtyFourCodePoints() {
        assertThat(HistoryEntry.MAX_PROJECT_ID_LENGTH).isEqualTo(64);
        assertThat(projectEntry("proj-1").projectId()).isEqualTo("proj-1");
        assertThat(projectEntry(null).projectId()).isNull();
        assertThat(projectEntry("p".repeat(HistoryEntry.MAX_PROJECT_ID_LENGTH)).projectId())
                .hasSize(HistoryEntry.MAX_PROJECT_ID_LENGTH);
        String astral = Character.toString(0x1F600).repeat(HistoryEntry.MAX_PROJECT_ID_LENGTH);
        assertThat(projectEntry(astral).projectId()).isEqualTo(astral);
        assertThatThrownBy(() -> projectEntry(""))
                .satisfies(refusal("project_id", ValidationReason.MUST_BE_CHARS_RANGE, "1", "64"));
        assertThatThrownBy(() -> projectEntry("  "))
                .satisfies(refusal("project_id", ValidationReason.MUST_BE_CHARS_RANGE, "1", "64"));
        assertThatThrownBy(() -> projectEntry("p".repeat(HistoryEntry.MAX_PROJECT_ID_LENGTH + 1)))
                .satisfies(refusal("project_id", ValidationReason.MUST_BE_CHARS_RANGE, "1", "64"));
        assertThat(ownedEntry("S1").projectId()).isNull();
    }

    private static HistoryEntry textEntry(String entityId, String ownerKey, String projectId, String reason) {
        return new HistoryEntry(null, DomainFixtures.NOW, AuthorId.of("claude:me"), Channel.AUTHOR.login(),
                ActorAssurance.DECLARED, HistoryEntity.ISSUE, entityId, HistoryOp.CREATE, null, null, null, null,
                reason, null, null, null, REQUEST, null, null, ownerKey, projectId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7764")
    @Test
    @DisplayName("a history row with a control or format character in a text can be read and not written, and the character is named")
    void aForbiddenCharacterIsRefusedWhereTheRowIsWritten() {
        assertThat(Expect.brokenRules(textEntry("E2E-I-0001", "S1", "p", REASON + "\n\tsecond line"))).isEmpty();
        String bad = "x\u202E";
        HistoryEntry stored = textEntry(bad, bad, bad, REASON + "\u202E");
        assertThat(stored.entityId()).isEqualTo(bad);
        assertThat(Expect.brokenRules(stored)).containsExactly(controlChar("entity_id", "U+202E"),
                controlChar("owner_key", "U+202E"), controlChar("project_id", "U+202E"), controlChar("reason", "U+202E"));
        assertThat(Expect.brokenRules(textEntry("a\nb", "S1", "p", REASON))).containsExactly(controlChar("entity_id", "U+000A"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8068")
    @Test
    @DisplayName("every other text of a history row is kept free of control and format characters where the row is written, and stays readable")
    void everyTextOfARowIsCheckedWhereItIsWritten() {
        String bad = "x\u202E";
        HistoryEntry stored = new HistoryEntry(null, DomainFixtures.NOW, AuthorId.of("claude:me"), bad, ActorAssurance.DECLARED,
                HistoryEntity.ISSUE, "E2E-I-0001", HistoryOp.TRANSITION, bad, bad, null, null, REASON, bad, null, null, REQUEST,
                bad, bad);
        assertThat(stored.evidenceUri()).isEqualTo(bad);
        assertThat(Expect.brokenRules(stored)).containsExactlyInAnyOrder(controlChar("login", "U+202E"),
                controlChar("from_state", "U+202E"), controlChar("to_state", "U+202E"), controlChar("evidence_uri", "U+202E"),
                controlChar("source_ref", "U+202E"), controlChar("attachment_id", "U+202E"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7765")
    @Test
    @DisplayName("a history row that cannot be read for its text names the control or format character in it before any other reason")
    void anUnreadableTextNamesItsForbiddenCharacter() {
        assertRefused(() -> textEntry("\t", "S1", "p", REASON), controlChar("entity_id", "U+0009"));
        assertRefused(() -> textEntry("E2E-I-0001", "\t", "p", REASON), controlChar("owner_key", "U+0009"));
        assertRefused(() -> textEntry("E2E-I-0001", "S1", "\t", REASON), controlChar("project_id", "U+0009"));
        assertRefused(() -> textEntry("E2E-I-0001", "S1", "p", "\u000B"), controlChar("reason", "U+000B"));
        assertRefused(() -> textEntry("E2E-I-0001", "S1", "p", "a\u202Eb"), controlChar("reason", "U+202E"));
        assertRefused(() -> textEntry("E2E-I-0001", "S1", "p", " "),
                new ValidationIssue("reason", ValidationReason.REQUIRED, List.of()));
    }

    private static ValidationIssue controlChar(String path, String character) {
        return new ValidationIssue(path, ValidationReason.CONTAINS_CONTROL_CHAR, List.of(character));
    }

    private static void assertRefused(ThrowingCallable call, ValidationIssue issue) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ValidationException.class,
                refused -> assertThat(refused.issues()).containsExactly(issue));
    }
}
