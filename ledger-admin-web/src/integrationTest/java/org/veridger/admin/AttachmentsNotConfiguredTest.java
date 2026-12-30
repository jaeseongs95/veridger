// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.database.repository.AttachmentFileRepository;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.domain.model.Attachment;
import org.veridger.domain.model.AttachmentFile;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testplatform.database.TestSql;

/**
 * ATA-023 and ATD-07, the installation without attachments ({@code ledger.attachments.directory} is not set): the beans of the
 * attachments do not exist, the attachments page is told so, the history page still works and the details say that the content
 * is not available, and the download is 404.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class AttachmentsNotConfiguredTest {

    private final MockMvc mvc;

    private final Seeds seeds;

    private final AttachmentRepository attachments;
    private final TestSql jdbc;

    private final AttachmentFileRepository files;

    private final ApplicationContext context;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7580")
    @Test
    @DisplayName("ATD-07: without attachments the page is told that they are not configured and gets no place and no size limit, "
            + "in English and in Korean")
    void atd07_notConfigured() throws Exception {
        Browser browser = Browser.signedIn(mvc);

        for (String language : List.of("en", "ko")) {
            Page page = Page.of(browser.perform(browser.get("/attachments").header(HttpHeaders.ACCEPT_LANGUAGE, language))
                    .andExpect(status().isOk()));
            assertThat(page.component()).isEqualTo("attachments");
            assertThat(page.text("/app/locale")).isEqualTo(language);
            assertThat(page.at("/configured").isBoolean()).isTrue();
            assertThat(page.flag("/configured")).isFalse();
            for (String absent : List.of("/storagePath", "/storagePaths", "/storageShown", "/locationsPrefix", "/manifestLimit",
                    "/limitShown")) {
                assertThat(page.at(absent).isMissingNode()).as(absent).isTrue();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7581")
    @Test
    @DisplayName("ata023_notConfigured: without the attachment settings the history row keeps the id of its attachment and no "
            + "content, the details give the metadata and the state NOT_CONFIGURED instead of the content, and the download is 404")
    void ata023_notConfigured() throws Exception {
        assertThat(context.getBeanNamesForType(org.veridger.application.attachment.AttachmentStore.class)).isEmpty();
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "issue with an attachment row only");
        String id = UUID.randomUUID().toString();
        byte[] body = "report".getBytes(StandardCharsets.UTF_8);
        jdbc.inTransaction(() -> attachments.insert(new Attachment(id, AuthorId.of(Seeds.AUTHOR), Instant.parse("2026-11-15T00:00:00Z"))));
        jdbc.inTransaction(() -> files.insert(new AttachmentFile(id, 0, "report.txt", "text/plain", body.length, Sha256.ofBytes(body))));
        seeds.disputeWithAttachment(issue, id);
        Browser browser = Browser.signedIn(mvc);

        Page history = browser.page("/history?project=" + project.project());

        assertThat(history.entry("/page/items", "/attachmentId", id).path("attachmentId").asString()).isEqualTo(id);
        assertThat(history.everything()).doesNotContain("report.txt");

        Page details = browser.page("/attachments/" + id + "/details");

        assertThat(details.component()).isEqualTo("attachment-details-page");
        assertThat(details.text("/attachment/state")).isEqualTo("NOT_CONFIGURED");
        assertThat(details.text("/attachment/files/0/fileName")).isEqualTo("report.txt");
        assertThat(details.text("/attachment/files/0/state")).isEqualTo("NOT_CONFIGURED");
        assertThat(details.text("/attachment/files/0/text")).isEmpty();
        browser.perform(browser.get("/attachments/" + id + "/download")).andExpect(status().isNotFound());
    }
}
