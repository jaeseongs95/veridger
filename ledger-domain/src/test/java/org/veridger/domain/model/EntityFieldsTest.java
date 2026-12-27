// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.time.Instant;
import java.util.Map;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.DomainFixtures;
import org.veridger.domain.Expect;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.Patch;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/** DOM-030: the fields of a new or edited issue, spec and task, and the texts that may be empty. */
@VeridgerKind("UNIT")
class EntityFieldsTest {

    private static Patch<String> set(String v) {
        return Patch.set(v);
    }

    private static Patch<String> none() {
        return Patch.absent();
    }

    private static final Instant NOW = Instant.parse("2026-11-12T00:00:00Z");

    @DisplayName("DOM-030: create needs required fields and edit needs at least one")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2232")
    void dom030_createNeedsRequiredFieldsAndEditNeedsAtLeastOne() {
        IssueFields complete = IssueFields.of(set("e2e"), set("title"), set("PROCESS"), set("P2"), set("symptom"),
                set("cause"), none());
        Issue created = Issue.open(IssueId.of("E2E-I-0001"), complete, DomainFixtures.NOW);
        assertThat(created.version()).isZero();
        assertThat(created.caseSeq()).isZero();
        assertThat(created.status().name()).isEqualTo("OPEN");
        Map.of("project_id", IssueFields.of(none(), set("t"), set("A"), set("P1"), set("s"), set("c"), none()),
                "title", IssueFields.of(set("e2e"), none(), set("A"), set("P1"), set("s"), set("c"), none()),
                "symptom", IssueFields.of(set("e2e"), set("t"), set("A"), set("P1"), none(), set("c"), none()),
                "root_cause", IssueFields.of(set("e2e"), set("t"), set("A"), set("P1"), set("s"), none(), none()))
                .forEach((path, missing) -> assertThatThrownBy(missing::requireCreatable)
                        .satisfies(refusal(path, ValidationReason.REQUIRED)));
        IssueFields empty = IssueFields.of(none(), none(), none(), none(), none(), none(), none());
        assertThatThrownBy(empty::requireEditable).satisfies(refusal("fields", ValidationReason.MUST_MENTION_A_FIELD));
        IssueFields titleOnly = IssueFields.of(none(), set("new"), none(), none(), none(), none(), none());
        assertThat(titleOnly.requireEditable()).isSameAs(titleOnly);
        Issue edited = created.edited(titleOnly, DomainFixtures.NOW.plusSeconds(1));
        assertThat(edited.title()).isEqualTo("new");
        assertThat(edited.symptom()).isEqualTo("symptom");
        assertThat(edited.updatedAt()).isEqualTo(DomainFixtures.NOW.plusSeconds(1));
        IssueFields clearOwner = IssueFields.of(none(), none(), none(), none(), none(), none(), set(""));
        assertThat(created.edited(clearOwner, DomainFixtures.NOW).ownerActorId()).isNull();
        assertThatThrownBy(() -> IssueFields.of(none(), set("  "), none(), none(), none(), none(), none()))
                .satisfies(refusal("title", ValidationReason.REQUIRED));
        Expect.assertFailsWith(TrustCode.AUTHOR_ID_FORMAT,
                () -> IssueFields.of(none(), none(), none(), none(), none(), none(), set("nobody")));

        SpecFields specFields = SpecFields.of(set("e2e"), none(), set("Script Draft"), set("summary"),
                set("reviewed"), set("P1"), none(), none(), none());
        Spec createdSpec = Spec.create(SpecId.of("E2E-S-0001"), specFields, DomainFixtures.NOW);
        assertThat(createdSpec.status().name()).isEqualTo("PLANNED");
        assertThatThrownBy(() -> SpecFields.of(none(), none(), set("x"), none(), none(), none(), none(), none(), none())
                .requireCreatable()).satisfies(refusal("project_id", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> SpecFields.of(none(), none(), none(), none(), none(), none(), none(), none(), none())
                .requireEditable()).satisfies(refusal("fields", ValidationReason.MUST_MENTION_A_FIELD));

        TaskFields task = TaskFields.of(set("e2e"), set("t"), set("p"), set("s"), none(), set(""), none());
        assertThat(task.requireCreatable().originRef().orElse("unset")).isNull();
        assertThatThrownBy(() -> TaskFields.of(set("e2e"), set("t"), none(), set("s"), none(), none(), none())
                .requireCreatable()).satisfies(refusal("purpose", ValidationReason.REQUIRED));

        assertThat(IssueFields.class.getRecordComponents()).extracting("name").containsExactly("projectId",
                "title", "category", "severity", "symptom", "rootCause", "ownerActorId");
        assertThat(SpecFields.class.getRecordComponents()).extracting("name").containsExactly("projectId", "parentId",
                "title", "summary", "acceptanceCriteria", "priority", "ownerActorId", "originRef", "originQuote");
        assertThat(TaskFields.class.getRecordComponents()).extracting("name").containsExactly("projectId", "title",
                "purpose", "successCondition", "ownerActorId", "originRef", "originQuote");
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2157")
    void aTaskMayHaveEmptyPurposeAndSuccessCondition() {
        TaskFields fields = TaskFields.of(Patch.set("p1"), Patch.set("title"), Patch.set(""), Patch.set("   "),
                Patch.absent(), Patch.absent(), Patch.absent());

        Task task = Task.plan(TaskId.of("AGS:A07-a"), fields, NOW);

        assertThat(task.purpose()).isNull();
        assertThat(task.successCondition()).isNull();
        Task edited = task.edited(TaskFields.of(Patch.absent(), Patch.absent(), Patch.set("a purpose"), Patch.absent(),
                Patch.absent(), Patch.absent(), Patch.absent()), NOW);
        assertThat(edited.purpose()).isEqualTo("a purpose");
        assertThat(edited.edited(TaskFields.of(Patch.absent(), Patch.absent(), Patch.set(""), Patch.absent(),
                Patch.absent(), Patch.absent(), Patch.absent()), NOW).purpose()).isNull();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2153")
    void theFieldHasToBeGiven() {
        // null is not empty: the column has no default
        assertThatThrownBy(() -> TaskFields.of(Patch.set("p1"), Patch.set("title"), Patch.set(null), Patch.set("s"),
                Patch.absent(), Patch.absent(), Patch.absent())).satisfies(refusal("purpose", ValidationReason.REQUIRED));
        TaskFields withoutPurpose = TaskFields.of(Patch.set("p1"), Patch.set("title"), Patch.absent(), Patch.set("s"),
                Patch.absent(), Patch.absent(), Patch.absent());
        assertThatThrownBy(withoutPurpose::requireCreatable).satisfies(refusal("purpose", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> IssueFields.of(Patch.set("p1"), Patch.set("t"), Patch.set("PROCESS"), Patch.set("P2"),
                Patch.absent(), Patch.set("c"), Patch.absent()).requireCreatable())
                        .satisfies(refusal("symptom", ValidationReason.REQUIRED));
        // a title is still required to have text
        assertThatThrownBy(() -> TaskFields.of(Patch.set("p1"), Patch.set(""), Patch.set("p"), Patch.set("s"),
                Patch.absent(), Patch.absent(), Patch.absent())).satisfies(refusal("title", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> SpecFields.of(Patch.set("p1"), Patch.absent(), Patch.set(""), Patch.set("s"),
                Patch.set("ac"), Patch.absent(), Patch.absent(), Patch.absent(), Patch.absent()))
                .satisfies(refusal("title", ValidationReason.REQUIRED));
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2156")
    void anIssueAndASpecMayHaveEmptyText() {
        IssueFields issue = IssueFields.of(Patch.set("p1"), Patch.set("t"), Patch.set("PROCESS"), Patch.set("P2"),
                Patch.set(""), Patch.set(" "), Patch.absent());
        Issue row = Issue.open(IssueId.of("AGS-I-0001"), issue, NOW);
        assertThat(row.symptom()).isNull();
        assertThat(row.rootCause()).isNull();

        SpecFields specFields = SpecFields.of(Patch.set("p1"), Patch.absent(), Patch.set("Spec Title"),
                Patch.set(""), Patch.set("  "), Patch.absent(), Patch.absent(), Patch.absent(), Patch.absent());
        Spec spec = Spec.create(SpecId.of("AGS-S-0001"), specFields, NOW);
        assertThat(spec.summary()).isNull();
        assertThat(spec.acceptanceCriteria()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7760")
    @Test
    @DisplayName("an optional code or id of a control character is refused at its field, not taken for one that clears it")
    void aControlCharacterClearsNothing() {
        assertRefusedCharacter("category", () -> IssueFields.of(none(), none(), set("\t"), none(), none(), none(), none()));
        assertRefusedCharacter("severity", () -> IssueFields.of(none(), none(), none(), set("\n"), none(), none(), none()));
        assertRefusedCharacter("owner_actor_id", () -> IssueFields.of(none(), none(), none(), none(), none(), none(), set("\t")));
        assertRefusedCharacter("parent_id", () -> SpecFields.of(none(), set("\u001F"), none(), none(), none(), none(), none(),
                none(), none()));
    }

    private static void assertRefusedCharacter(String path, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ValidationException.class, failure -> {
            assertThat(failure.issues().getFirst().path()).isEqualTo(path);
            assertThat(failure.issues().getFirst().reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        });
    }
}
