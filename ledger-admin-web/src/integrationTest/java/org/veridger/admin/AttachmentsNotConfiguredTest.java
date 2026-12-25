// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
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
 * attachments do not exist, the attachments page says so, the history page still works and says that the content is not available,
 * and the download is 404.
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
    @DisplayName("ATD-07: without attachments the page keeps its title and the link to the deliverables and shows one warning "
            + "that names the setting and the installation guide; no summary, no settings card, no server note, no count")
    void atd07_notConfigured() throws Exception {
        Browser browser = Browser.signedIn(mvc);

        String page = browser.perform(browser.get("/attachments")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();

        assertThat(page).contains("<h1>Attachments</h1>", "href=\"/deliverables\"",
                "id=\"attachments-not-configured\" class=\"alert alert-warning\" role=\"status\"",
                "ledger.attachments.directory is not set", "See the installation guide")
                .doesNotContain("id=\"attachment-summary\"", "id=\"attachment-storage\"", "id=\"attachment-limit\"",
                        "id=\"attachments-commands\"", "id=\"attachments-counts\"", "<form method=\"post\" action=\"/attachments");
        String korean = browser.perform(browser.get("/attachments").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(korean).contains("<h1>첨부</h1>", "설정 방법은 설치 안내를 보세요.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7581")
    @Test
    @DisplayName("ata023_notConfigured: without the attachment settings the history row offers only the details dialog, the details show the metadata and a message instead of the content, and the download is 404")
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

        String page = browser.perform(browser.get("/history?project=" + project.project())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(page).contains("/attachments/" + id + "/details").doesNotContain("<pre")
                .doesNotContain("/attachments/" + id + "/download");

        String details = browser.perform(browser.get("/attachments/" + id + "/details")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(details).contains("report.txt", "Attachments are not configured on this installation")
                .doesNotContain("<pre").doesNotContain("/attachments/" + id + "/download");
        browser.perform(browser.get("/attachments/" + id + "/download")).andExpect(status().isNotFound());
    }
}
