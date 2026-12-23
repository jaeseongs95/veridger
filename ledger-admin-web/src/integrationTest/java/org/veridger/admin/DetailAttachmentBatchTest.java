// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.PrivateFiles;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.database.repository.AttachmentFileRepository;

/**
 * Verifies that detail pages (issue, spec, task) batch-load deliverable and observed-case attachment metadata in one
 * repository query instead of triggering N+1 template lookups during Thymeleaf rendering.
 */
@VeridgerKind("INT")
@AdminTest
class DetailAttachmentBatchTest {

    private static final Path BASE = base();
    private static final Path DIRECTORY = BASE.resolve("attachments");
    private static final Path KEY_DIRECTORY = BASE.resolve("keys");
    private static final String KEY_ID = newKey();

    @DynamicPropertySource
    static void attachments(DynamicPropertyRegistry registry) {
        registry.add("ledger.attachments.directory", DIRECTORY::toString);
        registry.add("ledger.attachments.key-directory", KEY_DIRECTORY::toString);
        registry.add("ledger.attachments.active-key-id", () -> KEY_ID);
    }

    private static Path base() {
        try {
            return Files.createTempDirectory("ledger-admin-batch-attachments");
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static String newKey() {
        AttachmentProperties properties = new AttachmentProperties(DIRECTORY, KEY_DIRECTORY, "placeholder",
                DataSize.ofMegabytes(64), DataSize.ofMegabytes(512), DataSize.ofGigabytes(10), 4,
                DataSize.ofMegabytes(64), Duration.ofMinutes(10), Duration.ofHours(24), Duration.ofMinutes(1));
        return new AttachmentKeys(properties, new PrivateFiles(), new SecureRandom()).create();
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private Seeds seeds;

    @Autowired
    private AttachmentStore store;

    @Autowired
    private RecordDeliverableService deliverables;

    @Autowired
    private RecordCaseService cases;

    @MockitoSpyBean
    private AttachmentFileRepository fileRepository;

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
        String issueHtml = browser.perform(browser.get("/issues/" + issue)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(issueHtml).contains("issue-deliv-1.txt", "issue-deliv-2.txt", "issue-case-1.txt", "issue-case-2.txt");
        verify(fileRepository, times(1)).ofAttachments(anyCollection());
        verify(fileRepository, never()).ofAttachment(anyString());

        clearInvocations(fileRepository);
        String specHtml = browser.perform(browser.get("/specs/detail").param("id", spec)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(specHtml).contains("spec-deliv-1.txt", "spec-deliv-2.txt");
        verify(fileRepository, times(1)).ofAttachments(anyCollection());
        verify(fileRepository, never()).ofAttachment(anyString());

        clearInvocations(fileRepository);
        String taskHtml = browser.perform(browser.get("/tasks/detail").param("id", task)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(taskHtml).contains("task-deliv-1.txt", "task-deliv-2.txt");
        verify(fileRepository, times(1)).ofAttachments(anyCollection());
        verify(fileRepository, never()).ofAttachment(anyString());
    }
}
