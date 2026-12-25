// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.rule.DeliverableTarget;

/**
 * A deliverable that is amended, and one that completes its target, write over what others may have changed, so both are recorded
 * only from the version of the target that the author read. A deliverable that is only added takes nothing away and needs none.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class DeliverableVersionTest {

    private static final String REF = "build-7";

    private static String open(Scenario s, DeliverableTarget kind) {
        return switch (kind) {
            case ISSUE -> s.newIssue("an issue").id();
            case SPEC -> s.newSpec("a specification").id();
            case TASK -> s.newTask("a task").id();
        };
    }

    private static RecordDeliverableCommand command(Scenario s, DeliverableTarget kind, String id, @Nullable String result,
            boolean done, @Nullable Long version) {
        return new RecordDeliverableCommand(Scenario.uuid(), kind.token(), id, "code_change", REF, Scenario.REASON, "repo/e2e",
                "Deliverable summary", result == null ? null : "ci/1", result, null, done, s.archivedAttachment(Scenario.AUTHOR), null,
                version);
    }

    private static RecordDeliverableResult record(Scenario s, RecordDeliverableCommand command) {
        return s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR, command);
    }

    private static List<Deliverable> deliverables(Scenario s, DeliverableTarget kind, String id) {
        return s.bean(DeliverableRepository.class).findByTargetEntityAndTargetIdOrderById(kind, id);
    }

    private static long version(Scenario s, DeliverableTarget kind, String id) {
        return Objects.requireNonNull(s.versionOf(kind.token(), id));
    }

    /** Lets somebody else change the title of the target. */
    private static void changedByAnother(Scenario s, DeliverableTarget kind, String id) {
        s.reword(Scenario.AUTHOR, kind.historyEntity(), id, version(s, kind, id), "changed by somebody else");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10093")
    @ParameterizedTest
    @EnumSource
    @DisplayName("an amendment that was decided before somebody else changed the target is refused, and so is one without a version; neither changes or records anything")
    void anAmendmentNeedsTheVersionThatIsThere(DeliverableTarget kind, Scenario s) {
        String id = open(s, kind);
        long stale = record(s, command(s, kind, id, "failed", false, null)).version();
        changedByAnother(s, kind, id);
        long version = version(s, kind, id);
        List<Deliverable> recorded = deliverables(s, kind, id);
        long rows = s.historyCount();

        Expect.fails(() -> record(s, command(s, kind, id, "passed", false, stale)), ConflictCode.VERSION_CONFLICT);
        Expect.refused(() -> record(s, command(s, kind, id, "passed", false, null)), "expected_version",
                ValidationReason.REQUIRED_TO_EDIT);
        assertThat(deliverables(s, kind, id)).isEqualTo(recorded);
        assertThat(version(s, kind, id)).isEqualTo(version);
        assertThat(s.wordingOf(kind.historyEntity(), id)).isEqualTo("changed by somebody else");
        assertThat(s.historyCount()).isEqualTo(rows);

        record(s, command(s, kind, id, "passed", false, version));
        assertThat(deliverables(s, kind, id)).singleElement().satisfies(deliverable -> assertThat(
                Objects.requireNonNull(deliverable.checkResult()).token()).isEqualTo("passed"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10094")
    @ParameterizedTest
    @EnumSource
    @DisplayName("a deliverable that completes its target is refused when it was decided before somebody else changed the target, and without a version; the target keeps its state and owner and no deliverable is recorded")
    void aCompletionNeedsTheVersionThatIsThere(DeliverableTarget kind, Scenario s) {
        String id = open(s, kind);
        long stale = version(s, kind, id);
        String state = s.stateOf(kind.historyEntity(), id);
        changedByAnother(s, kind, id);
        long version = version(s, kind, id);
        long rows = s.historyCount();

        Expect.fails(() -> record(s, command(s, kind, id, null, true, stale)), ConflictCode.VERSION_CONFLICT);
        Expect.refused(() -> record(s, command(s, kind, id, null, true, null)), "expected_version",
                ValidationReason.REQUIRED_WHEN_SET, "mark_done");
        assertThat(s.stateOf(kind.historyEntity(), id)).isEqualTo(state);
        assertThat(version(s, kind, id)).isEqualTo(version);
        assertThat(deliverables(s, kind, id)).isEmpty();
        assertThat(s.historyCount()).isEqualTo(rows);

        assertThat(record(s, command(s, kind, id, null, true, version)).targetState())
                .isEqualTo(kind == DeliverableTarget.ISSUE ? "RESOLVED" : "COMPLETED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10095")
    @ParameterizedTest
    @EnumSource
    @DisplayName("a deliverable that is only added needs no version, also after somebody else changed the target; a version that is given all the same has to be the one that is there")
    void anAddedDeliverableNeedsNoVersion(DeliverableTarget kind, Scenario s) {
        String id = open(s, kind);
        long stale = version(s, kind, id);
        changedByAnother(s, kind, id);

        Expect.fails(() -> record(s, command(s, kind, id, null, false, stale)), ConflictCode.VERSION_CONFLICT);
        assertThat(deliverables(s, kind, id)).isEmpty();
        record(s, command(s, kind, id, null, false, null));
        assertThat(deliverables(s, kind, id)).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10096")
    @ParameterizedTest
    @EnumSource
    @DisplayName("in a batch a deliverable that completes its target gives the version that the operation before leaves; with the version from before the batch nothing of it is done")
    void aBatchCountsTheVersionUp(DeliverableTarget kind, Scenario s) {
        String id = open(s, kind);
        long read = version(s, kind, id);
        long rows = s.historyCount();

        Expect.refused(() -> batch(s, kind, id, read, null), "expected_version", ValidationReason.REQUIRED_WHEN_SET, "mark_done");
        Expect.fails(() -> batch(s, kind, id, read, read), ConflictCode.VERSION_CONFLICT);
        assertThat(version(s, kind, id)).isEqualTo(read);
        assertThat(s.historyCount()).isEqualTo(rows);

        batch(s, kind, id, read, read + 1);
        assertThat(s.stateOf(kind.historyEntity(), id)).isEqualTo(kind == DeliverableTarget.ISSUE ? "RESOLVED" : "COMPLETED");
    }

    private static void batch(Scenario s, DeliverableTarget kind, String id, long read, @Nullable Long completedFrom) {
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.Save(kind.token(), Fields.of(Map.of("title", "a better title")), Scenario.REASON, id, read, null),
                new BatchOpInput.RecordDeliverable(kind.token(), id, "code_change", REF, Scenario.REASON, "repo/e2e",
                        "Deliverable summary", null, null, null, true, s.archivedAttachment(Scenario.AUTHOR), null, completedFrom)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10097")
    @ParameterizedTest
    @EnumSource
    @DisplayName("a call that is repeated with its operation key gives its answer again, although the target has another version by then")
    void aRepeatedCallIsAnsweredAgain(DeliverableTarget kind, Scenario s) {
        String id = open(s, kind);
        RecordDeliverableCommand command = command(s, kind, id, null, true, version(s, kind, id));
        RecordDeliverableResult first = record(s, command);
        long rows = s.historyCount();

        RecordDeliverableResult again = record(s, command);

        assertThat(again.historyId()).isEqualTo(first.historyId());
        assertThat(again.version()).isEqualTo(first.version());
        assertThat(s.historyCount()).isEqualTo(rows);
    }
}
