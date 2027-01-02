// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.domain.context.ToolScope;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.model.Attachment;
import org.veridger.domain.value.AuthorId;

/** What the operations of a batch read once, and what each of them still checks. */
@VeridgerKind("INT")
@LedgerServiceTest
class BatchReadsTest {

    private static final Pattern INSERT_ISSUE = Pattern.compile("(?is)^\\s*insert\\s+into\\s+\"?issue\"?[\\s(].*");

    /** How often a batch of {@code each} creations, relations and deliverables reads the host key and the code lists. */
    private static List<Long> readsOfABatch(Scenario s, int each) {
        List<BatchOpInput> ops = new ArrayList<>();
        for (int i = 0; i < each; i++) {
            String first = s.newIssue("first " + i).id();
            String second = s.newIssue("second " + i).id();
            ops.add(BatchOpInput.Save.of("issue", Fields.of(s.issueFields("made " + i)), Scenario.REASON, null, null));
            ops.add(new BatchOpInput.Link("same_family", first, second, Scenario.REASON, null));
            ops.add(new BatchOpInput.RecordDeliverable("issue", first, "code_change", "change-" + i, Scenario.REASON,
                    null, "the change", null, null, null, null, attachmentOfTheAuthor(s), null, null));
        }
        s.ctx().spy().clear();
        assertThat(s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), ops).results()).hasSize(ops.size());
        List<String> statements = s.ctx().spy().statements();
        return List.of(statements.stream().filter(sql -> sql.contains("FROM host_key")).count(),
                statements.stream().filter(sql -> sql.contains("FROM common_code")).count());
    }

    /** A new deliverable of an issue needs an attachment of the writing author. */
    private static String attachmentOfTheAuthor(Scenario s) {
        String id = Scenario.uuid();
        s.ctx().tx(() -> {
            s.bean(AttachmentRepository.class)
                    .insert(new Attachment(id, AuthorId.of(Scenario.AUTHOR), s.ctx().clock().instant()));
            return Boolean.TRUE;
        });
        return id;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10763")
    @Test
    @DisplayName("a batch reads the host key and the code lists as often for many operations as for few")
    void theKeyAndTheCodeListsAreReadOnceForTheBatch(Scenario s) {
        List<Long> few = readsOfABatch(s, 1);
        assertThat(few).allSatisfy(count -> assertThat(count).isPositive());
        assertThat(readsOfABatch(s, 4)).isEqualTo(few);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10764")
    @Test
    @DisplayName("an operation whose proof fails in the middle of a batch rolls all of the batch back")
    void everyOperationIsProvenAgain(Scenario s) {
        String author = s.actorWith("issue");
        String batchId = UUID.randomUUID().toString();
        String digest = "a".repeat(64);
        String token = s.ctx().keys().token(author, "ledger_batch", batchId, digest, s.ctx().clock().instant());
        List<BatchOpInput> ops = List.of(
                BatchOpInput.Save.of("issue", Fields.of(s.issueFields("one")), Scenario.REASON, null, null),
                BatchOpInput.Save.of("issue", Fields.of(s.issueFields("two")), Scenario.REASON, null, null));
        LedgerException late;
        Instant before = s.ctx().clock().instant();
        Thread writer = Thread.currentThread();
        // the token runs out once the first operation has written its issue: the proof of the second one must say so
        s.ctx().spy().watch(sql -> {
            if (Thread.currentThread() == writer && INSERT_ISSUE.matcher(sql).matches()) {
                s.ctx().clock().advance(Duration.ofDays(1));
            }
        });
        try {
            late = Expect.failure(() -> ScopedValue.where(ToolScope.TOOL_NAME, "ledger_batch")
                    .where(ToolScope.ARGUMENTS_DIGEST, digest)
                    .run(() -> s.bean(BatchService.class).batch(token, batchId, ops)),
                    TrustCode.ATTESTATION_TIME_WINDOW);
        } finally {
            s.ctx().spy().watch(_ -> {
            });
            s.ctx().clock().set(before);
        }
        assertThat(late.details()).containsAllEntriesOf(Map.of("op_index", List.of("2")));
        assertThat(s.issueCountInProject()).isZero();
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM history WHERE author_id = ?").param(author).query(Long.class)
                .single()).isZero();
        assertThat(s.requestReceiptCountForKey(batchId)).isZero();
    }
}
