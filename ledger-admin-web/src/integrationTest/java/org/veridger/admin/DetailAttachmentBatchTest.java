// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.database.repository.AttachmentFileRepository;

/**
 * Verifies that detail pages (issue, spec, task) batch-load deliverable and observed-case attachment metadata in one
 * repository query instead of triggering N+1 template lookups while the page is made.
 */
@VeridgerKind("INT")
@AdminServerTest
@RequiredArgsConstructor
class DetailAttachmentBatchTest {

    private final MockMvc mvc;

    private final Seeds seeds;

    private final AttachmentStore store;

    private final RecordDeliverableService deliverables;

    private final RecordCaseService cases;

    /** The spy of the context ({@link AdminServerTest}), which counts what it is asked. */
    private final AttachmentFileRepository fileRepository;

    @BeforeEach
    void prepareStore() {
        store.prepare();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7621")
    @Test
    @DisplayName("Issue, spec, and task detail pages render multiple deliverable/case attachments with one batched attachment_file query and zero N+1 lookups")
    void detailPagesBatchLoadAttachmentMetadata() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "issue with multiple deliverable and case attachments");
        String spec = seeds.spec(project, "spec with multiple deliverable attachments");
        String task = seeds.task(project, "task with multiple deliverable attachments");

        String attD1 = seeds.attachment("issue-deliv-1.txt", "text/plain", "d1".getBytes(StandardCharsets.UTF_8));
        String attD2 = seeds.attachment("issue-deliv-2.txt", "text/plain", "d2".getBytes(StandardCharsets.UTF_8));
        String attC1 = seeds.attachment("issue-case-1.txt", "text/plain", "c1".getBytes(StandardCharsets.UTF_8));
        String attC2 = seeds.attachment("issue-case-2.txt", "text/plain", "c2".getBytes(StandardCharsets.UTF_8));
        String attS1 = seeds.attachment("spec-deliv-1.txt", "text/plain", "s1".getBytes(StandardCharsets.UTF_8));
        String attS2 = seeds.attachment("spec-deliv-2.txt", "text/plain", "s2".getBytes(StandardCharsets.UTF_8));
        String attT1 = seeds.attachment("task-deliv-1.txt", "text/plain", "t1".getBytes(StandardCharsets.UTF_8));
        String attT2 = seeds.attachment("task-deliv-2.txt", "text/plain", "t2".getBytes(StandardCharsets.UTF_8));

        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(
                UUID.randomUUID().toString(), "issue", issue, "code_change", "ref-i1", Seeds.REASON, null,
                "first deliverable", null, null, null, false, attD1));
        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(
                UUID.randomUUID().toString(), "issue", issue, "code_change", "ref-i2", Seeds.REASON, null,
                "second deliverable", null, null, null, false, attD2));
        cases.recordCase(Seeds.AUTHOR, new RecordCaseCommand(
                UUID.randomUUID().toString(), issue, "first case", Seeds.REASON, null, null, null, attC1));
        cases.recordCase(Seeds.AUTHOR, new RecordCaseCommand(
                UUID.randomUUID().toString(), issue, "second case", Seeds.REASON, null, null, null, attC2));

        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(
                UUID.randomUUID().toString(), "spec", spec, "specification", "ref-s1", Seeds.REASON, null,
                "spec deliv 1", null, null, null, false, attS1));
        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(
                UUID.randomUUID().toString(), "spec", spec, "specification", "ref-s2", Seeds.REASON, null,
                "spec deliv 2", null, null, null, false, attS2));

        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(
                UUID.randomUUID().toString(), "task", task, "code_change", "ref-t1", Seeds.REASON, null,
                "task deliv 1", null, null, null, false, attT1));
        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(
                UUID.randomUUID().toString(), "task", task, "code_change", "ref-t2", Seeds.REASON, null,
                "task deliv 2", null, null, null, false, attT2));

        Browser browser = Browser.signedIn(mvc);

        clearInvocations(fileRepository);
        Page issuePage = browser.page("/issues/" + issue);
        assertThat(issuePage.text("/attachedFiles/" + attD1 + "/0/fileName")).isEqualTo("issue-deliv-1.txt");
        assertThat(issuePage.text("/attachedFiles/" + attD2 + "/0/fileName")).isEqualTo("issue-deliv-2.txt");
        assertThat(issuePage.text("/attachedFiles/" + attC1 + "/0/fileName")).isEqualTo("issue-case-1.txt");
        assertThat(issuePage.text("/attachedFiles/" + attC2 + "/0/fileName")).isEqualTo("issue-case-2.txt");
        verify(fileRepository, times(1)).ofAttachments(anyCollection());
        verify(fileRepository, never()).ofAttachment(anyString());

        clearInvocations(fileRepository);
        Page specPage = browser.page("/specs/detail?id=" + spec);
        assertThat(specPage.text("/attachedFiles/" + attS1 + "/0/fileName")).isEqualTo("spec-deliv-1.txt");
        assertThat(specPage.text("/attachedFiles/" + attS2 + "/0/fileName")).isEqualTo("spec-deliv-2.txt");
        verify(fileRepository, times(1)).ofAttachments(anyCollection());
        verify(fileRepository, never()).ofAttachment(anyString());

        clearInvocations(fileRepository);
        Page taskPage = browser.page("/tasks/detail?id=" + task);
        assertThat(taskPage.text("/attachedFiles/" + attT1 + "/0/fileName")).isEqualTo("task-deliv-1.txt");
        assertThat(taskPage.text("/attachedFiles/" + attT2 + "/0/fileName")).isEqualTo("task-deliv-2.txt");
        verify(fileRepository, times(1)).ofAttachments(anyCollection());
        verify(fileRepository, never()).ofAttachment(anyString());
    }
}
