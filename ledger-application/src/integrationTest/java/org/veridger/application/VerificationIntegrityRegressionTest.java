// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.VerificationScreens;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.UploadService;
import org.veridger.application.read.VerificationReadService;
import org.veridger.application.read.VerificationReadService.Detail;
import org.veridger.application.read.VerificationReadService.ForTarget;
import org.veridger.application.read.VerificationReadService.ListPage;
import org.veridger.application.read.VerificationReadService.Query;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.Uploads;
import org.veridger.application.write.CorrectCommand;
import org.veridger.application.write.CorrectService;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationCommand.ItemInput;
import org.veridger.application.write.RecordVerificationCommand.TargetInput;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.WriteResult.RecordVerificationResult;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.HistoryQueryRepository.PageMeta;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.database.repository.VerificationRepository.Item;
import org.veridger.database.repository.VerificationRepository.Retraction;
import org.veridger.database.repository.VerificationRepository.Stored;
import org.veridger.database.repository.VerificationRepository.Target;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.CheckOutcome;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;

/**
 * Real PostgreSQL regression tests for verification evidence attachment access and orphan detection, verification
 * history project metadata, batched target hydration / screen loading query ceilings, and standing lookup beyond 200
 * retracted records.
 */
@VeridgerKind("INT")
@AttachmentContext
class VerificationIntegrityRegressionTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8786")
    @Test
    @DisplayName("verification evidence attachment is accessible to non-uploader project members and excluded from unreferencedIds")
    void verificationEvidenceIsProjectAccessibleAndNotUnreferenced(Scenario s) {
        String taskId = s.newTask("Task evid").id();
        String attachmentId = Uploads.upload(s.bean(AttachmentFlow.class), Scenario.AUTHOR, Uploads.body(300, 161))
                .attachmentId();
        String otherProject = s.otherProject();

        RecordVerificationResult recorded = s.bean(RecordVerificationService.class).recordVerification(
                Scenario.AUTHOR,
                new RecordVerificationCommand(Scenario.uuid(), s.projectId(), List.of(new TargetInput("task", taskId)),
                        "Verified evidence access", List.of(new ItemInput("check", "run", "ok", "ok", "PASS")),
                        "PASS", Scenario.REASON, null, "pg18", List.of(attachmentId)));
        assertThat(recorded.id()).isNotBlank();

        HistoryQueryRepository historyQueries = s.bean(HistoryQueryRepository.class);
        AttachmentRepository attachments = s.bean(AttachmentRepository.class);
        UploadService uploads = s.bean(UploadService.class);

        assertThat(historyQueries.attachmentInProjects(attachmentId, List.of(s.projectId()))).isTrue();
        assertThat(historyQueries.attachmentInProjects(attachmentId, List.of(otherProject))).isFalse();
        assertThat(attachments.unreferencedIds()).doesNotContain(attachmentId);

        // Non-uploader reviewer without Scope.READ is refused; once granted Scope.READ they can read status and file view.
        Expect.fails(() -> uploads.attachmentStatus(Scenario.REVIEWER, attachmentId), LookupCode.ARTIFACT_NOT_FOUND);
        s.grant(Scenario.REVIEWER, s.projectId(), "read");
        assertThat(uploads.attachmentStatus(Scenario.REVIEWER, attachmentId).attachmentId()).isEqualTo(attachmentId);
        assertThat(uploads.fileView(Scenario.REVIEWER, attachmentId, 0).attachment().id()).isEqualTo(attachmentId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8787")
    @Test
    @DisplayName("HistoryQueryRepository.pageMeta gives VERIFICATION CREATE and CORRECT rows the project they store, and none to a row that stores none")
    void pageMetaResolvesVerificationCreateAndCorrectProjectIds(Scenario s) {
        String taskId = s.newTask("Task meta").id();
        RecordVerificationResult recorded = s.bean(RecordVerificationService.class).recordVerification(
                Scenario.AUTHOR,
                new RecordVerificationCommand(Scenario.uuid(), s.projectId(), List.of(new TargetInput("task", taskId)),
                        "Verified metadata", List.of(new ItemInput("check", "run", "ok", "ok", "PASS")),
                        "PASS", Scenario.REASON, null, "pg18", List.of()));
        long createHistoryId = recorded.historyId();

        long retractHistoryId = s.bean(CorrectService.class).correct(Scenario.AUTHOR, new CorrectCommand(
                Scenario.uuid(), createHistoryId, "Retracting to test verification CORRECT history metadata", null, null))
                .historyId();

        HistoryQueryRepository historyQueries = s.bean(HistoryQueryRepository.class);
        PageMeta meta = historyQueries.pageMeta(List.of(createHistoryId, retractHistoryId));
        assertThat(meta.projects()).containsEntry(createHistoryId, s.projectId());
        assertThat(meta.projects()).containsEntry(retractHistoryId, s.projectId());

        // the upgrade gives an older row its project; a row that has none is of none
        long syntheticHistoryId = s.ctx().tx(() -> {
            long id = s.bean(IdAllocator.class).next(Counter.HISTORY);
            s.bean(HistoryRepository.class).insert(new HistoryEntry(id, s.ctx().clock().instant(),
                    AuthorId.of(Scenario.AUTHOR), "ledger_author", ActorAssurance.DECLARED,
                    HistoryEntity.VERIFICATION, recorded.id(), HistoryOp.CREATE, null, null,
                    JsonDocument.EMPTY_OBJECT, null, "synthetic row without project_id", null, null, null,
                    new OperationKey(UUID.randomUUID().toString()), null, null, null, null));
            return id;
        });
        assertThat(historyQueries.pageMeta(List.of(syntheticHistoryId)).projects()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8788")
    @Test
    @DisplayName("VerificationReadService.detail, list, and VerificationScreens.verification stay within constant query ceilings regardless of target count")
    void verificationReadsAndScreensAvoidPerTargetNPlusOneQueries(Scenario s) {
        List<TargetInput> targets = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            targets.add(new TargetInput("task", s.newTask("Task batch " + i).id()));
        }
        for (int i = 0; i < 6; i++) {
            targets.add(new TargetInput("issue", s.newIssue("Issue batch " + i).id()));
        }
        RecordVerificationResult recorded = s.bean(RecordVerificationService.class).recordVerification(
                Scenario.AUTHOR,
                new RecordVerificationCommand(Scenario.uuid(), s.projectId(), targets, "Batch hydration check",
                        List.of(new ItemInput("all", "run", "ok", "ok", "PASS")),
                        "PASS", Scenario.REASON, null, "pg18", List.of()));

        VerificationReadService reads = s.bean(VerificationReadService.class);
        VerificationScreens screens = s.bean(VerificationScreens.class);

        s.ctx().spy().clear();
        Detail detail = reads.detail(recorded.id());
        int detailQueries = s.ctx().spy().statements().size();
        assertThat(detail.targets()).hasSize(18);
        assertThat(detail.targets()).allSatisfy(t -> assertThat(t.found()).isTrue());
        // Constant queries (find + targets + 2 lookup kinds + items + evidence + retraction + creation) << 18 targets.
        assertThat(detailQueries).as("detail() query count must not scale with target count").isLessThanOrEqualTo(12);

        s.ctx().spy().clear();
        ListPage page = reads.list(new Query(s.projectId(), null, null, null, null, null, null, 20, null));
        int listQueries = s.ctx().spy().statements().size();
        assertThat(page.rows()).anySatisfy(row -> assertThat(row.targets()).hasSize(18));
        assertThat(listQueries).as("list() query count must not scale with target count").isLessThanOrEqualTo(12);

        s.ctx().spy().clear();
        PageModel screen = screens.verification(recorded.id());
        int screenQueries = s.ctx().spy().statements().size();
        assertThat(screen.attributes()).containsKey("sameTarget");
        // Previously 18 targets * ~6 queries/target (>100 queries); now constant bounded batch queries.
        assertThat(screenQueries).as("VerificationScreens.verification() must not loop per target")
                .isLessThanOrEqualTo(20);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8789")
    @Test
    @DisplayName("VerificationReadService.forTarget resolves the latest standing verification even after more than 200 newer retracted records")
    void forTargetResolvesStandingVerificationBeyondTwoHundredRetractions(Scenario s) {
        String taskId = s.newTask("Task many retracts").id();
        RecordVerificationResult standing = s.bean(RecordVerificationService.class).recordVerification(
                Scenario.AUTHOR,
                new RecordVerificationCommand(Scenario.uuid(), s.projectId(), List.of(new TargetInput("task", taskId)),
                        "Initial passing verification",
                        List.of(new ItemInput("core", "run", "ok", "ok", "PASS")),
                        "PASS", Scenario.REASON, null, "pg18", List.of()));

        // Insert 205 newer retracted passes directly so standing is strictly outside recent(..., 200).
        VerificationRepository verifications = s.bean(VerificationRepository.class);
        HistoryRepository history = s.bean(HistoryRepository.class);
        IdAllocator ids = s.bean(IdAllocator.class);
        Instant base = s.ctx().clock().instant().plusSeconds(10);
        s.ctx().tx(() -> {
            for (int i = 1; i <= 205; i++) {
                long verNo = 1000L + i;
                String verId = s.code() + "-VER-" + verNo;
                Instant at = base.plusSeconds(i);
                verifications.insert(
                        new Stored(verId, s.projectId(), verNo, VerificationVerdict.PASS, "retracted run", "pg18",
                                at, at, Scenario.AUTHOR),
                        List.of(new Target(DeliverableTarget.TASK, taskId)),
                        List.of(new Item(1, "x", "run", "ok", "ok", CheckOutcome.PASS)),
                        List.of());
                long createHid = ids.next(Counter.HISTORY);
                history.insert(new HistoryEntry(createHid, at, AuthorId.of(Scenario.AUTHOR), "ledger_author",
                        ActorAssurance.DECLARED, HistoryEntity.VERIFICATION, verId, HistoryOp.CREATE, null, null,
                        JsonDocument.EMPTY_OBJECT, null, "seed verification", null, null, null,
                        new OperationKey(UUID.randomUUID().toString()), null, null, null, s.projectId()));
                long retractHid = ids.next(Counter.HISTORY);
                history.insert(new HistoryEntry(retractHid, at.plusMillis(1), AuthorId.of(Scenario.AUTHOR),
                        "ledger_author", ActorAssurance.DECLARED, HistoryEntity.VERIFICATION, verId,
                        HistoryOp.CORRECT, null, null, JsonDocument.EMPTY_OBJECT, null,
                        "retracted verification record", null, null, createHid,
                        new OperationKey(UUID.randomUUID().toString()), null, null, null, s.projectId()));
                verifications.insertRetraction(new Retraction(verId, retractHid, "retracted verification record",
                        Scenario.AUTHOR, at.plusMillis(1)));
            }
            return Boolean.TRUE;
        });

        ForTarget state = s.bean(VerificationReadService.class).forTarget(HistoryEntity.TASK, taskId, s.projectId(), 5);
        assertThat(state.latest()).isNotNull();
        assertThat(state.latest().id()).isEqualTo(standing.id());
        assertThat(state.latest().result()).isEqualTo("PASS");
        assertThat(state.total()).isEqualTo(206L);
    }
}
