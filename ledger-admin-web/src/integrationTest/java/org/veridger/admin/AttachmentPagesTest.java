// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AttachmentFolders;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.CopyButton;
import org.veridger.admin.support.FullAdminTest;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.BundleFile;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.AttachmentUploadPolicy;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.database.repository.AttachmentFileRepository;
import org.veridger.database.repository.AttachmentStorageRepository;
import org.veridger.domain.value.Sha256;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * ATA-023: the history page shows an attachment of a history row. A text attachment is shown escaped and read only; any other
 * is offered as a download through the application. A storage key, a path or a key is in no page and in no header. The files are made
 * through the real upload flow (the five operations, each call signed for its tool), in folders of the test and with a key that
 * {@link AttachmentKeys#create()} made.
 */
@VeridgerKind("INT")
@FullAdminTest
@RequiredArgsConstructor
class AttachmentPagesTest extends AttachmentFolders {


    private final MockMvc mvc;

    private final Seeds seeds;

    private final AttachmentStore store;

    private final AttachmentUploadPolicy uploadPolicy;

    private final AttachmentFileRepository files;

    private final AttachmentStorageRepository storages;

    private final RecordDeliverableService deliverables;

    @BeforeEach
    void folders() {
        store.prepare();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7569")
    @Test
    void storageSelectionKeepsEarlierAttachmentsReadable() throws Exception {
        Files.createDirectories(ALTERNATE);
        seeds.project();
        byte[] before = {1, 2, 3};
        byte[] after = {4, 5, 6};
        String earlier = seeds.attachment("before.bin", "application/octet-stream", before);
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");
        browser.perform(browser.form("/attachments/storage", Form.of("directory", KEY_DIRECTORY.toString(),
                    "shown", browser.shown("/attachments", "/attachments/storage/new")), csrf))
                .andExpect(status().is3xxRedirection());
        assertThat(storages.current(earlier, 0).orElseThrow().storageDirectory()).isNull();
        try {
            browser.perform(browser.form("/attachments/storage", Form.of("directory", ALTERNATE.toString(),
                    "shown", browser.shown("/attachments", "/attachments/storage/new")), csrf))
                    .andExpect(status().is3xxRedirection());
            String recent = seeds.attachment("after.bin", "application/octet-stream", after);
            var storage = storages.current(recent, 0).orElseThrow();
            assertThat(storage.storageDirectory()).isEqualTo(ALTERNATE.toString());
            assertThat(store.at(storage.storageDirectory()).exists(storage.storageKey())).isTrue();
            assertThat(browser.perform(browser.get("/attachments/{id}/download", earlier)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsByteArray()).isEqualTo(before);
            assertThat(browser.perform(browser.get("/attachments/{id}/download", recent)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsByteArray()).isEqualTo(after);
        } finally {
            browser.perform(browser.form("/attachments/storage", Form.of("directory", DIRECTORY.toString(),
                    "shown", browser.shown("/attachments", "/attachments/storage/new")), csrf))
                    .andExpect(status().is3xxRedirection());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7570")
    @Test
    void uploadManifestLimitUsesTheOwnerFormAndRejectsInvalidValues() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");
        try {
            browser.perform(browser.form("/attachments/upload-limit", Form.of("manifestLimit", "10240",
                    "shown", browser.shown("/attachments", "/attachments/upload-limit")), csrf))
                    .andExpect(status().is3xxRedirection());
            assertThat(uploadPolicy.manifestLimitKiB()).isEqualTo(10_240);
            assertThat(browser.perform(browser.get("/attachments")).andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString()).contains("attachment-manifest-limit", "value=\"10240\"",
                    "max=\"10240\"");
            browser.perform(browser.form("/attachments/upload-limit", Form.of("manifestLimit", "10241",
                    "shown", browser.shown("/attachments", "/attachments/upload-limit")), csrf))
                    .andExpect(status().is3xxRedirection());
            assertThat(uploadPolicy.manifestLimitKiB()).isEqualTo(10_240);
            browser.perform(browser.form("/attachments/upload-limit", Form.of("manifestLimit", "0",
                    "shown", browser.shown("/attachments", "/attachments/upload-limit")), csrf))
                    .andExpect(status().is3xxRedirection());
            assertThat(uploadPolicy.manifestLimitKiB()).isEqualTo(10_240);
        } finally {
            browser.perform(browser.form("/attachments/upload-limit", Form.of("manifestLimit", "256",
                    "shown", browser.shown("/attachments", "/attachments/upload-limit")), csrf))
                    .andExpect(status().is3xxRedirection());
        }
    }

    private String history(Browser browser, Seeded project) throws Exception {
        return browser.perform(browser.get("/history?project=" + project.project())).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
    }

    private String details(Browser browser, String attachment) throws Exception {
        return browser.perform(browser.get("/attachments/" + attachment + "/details")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    /** The page and the file hold nothing of the places: no storage key, no folder, no key id. */
    private void assertNoPlaces(String text, String attachmentId) {
        for (var file : files.ofAttachment(attachmentId)) {
            String storageKey = storages.current(attachmentId, file.seq()).orElseThrow().storageKey().hex();
            assertThat(text).doesNotContain(storageKey);
        }
        assertThat(text).doesNotContain(DIRECTORY.toString()).doesNotContain(KEY_DIRECTORY.toString())
                .doesNotContain(BASE.toString()).doesNotContain(KEY_ID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7571")
    @Test
    @DisplayName("DLM-15: the page of a deliverable shows the files of its attachment in the page (text preview, file information, "
            + "a download per file) and no place; the list of the deliverables offers the attachment buttons without any file name, "
            + "so it reads no file")
    void dlm15_deliverableAttachmentInline() throws Exception {
        String issue = seeds.issue(seeds.project(), "Evidence on the deliverable page");
        byte[] summary = "Verification <summary>".getBytes(StandardCharsets.UTF_8);
        byte[] report = {2, 4, 6};
        String attachment = seeds.bundle(List.of(new BundleFile("summary.txt", "text/plain", summary),
                new BundleFile("report.bin", "application/octet-stream", report)));
        long id = deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(UUID.randomUUID().toString(),
                "issue", issue, "document", "inline-evidence", Seeds.REASON, null, "Inline bundle",
                null, null, null, false, attachment)).deliverableId();
        Browser browser = Browser.signedIn(mvc);

        String page = browser.perform(browser.get("/deliverables/" + id)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        String list = browser.perform(browser.get("/deliverables?targetId=" + issue)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();

        String download = "/attachments/" + attachment + "/download?seq=";
        assertThat(page).contains("id=\"deliverable-attachment\"", "data-attachment-content", "<h3>summary.txt</h3>",
                "<h3>report.bin</h3>", "Verification &lt;summary&gt;", "File information", download + "0", download + "1");
        assertNoPlaces(page, attachment);
        assertThat(CopyButton.of(page)).as("the copy buttons of the reference and of the SHA-256 look the same, and the name of "
                        + "each tells what it copies")
                .containsExactlyInAnyOrder(
                        new CopyButton(CopyButton.LOOK, "inline-evidence", "Copy: inline-evidence", "Copy"),
                        new CopyButton(CopyButton.LOOK, Sha256.ofBytes(summary).hex(), "Copy SHA-256 for summary.txt", "Copy"),
                        new CopyButton(CopyButton.LOOK, Sha256.ofBytes(report).hex(), "Copy SHA-256 for report.bin", "Copy"));
        assertThat(list).contains("data-attachment-url=\"/attachments/" + attachment + "/details\"")
                .doesNotContain("summary.txt", "report.bin", "data-attachment-content");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7572")
    @Test
    @DisplayName("DLM-16: with attachments configured, a deliverable whose attachment has no file is said to be missing or damaged on "
            + "its card, with the check command, and in the attachment section; nothing says that attachments are not configured")
    void dlm16_configuredAttachmentWithoutFile() throws Exception {
        String issue = seeds.issue(seeds.project(), "Evidence whose file is gone");
        long id = deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(UUID.randomUUID().toString(),
                "issue", issue, "document", "gone-evidence", Seeds.REASON, null, "Gone", null, null, null, false,
                seeds.archivedAttachment())).deliverableId();
        Browser browser = Browser.signedIn(mvc);

        String page = browser.perform(browser.get("/deliverables/" + id)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();

        assertThat(page).contains("<span class=\"hint\">The file of this attachment is missing or damaged. Run the attachment "
                + "check (ledger-server-tool attachments-check) on the server.</span>",
                "class=\"alert alert-danger\">The file of this attachment is missing or damaged.")
                .doesNotContain("not configured");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7573")
    @Test
    void deliverableCardDownloadsEveryArchivedFile() throws Exception {
        String issue = seeds.issue(seeds.project(), "Evidence on the issue detail");
        byte[] summary = "Verification summary".getBytes(StandardCharsets.UTF_8);
        byte[] report = {1, 3, 5, 7};
        String attachment = seeds.bundle(List.of(new BundleFile("summary.txt", "text/plain", summary),
                new BundleFile("report.bin", "application/octet-stream", report)));
        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(UUID.randomUUID().toString(),
                "issue", issue, "document", "details-evidence", Seeds.REASON, null, "Archived bundle",
                null, null, null, false, attachment));

        Browser browser = Browser.signedIn(mvc);
        String page = browser.perform(browser.get("/issues/" + issue)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        String download = "/attachments/" + attachment + "/download?seq=";
        assertThat(page).contains("summary.txt", "report.bin", download + "0", download + "1");
        assertNoPlaces(page, attachment);
        assertThat(browser.perform(browser.get(download + "0")).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsByteArray()).isEqualTo(summary);
        assertThat(browser.perform(browser.get(download + "1")).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsByteArray()).isEqualTo(report);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7574")
    @Test
    @DisplayName("ata023_textAttachmentIsEscapedAndReadOnly: a text body with <script> appears only as escaped text in a pre element, with its name, type, size, SHA-256, uploader and time")
    void ata023_textAttachmentIsEscapedAndReadOnly() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "issue with a report");
        String body = "<script>alert(1)</script> & \"quoted\" <b>bold</b>";
        String attachment = seeds.attachment("report.txt", "text/plain", body.getBytes(StandardCharsets.UTF_8));
        seeds.disputeWithAttachment(issue, attachment);
        Browser browser = Browser.signedIn(mvc);

        String list = history(browser, project);
        assertThat(list).contains("modal-history-attachment", "/attachments/" + attachment + "/details",
                "/attachments/" + attachment + "/details?preview=false")
                .doesNotContain("attachment-row", "report.txt", "alert(1)");
        String page = details(browser, attachment);

        assertThat(page).as("direct navigation returns a full HTML document")
                .contains("<!DOCTYPE html>", "<html lang=", "<title>");
        String fragment = browser.perform(browser.get("/attachments/" + attachment + "/details")
                .header("X-Veridger-Partial", "1"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(fragment).as("partial request returns only the fragment")
                .contains("data-attachment-content").doesNotContain("<!DOCTYPE html>", "<title>");
        assertThat(page).contains("&lt;script&gt;alert(1)&lt;/script&gt; &amp; &quot;quoted&quot; &lt;b&gt;bold&lt;/b&gt;")
                .doesNotContain("<script>alert(1)</script>").doesNotContain("<b>bold</b>");
        assertThat(page).containsPattern("<pre[^>]*>&lt;script&gt;");
        assertThat(page).contains("report.txt", "text/plain", ">" + body.length() + "<",
                Sha256.ofBytes(body.getBytes(StandardCharsets.UTF_8)).hex(), Seeds.AUTHOR);
        // read only: nothing in the page edits the content
        assertThat(page).doesNotContain("<textarea").doesNotContain("contenteditable");
        String download = "/attachments/" + attachment + "/download";
        assertThat(page).contains("href=\"" + download + "\"");
        assertThat(browser.perform(browser.get(download)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsByteArray()).isEqualTo(body.getBytes(StandardCharsets.UTF_8));
        assertNoPlaces(page, attachment);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7575")
    @Test
    @DisplayName("ata023_longTextIsCutAtTheLimit: a text attachment over 256 KiB has a bounded preview loaded on demand")
    void ata023_longTextIsCutAtTheLimit() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "issue with a long report");
        String attachment = seeds.attachment("long.txt", "text/plain", "x".repeat(300_000).getBytes(StandardCharsets.UTF_8));
        seeds.disputeWithAttachment(issue, attachment);
        Browser browser = Browser.signedIn(mvc);

        String page = details(browser, attachment);

        assertThat(page).contains("x".repeat(262_144)).doesNotContain("x".repeat(262_145));
        String files = browser.perform(browser.get("/attachments/" + attachment + "/details?preview=false"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(files).contains("long.txt", "/attachments/" + attachment + "/download")
                .doesNotContain("<pre", "x".repeat(128), "File information");
        assertThat(page).contains("Only the first 256 KiB are shown.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7576")
    @Test
    @DisplayName("ata023_nonTextIsADownload: a binary attachment is offered as a download; the download streams the same bytes with attachment, nosniff and application/octet-stream, and no path")
    void ata023_nonTextIsADownload() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "issue with a pdf");
        byte[] body = new byte[300_000];
        new Random(7).nextBytes(body);
        String attachment = seeds.attachment("보고서 1.pdf", "application/pdf", body);
        seeds.disputeWithAttachment(issue, attachment);
        Browser browser = Browser.signedIn(mvc);

        String page = details(browser, attachment);
        MockHttpServletResponse download = browser.perform(browser.get("/attachments/" + attachment + "/download"))
                .andExpect(status().isOk()).andReturn().getResponse();

        assertThat(page).contains("href=\"/attachments/" + attachment + "/download\"").doesNotContain("<pre");
        assertNoPlaces(page, attachment);
        assertThat(download.getContentAsByteArray()).isEqualTo(body);
        assertThat(download.getContentType()).isEqualTo("application/octet-stream");
        assertThat(download.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(download.getHeader(HttpHeaders.CONTENT_LENGTH)).isEqualTo(Integer.toString(body.length));
        String disposition = Objects.requireNonNull(download.getHeader(HttpHeaders.CONTENT_DISPOSITION));
        assertThat(disposition).startsWith("attachment;").contains("filename*=UTF-8''");
        assertThat(java.net.URLDecoder.decode(disposition.substring(disposition.indexOf("filename*=UTF-8''") + 17).replace("+", "%2B"),
                StandardCharsets.UTF_8)).isEqualTo("보고서 1.pdf");
        for (String name : download.getHeaderNames()) {
            for (String value : download.getHeaders(name)) {
                assertNoPlaces(value, attachment);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7577")
    @Test
    @DisplayName("ata023_textThatIsNotUtf8IsADownload: a text type whose bytes are not valid UTF-8 is not shown as text")
    void ata023_textThatIsNotUtf8IsADownload() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "issue with a latin1 report");
        String attachment = seeds.attachment("latin.txt", "text/plain", new byte[] {(byte) 0xff, (byte) 0xfe, 'a'});
        seeds.disputeWithAttachment(issue, attachment);
        Browser browser = Browser.signedIn(mvc);

        String page = details(browser, attachment);

        assertThat(page).doesNotContain("<pre").contains("/attachments/" + attachment + "/download");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7578")
    @Test
    @DisplayName("ata023_unknownAttachments: an unknown id and an id that is no id are 404")
    void ata023_unknownAttachments() throws Exception {
        String id = UUID.randomUUID().toString();

        Browser owner = Browser.signedIn(mvc);
        owner.perform(owner.get("/attachments/" + id + "/download")).andExpect(status().isNotFound());
        owner.perform(owner.get("/attachments/not-an-id/download")).andExpect(status().isNotFound());
        owner.perform(owner.get("/attachments/not-an-id/details")).andExpect(status().isNotFound());
        assertThat(details(owner, id)).contains("This attachment does not exist.").doesNotContain("data-attachment-file");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10322")
    @Test
    @DisplayName("The viewer of an attached file shows Markdown rendered with its source, any readable text escaped, an image under its image type, and says when a format has no view")
    void theViewerShowsEachFileInItsWay() throws Exception {
        byte[] pixels = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
        String attachment = seeds.bundle(List.of(
                new BundleFile("notes.md", "application/octet-stream", "# Result\n<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8)),
                new BundleFile("build.log", "application/octet-stream", "line <b>1</b>\n\u001b[32mdone".getBytes(StandardCharsets.UTF_8)),
                new BundleFile("screen.png", "image/png", pixels),
                new BundleFile("trace.bin", "application/octet-stream", new byte[] {1, 2, 3}),
                new BundleFile("page.html", "text/html", "<h1>raw</h1>".getBytes(StandardCharsets.UTF_8))));
        Browser browser = Browser.signedIn(mvc);

        assertThat(view(browser, attachment, 0)).contains("data-attachment-title=\"notes.md\"", "Result</h",
                "# Result\n&lt;script&gt;alert(1)&lt;/script&gt;</pre>").doesNotContain("<script>alert(1)");
        assertThat(view(browser, attachment, 1)).contains("line &lt;b&gt;1&lt;/b&gt;").doesNotContain("no view on the page");
        assertThat(view(browser, attachment, 2)).contains("src=\"/attachments/" + attachment + "/image?seq=2\" alt=\"screen.png\"");
        assertThat(view(browser, attachment, 3)).contains("no view on the page", "/attachments/" + attachment + "/download?seq=3");
        assertThat(view(browser, attachment, 4)).contains("&lt;h1&gt;raw&lt;/h1&gt;").doesNotContain("<h1>raw");
        assertThat(view(browser, attachment, 5)).contains("This attachment does not exist.");
        assertNoPlaces(view(browser, attachment, 0), attachment);
        assertThat(browser.perform(browser.get("/attachments/" + attachment + "/view?seq=0")).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString()).as("the page of the viewer").contains("<!DOCTYPE html>", "notes.md</h2>");

        MockHttpServletResponse image = browser.perform(browser.get("/attachments/" + attachment + "/image?seq=2"))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(image.getContentAsByteArray()).isEqualTo(pixels);
        assertThat(image.getContentType()).isEqualTo("image/png");
        assertThat(image.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        browser.perform(browser.get("/attachments/" + attachment + "/image?seq=4")).andExpect(status().isNotFound());
        browser.perform(browser.get("/attachments/not-an-id/view")).andExpect(status().isNotFound());
    }

    private static String view(Browser browser, String attachment, int seq) throws Exception {
        return browser.perform(browser.get("/attachments/" + attachment + "/view?seq=" + seq).header("X-Veridger-Partial", "1"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7579")
    @Test
    @DisplayName("ATA-044: history attachment details list all files from a bundle and downloads each by ?seq=N (default 0), returning 404 on invalid seq")
    void ata044_multiFileBundleRendersAndDownloadsBySeq() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "issue with a multi-file bundle");
        byte[] doc = "# Bundle Summary\nLine 2\n".getBytes(StandardCharsets.UTF_8);
        byte[] bin = new byte[1024];
        new Random(9).nextBytes(bin);
        String attachment = seeds.bundle(java.util.List.of(
                new BundleFile("summary.md", "text/markdown", doc),
                new BundleFile("trace.bin", "application/octet-stream", bin)));
        seeds.disputeWithAttachment(issue, attachment);
        Browser browser = Browser.signedIn(mvc);

        String page = details(browser, attachment);
        assertThat(page).contains("summary.md", "text/markdown", "# Bundle Summary",
                "trace.bin", "application/octet-stream",
                "/attachments/" + attachment + "/download?seq=0",
                "/attachments/" + attachment + "/download?seq=1");
        assertNoPlaces(page, attachment);

        MockHttpServletResponse d0 = browser.perform(browser.get("/attachments/" + attachment + "/download?seq=0"))
                .andExpect(status().isOk()).andReturn().getResponse();
        MockHttpServletResponse d1 = browser.perform(browser.get("/attachments/" + attachment + "/download?seq=1"))
                .andExpect(status().isOk()).andReturn().getResponse();
        MockHttpServletResponse dDefault = browser.perform(browser.get("/attachments/" + attachment + "/download"))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(d0.getContentAsByteArray()).isEqualTo(doc);
        assertThat(dDefault.getContentAsByteArray()).isEqualTo(doc);
        assertThat(d1.getContentAsByteArray()).isEqualTo(bin);

        browser.perform(browser.get("/attachments/" + attachment + "/download?seq=2")).andExpect(status().isNotFound());
        browser.perform(browser.get("/attachments/" + attachment + "/download?seq=-1")).andExpect(status().isNotFound());
    }
}
