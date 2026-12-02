// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.model.CriterionLink;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.IssueRelation;
import org.veridger.domain.model.IssueSpecLink;
import org.veridger.domain.model.IssueTaskLink;
import org.veridger.domain.model.SpecTaskLink;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.ImportedActorId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/** DOM-023 and DOM-024: link canonical forms and history entry invariants. */
class LinksAndHistoryTest {

    private static final IssueId I1 = IssueId.of("E2E-I-0001");
    private static final IssueId I2 = IssueId.of("E2E-I-0002");

    @DisplayName("DOM-023: relations are canonical and link ids are unambiguous")
    @Test
    void dom023_relationsAreCanonicalAndLinkIdsAreUnambiguous() {
        CodeValue kind = CodeValue.of("same_site");
        IssueRelation ab = IssueRelation.between(I1, I2, kind, CodeDirection.CANONICAL, AuthorId.OWNER);
        IssueRelation ba = IssueRelation.between(I2, I1, kind, CodeDirection.CANONICAL, AuthorId.OWNER);
        assertThat(ab).isEqualTo(ba);
        assertThat(ba.kind()).isEqualTo(LinkKind.RELATION);
        assertThat(ba.historyId()).isEqualTo("E2E-I-0001|E2E-I-0002|same_site");
        Expect.invalid(() -> new IssueRelation(I1, I1, kind, AuthorId.OWNER));

        assertThat(new IssueTaskLink(I1, TaskId.of("E2E-T-0001"), AuthorId.OWNER).historyId())
                .isEqualTo("E2E-I-0001|E2E-T-0001");
        assertThat(new IssueSpecLink(I1, SpecId.of("E2E-S-0001"), AuthorId.OWNER).historyId())
                .isEqualTo("E2E-I-0001|E2E-S-0001");
        assertThat(new SpecTaskLink(SpecId.of("E2E-S-0001"), TaskId.of("E2E-T-0001"), AuthorId.OWNER).historyId())
                .isEqualTo("E2E-S-0001|E2E-T-0001");

        CriterionLink toTask = CriterionLink.toTask(CriterionId.of("C1"), TaskId.of("X"), AuthorId.OWNER);
        CriterionLink toIssue = CriterionLink.toIssue(CriterionId.of("C1"), IssueId.of("E2E-I-0001"), AuthorId.OWNER);
        CriterionLink toSpec = CriterionLink.toSpec(CriterionId.of("C1"), SpecId.of("E2E-I-0001"), AuthorId.OWNER);
        assertThat(toTask.historyId()).isEqualTo("C1|X");
        assertThat(toTask.kind()).isEqualTo(LinkKind.CRITERION_TASK);
        assertThat(toIssue.kind()).isEqualTo(LinkKind.CRITERION_ISSUE);
        assertThat(toSpec.kind()).isEqualTo(LinkKind.CRITERION_SPEC);
        // same string id under different entity types never shares a key
        assertThat(CriterionLink.toTask(CriterionId.of("C1"), TaskId.of("E2E-I-0001"), AuthorId.OWNER).linkKey())
                .isNotEqualTo(toIssue.linkKey())
                .isNotEqualTo(toSpec.linkKey());
        assertThat(toIssue.linkKey()).isNotEqualTo(toSpec.linkKey());
        // separator characters inside ids cannot make two distinct pairs collide
        assertThat(CriterionLink.toTask(CriterionId.of("OLD-PIPE-C"), TaskId.of("A|T"), AuthorId.OWNER).linkKey())
                .isNotEqualTo(CriterionLink.toTask(CriterionId.of("OLD-PIPE-C|A"), TaskId.of("T"), AuthorId.OWNER)
                        .linkKey());
        Expect.invalid(() -> new CriterionLink("k", CriterionId.of("C1"), null, null, null, AuthorId.OWNER));
        Expect.invalid(() -> new CriterionLink("k", CriterionId.of("C1"), TaskId.of("T"), I1, null, AuthorId.OWNER));
        Expect.invalid(() -> new CriterionLink("k", CriterionId.of("C1"), null, I1, SpecId.of("S1"), AuthorId.OWNER));
    }

    @DisplayName("LDIR-02: a directed relation keeps the order of the caller and its history id follows it")
    @Test
    void ldir02_aDirectedRelationKeepsTheOrderOfTheCallerAndItsHistoryIdFollowsIt() {
        CodeValue kind = CodeValue.of("caused_by");
        IssueRelation ab = IssueRelation.between(I1, I2, kind, CodeDirection.GIVEN, AuthorId.OWNER);
        IssueRelation ba = IssueRelation.between(I2, I1, kind, CodeDirection.GIVEN, AuthorId.OWNER);
        assertThat(ab).as("(a, b) and (b, a) of a directed kind are two relations").isNotEqualTo(ba);
        assertThat(ab.a()).isEqualTo(I1);
        assertThat(ab.b()).isEqualTo(I2);
        assertThat(ba.a()).isEqualTo(I2);
        assertThat(ba.b()).isEqualTo(I1);
        assertThat(ab.historyId()).isEqualTo("E2E-I-0001|E2E-I-0002|caused_by");
        assertThat(ba.historyId()).isEqualTo("E2E-I-0002|E2E-I-0001|caused_by");
        Expect.invalid(() -> IssueRelation.between(I1, I1, kind, CodeDirection.GIVEN, AuthorId.OWNER));
    }

    private static final OperationKey REQUEST = new OperationKey(UUID.randomUUID().toString());
    private static final String REASON = "a reason of enough length";

    private static HistoryEntry entry(HistoryOp op, String to, Long corrects, JsonDocument before, String login,
            ActorId author, ActorAssurance assurance, String sourceRef) {
        return new HistoryEntry(null, DomainFixtures.NOW, author, login, assurance, HistoryEntity.ISSUE,
                "E2E-I-0001", op, to == null ? null : "OPEN", to, null, before, REASON, null, null, corrects, REQUEST,
                sourceRef, null);
    }

    private static HistoryEntry author(HistoryOp op, String to, Long corrects, JsonDocument before) {
        return entry(op, to, corrects, before, Channel.AUTHOR.login(), AuthorId.of("claude:me"),
                ActorAssurance.DECLARED, null);
    }

    @DisplayName("DOM-024: history entry invariants")
    @Test
    void dom024_historyEntryInvariants() {
        JsonDocument before = JsonDocument.of("{\"version\":1}");
        author(HistoryOp.TRANSITION, "RESOLVED", null, before);
        Expect.invalid(() -> author(HistoryOp.TRANSITION, null, null, before));
        Expect.invalid(() -> author(HistoryOp.EDIT, "RESOLVED", null, before));
        author(HistoryOp.CORRECT, null, 7L, null);
        Expect.invalid(() -> author(HistoryOp.CORRECT, null, null, null));
        Expect.invalid(() -> author(HistoryOp.EDIT, null, 7L, before));
        for (HistoryOp op : new HistoryOp[] {HistoryOp.EDIT, HistoryOp.UNLINK}) {
            author(op, null, null, before);
        }
        for (HistoryOp op : new HistoryOp[] {HistoryOp.CREATE, HistoryOp.LINK}) {
            Expect.invalid(() -> author(op, null, null, before));
            author(op, null, null, null);
        }
        Expect.invalid(() -> author(HistoryOp.CORRECT, null, 7L, before));
        ActorId imported = new ImportedActorId("someone-imported");
        entry(HistoryOp.IMPORT, null, null, null, "postgres", imported, ActorAssurance.IMPORTED_LOGIN, "import:42");
        Expect.invalid(() -> entry(HistoryOp.IMPORT, null, null, null, "postgres", imported,
                ActorAssurance.IMPORTED_LOGIN, null));
        Expect.invalid(() -> entry(HistoryOp.IMPORT, null, null, before, "postgres", imported,
                ActorAssurance.IMPORTED_LOGIN, "import:42"));
        Expect.invalid(() -> entry(HistoryOp.EDIT, null, null, null, "ledger_author", imported,
                ActorAssurance.DECLARED, null));
        Expect.failsWith(ValidationCode.REASON_INVALID, () -> new HistoryEntry(null, DomainFixtures.NOW,
                AuthorId.of("claude:me"), "ledger_author", ActorAssurance.DECLARED, HistoryEntity.ISSUE,
                "E2E-I-0001", HistoryOp.EDIT, null, null, null, null, "short", null, null, null, REQUEST, null,
                null));
        Expect.invalid(() -> entry(HistoryOp.TRANSITION, "VERIFIED", null, before, Channel.AUTHOR.login(),
                AuthorId.of("claude:me"), ActorAssurance.DECLARED, null));
        entry(HistoryOp.TRANSITION, "VERIFIED", null, before, Channel.REVIEWER.login(), AuthorId.of("claude:me"),
                ActorAssurance.DECLARED, null);
        assertThat(author(HistoryOp.CREATE, null, null, null).changes()).isEqualTo(JsonDocument.EMPTY_OBJECT);
        assertThat(HistoryEntry.class.isRecord()).isTrue();
    }

    private static HistoryEntry deliverableEntry(String entityId) {
        return new HistoryEntry(null, DomainFixtures.NOW, AuthorId.of("claude:me"), Channel.AUTHOR.login(),
                ActorAssurance.DECLARED, HistoryEntity.DELIVERABLE, entityId, HistoryOp.CREATE, null, null, null, null,
                REASON, null, null, null, REQUEST, null, null);
    }

    /** R9-D0055: the entity id of a history row is 300 characters (code points, as the column counts them), not 300 UTF-16 units. */
    @Test
    void r9D0055_theEntityIdOfAHistoryRowIsCountedInCharacters() {
        String longest = "r".repeat(HistoryEntry.MAX_ENTITY_ID_LENGTH);
        assertThat(HistoryEntry.MAX_ENTITY_ID_LENGTH).isEqualTo(300);
        assertThat(deliverableEntry(longest).entityId()).isEqualTo(longest);
        Expect.invalid(() -> deliverableEntry(longest + "x"));
        String astral = Character.toString(0x1F600).repeat(HistoryEntry.MAX_ENTITY_ID_LENGTH);
        assertThat(astral).hasSize(2 * HistoryEntry.MAX_ENTITY_ID_LENGTH);
        assertThat(deliverableEntry(astral).entityId()).isEqualTo(astral);
        Expect.invalid(() -> deliverableEntry(astral + "x"));
    }

    /** T0013B-02: a link names the entity its history rows belong to from its own ends, not from the text of the key. */
    @Test
    @DisplayName("T0013B-02: the history owner of a link comes from its own ends, also for ids that hold |")
    void t0013b02_aLinkNamesTheEntityItsHistoryRowsBelongTo() {
        CodeValue kind = CodeValue.of("caused_by");
        assertThat(new IssueTaskLink(I1, TaskId.of("E2E-T-0001"), AuthorId.OWNER).historyOwner()).isEqualTo("E2E-I-0001");
        assertThat(new IssueSpecLink(I1, SpecId.of("E2E-S-0001"), AuthorId.OWNER).historyOwner()).isEqualTo("E2E-I-0001");
        assertThat(IssueRelation.between(I2, I1, kind, CodeDirection.GIVEN, AuthorId.OWNER).historyOwner())
                .as("the first end of a directed relation, as its key starts with it").isEqualTo("E2E-I-0002");
        // the ids of a spec, a task and a criterion are free text: the owner is the end, not the part of the key before a |
        assertThat(new SpecTaskLink(SpecId.of("S|1"), TaskId.of("T|2"), AuthorId.OWNER).historyOwner()).isEqualTo("S|1");
        assertThat(CriterionLink.toTask(CriterionId.of("C|1"), TaskId.of("X"), AuthorId.OWNER).historyOwner())
                .isEqualTo("C|1");
        assertThat(CriterionLink.toIssue(CriterionId.of("C1"), I1, AuthorId.OWNER).historyOwner()).isEqualTo("C1");
        assertThat(CriterionLink.toSpec(CriterionId.of("C1"), SpecId.of("S1"), AuthorId.OWNER).historyOwner())
                .isEqualTo("C1");
    }

    private static HistoryEntry ownedEntry(String ownerKey) {
        return new HistoryEntry(null, DomainFixtures.NOW, AuthorId.of("claude:me"), Channel.AUTHOR.login(),
                ActorAssurance.DECLARED, HistoryEntity.SPEC_TASK, "S1|T1", HistoryOp.LINK, null, null, null, null,
                REASON, null, null, null, REQUEST, null, null, ownerKey);
    }

    /** T0013B-03: the owner of a history row is one entity id (1 to 300 characters) or none; a row built without one has none. */
    @Test
    @DisplayName("T0013B-03: the owner of a history row is one entity id of 1 to 300 characters or none")
    void t0013b03_theOwnerOfAHistoryRowIsOneEntityIdOrNone() {
        assertThat(ownedEntry("S1").ownerKey()).isEqualTo("S1");
        assertThat(ownedEntry(null).ownerKey()).isNull();
        assertThat(ownedEntry("r".repeat(HistoryEntry.MAX_ENTITY_ID_LENGTH)).ownerKey())
                .hasSize(HistoryEntry.MAX_ENTITY_ID_LENGTH);
        Expect.invalid(() -> ownedEntry(""));
        Expect.invalid(() -> ownedEntry("  "));
        Expect.invalid(() -> ownedEntry("r".repeat(HistoryEntry.MAX_ENTITY_ID_LENGTH + 1)));
        assertThat(deliverableEntry("spec:S1@code_change:r").ownerKey()).isNull();
        assertThat(author(HistoryOp.CREATE, null, null, null).ownerKey()).isNull();
    }

    private static HistoryEntry projectEntry(String projectId) {
        return new HistoryEntry(null, DomainFixtures.NOW, AuthorId.of("claude:me"), Channel.AUTHOR.login(),
                ActorAssurance.DECLARED, HistoryEntity.ISSUE, "E2E-I-0001", HistoryOp.CREATE, null, null, null, null,
                REASON, null, null, null, REQUEST, null, null, null, projectId);
    }

    @Test
    @DisplayName("HistoryEntry projectId allows null or 1..64 code points and defaults to null on the 20-arg constructor")
    void projectIdAllowsNullOrOneToSixtyFourCodePoints() {
        assertThat(HistoryEntry.MAX_PROJECT_ID_LENGTH).isEqualTo(64);
        assertThat(projectEntry("proj-1").projectId()).isEqualTo("proj-1");
        assertThat(projectEntry(null).projectId()).isNull();
        assertThat(projectEntry("p".repeat(HistoryEntry.MAX_PROJECT_ID_LENGTH)).projectId())
                .hasSize(HistoryEntry.MAX_PROJECT_ID_LENGTH);
        String astral = Character.toString(0x1F600).repeat(HistoryEntry.MAX_PROJECT_ID_LENGTH);
        assertThat(projectEntry(astral).projectId()).isEqualTo(astral);
        Expect.invalid(() -> projectEntry(""));
        Expect.invalid(() -> projectEntry("  "));
        Expect.invalid(() -> projectEntry("p".repeat(HistoryEntry.MAX_PROJECT_ID_LENGTH + 1)));
        assertThat(ownedEntry("S1").projectId()).isNull();
    }
}
