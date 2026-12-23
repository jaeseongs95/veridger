// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.Uploads;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LedgerException;
import org.springframework.test.context.TestPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * ATA-030: {@code attachment-budget-bytes} 4 KiB (and {@code max-file-bytes} 2 KiB, so that an upload of 2 KiB is under the file limit) with
 * kept attachments of 3 KiB. An upload that would pass the budget is refused with ARTIFACT_LIMIT and no row; what is kept is neither deleted nor
 * made unreadable.
 */
@VeridgerKind("INT")
@AttachmentContext
@TestPropertySource(properties = {"ledger.attachments.max-file-bytes=2KB", "ledger.attachments.attachment-budget-bytes=4KB"})
class AttachmentBudgetTest {

    private static final int KIB = 1024;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8010")
    @Test
    @DisplayName("ATA-030: with kept attachments of 3 KiB a begin of 2 KiB is refused with ARTIFACT_LIMIT and no row; the kept attachments still read and nothing is deleted; a begin of 1 KiB still fits")
    void ata030_theBudgetOfTheKeptAttachments(Scenario s) {
        String actor = s.actorWith("issue");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        List<byte[]> bodies = List.of(Uploads.body(KIB, 11), Uploads.body(KIB, 12), Uploads.body(KIB, 13));
        List<String> kept = bodies.stream().map(body -> Uploads.upload(flow, actor, body, 512).attachmentId()).toList();
        List<@Nullable String> stored = storedFiles(s, actor);
        assertThat(stored).containsExactlyInAnyOrderElementsOf(kept.stream().map(id -> id + "/0").toList());

        LedgerException refused = Expect.failure(() -> flow.begin(actor, Uploads.begin(Uploads.body(2 * KIB, 14))),
                ConflictCode.ARTIFACT_LIMIT);

        assertThat(refused.args()).anyMatch(arg -> arg.contains("kept attachments"));
        assertThat(refused.details().get("limit")).as("ATA-040: the detail names the limit").containsExactly("attachment-budget");
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM upload_staging WHERE owner = ? AND state = 'STAGING'").param(actor).query(Long.class).single()).as("no row").isZero();
        assertThat(storedFiles(s, actor)).as("nothing is deleted").containsExactlyInAnyOrderElementsOf(stored);
        for (int i = 0; i < kept.size(); i++) {
            assertThat(Uploads.readAll(flow, actor, kept.get(i), 300)).as("kept attachment %d still reads", i).isEqualTo(bodies.get(i));
        }
        assertThat(flow.begin(actor, Uploads.begin(Uploads.body(KIB, 15))).attachmentId())
                .as("3 KiB kept and 1 KiB declared is the budget")
                .isNotBlank();
    }

    /** The files of the attachments of the author, each as its attachment id and its number. */
    private static List<@Nullable String> storedFiles(Scenario s, String actor) {
        return s.ctx().jdbc().sql("SELECT a.id || '/' || f.seq FROM attachment a JOIN attachment_file f "
                + "ON f.attachment_id = a.id WHERE a.created_by = ?").param(actor).query(String.class).list();
    }
}
