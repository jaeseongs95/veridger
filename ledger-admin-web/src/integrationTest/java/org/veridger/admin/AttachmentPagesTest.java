// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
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
import org.veridger.admin.support.FullAdminTest;
import org.veridger.admin.support.Page;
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
 * ATA-023: the history page offers an attachment of a history row. A text attachment is given as its text; any other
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
                    "shown", shown(browser, "/storageShown")), csrf))
                .andExpect(status().is3xxRedirection());
        assertThat(storages.current(earlier, 0).orElseThrow().storageDirectory()).isNull();
        try {
            browser.perform(browser.form("/attachments/storage", Form.of("directory", ALTERNATE.toString(),
                    "shown", shown(browser, "/storageShown")), csrf))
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
                    "shown", shown(browser, "/storageShown")), csrf))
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
                    "shown", shown(browser, "/limitShown")), csrf))
                    .andExpect(status().is3xxRedirection());
            assertThat(uploadPolicy.manifestLimitKiB()).isEqualTo(10_240);
            Page page = browser.page("/attachments");
            assertThat(page.at("/manifestLimit").asInt()).isEqualTo(10_240);
            assertThat(page.at("/maxManifestLimit").asInt()).isEqualTo(10_240);
            browser.perform(browser.form("/attachments/upload-limit", Form.of("manifestLimit", "10241",
                    "shown", shown(browser, "/limitShown")), csrf))
                    .andExpect(status().is3xxRedirection());
            assertThat(uploadPolicy.manifestLimitKiB()).isEqualTo(10_240);
            browser.perform(browser.form("/attachments/upload-limit", Form.of("manifestLimit", "0",
                    "shown", shown(browser, "/limitShown")), csrf))
                    .andExpect(status().is3xxRedirection());
            assertThat(uploadPolicy.manifestLimitKiB()).isEqualTo(10_240);
        } finally {
            browser.perform(browser.form("/attachments/upload-limit", Form.of("manifestLimit", "256",
                    "shown", shown(browser, "/limitShown")), csrf))
                    .andExpect(status().is3xxRedirection());
        }
    }

    /** The fingerprint of the value that the attachments page shows at {@code pointer}, as a form of the page sends it. */
    private static String shown(Browser browser, String pointer) throws Exception {
        return Objects.requireNonNull(browser.page("/attachments").text(pointer), pointer);
    }

    private static Page details(Browser browser, String attachment) throws Exception {
        return browser.page("/attachments/" + attachment + "/details");
    }

    /** The page and the file hold nothing of the places: no storage key, no folder, no key id. */
    private void assertNoPlaces(String text, String attachmentId) {
        // the text of a page is JSON, which writes a backslash of a path twice
        String plain = text.replace("\\\\", "\\");
        for (var file : files.ofAttachment(attachmentId)) {
            String storageKey = storages.current(attachmentId, file.seq()).orElseThrow().storageKey().hex();
            assertThat(plain).doesNotContain(storageKey);
        }
        assertThat(plain).doesNotContain(DIRECTORY.toString()).doesNotContain(KEY_DIRECTORY.toString())
                .doesNotContain(BASE.toString()).doesNotContain(KEY_ID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7571")
    @Test
    @DisplayName("DLM-15: the page of a deliverable is given the files of its attachment (name, facts; no text of several files) and no place; "
            + "the list of the deliverables is given the attachment without any file name, so it reads no file")
    void dlm15_deliverableAttachmentInline() throws Exception {
        String issue = seeds.issue(seeds.project(), "Evidence on the deliverable page");
        byte[] summary = "Verification <summary>".getBytes(StandardCharsets.UTF_8);
        byte[] report = {2, 4, 6};
        String attachment = seeds.bundle(List.of(new BundleFile("summary.txt", "text/plain", summary),
                new BundleFile("report.bin", "application/octet-stream", report)));
        long id = deliverables.recordDeliverable(Seeds.AUTHOR, RecordDeliverableCommand.of(UUID.randomUUID().toString(),
                "issue", issue, "document", "inline-evidence", Seeds.REASON, null, "Inline bundle",
                null, null, null, false, attachment)).deliverableId();
        Browser browser = Browser.signedIn(mvc);

        Page page = browser.page("/deliverables/" + id);
        Page list = browser.page("/deliverables?targetId=" + issue);

        assertThat(page.flag("/preview")).isTrue();
        assertThat(page.text("/attachment/id")).isEqualTo(attachment);
        assertThat(page.texts("/attachment/files", "/fileName")).containsExactly("summary.txt", "report.bin");
        assertThat(page.text("/attachment/files/0/text")).isEmpty();
        assertThat(view(browser, attachment, 0).text("/attachment/files/0/text")).isEqualTo("Verification <summary>");
        assertThat(page.texts("/attachment/files", "/sha256"))
                .containsExactly(Sha256.ofBytes(summary).hex(), Sha256.ofBytes(report).hex());
        assertThat(page.text("/deliverableDetail/deliverable/deliverableRef")).isEqualTo("inline-evidence");
        assertNoPlaces(page.everything(), attachment);
        assertThat(list.entry("/page/items", "/id", Long.toString(id)).path("attachmentId").asString()).isEqualTo(attachment);
        assertThat(list.everything()).doesNotContain("summary.txt", "report.bin");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7572")
    @Test
    @DisplayName("DLM-16: with attachments configured, the page of a deliverable whose attachment has no file is told that it is "
            + "unavailable and lists no file for its card")
    void dlm16_configuredAttachmentWithoutFile() throws Exception {
        String issue = seeds.issue(seeds.project(), "Evidence whose file is gone");
        String attachment = seeds.archivedAttachment();
        long id = deliverables.recordDeliverable(Seeds.AUTHOR, RecordDeliverableCommand.of(UUID.randomUUID().toString(),
                "issue", issue, "document", "gone-evidence", Seeds.REASON, null, "Gone", null, null, null, false,
                attachment)).deliverableId();
        Browser browser = Browser.signedIn(mvc);

        Page page = browser.page("/deliverables/" + id);

        assertThat(page.text("/attachment/state")).isEqualTo("UNAVAILABLE");
        assertThat(page.at("/attachedFiles").path(attachment).size()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7573")
    @Test
    void deliverableCardDownloadsEveryArchivedFile() throws Exception {
        String issue = seeds.issue(seeds.project(), "Evidence on the issue detail");
        byte[] summary = "Verification summary".getBytes(StandardCharsets.UTF_8);
        byte[] report = {1, 3, 5, 7};
        String attachment = seeds.bundle(List.of(new BundleFile("summary.txt", "text/plain", summary),
                new BundleFile("report.bin", "application/octet-stream", report)));
        deliverables.recordDeliverable(Seeds.AUTHOR, RecordDeliverableCommand.of(UUID.randomUUID().toString(),
                "issue", issue, "document", "details-evidence", Seeds.REASON, null, "Archived bundle",
                null, null, null, false, attachment));

        Browser browser = Browser.signedIn(mvc);
        Page page = browser.page("/issues/" + issue);
        String download = "/attachments/" + attachment + "/download?seq=";
        assertThat(page.texts("/attachedFiles/" + attachment, "/fileName")).containsExactly("summary.txt", "report.bin");
        assertThat(page.texts("/attachedFiles/" + attachment, "/seq")).containsExactly("0", "1");
        assertNoPlaces(page.everything(), attachment);
        assertThat(browser.perform(browser.get(download + "0")).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsByteArray()).isEqualTo(summary);
        assertThat(browser.perform(browser.get(download + "1")).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsByteArray()).isEqualTo(report);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7574")
    @Test
    @DisplayName("ata023_textAttachment: the history gives the attachment without its content; the details give the text as it was "
            + "recorded, with its name, type, size, SHA-256, uploader and time")
    void ata023_textAttachment() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "issue with a report");
        String body = "<script>alert(1)</script> & \"quoted\" <b>bold</b>";
        String attachment = seeds.attachment("report.txt", "text/plain", body.getBytes(StandardCharsets.UTF_8));
        seeds.disputeWithAttachment(issue, attachment);
        Browser browser = Browser.signedIn(mvc);

        Page list = browser.page("/history?project=" + project.project());
        assertThat(list.entry("/page/items", "/attachmentId", attachment).path("attachmentId").asString()).isEqualTo(attachment);
        assertThat(list.everything()).doesNotContain("report.txt", "alert(1)");
        Page page = details(browser, attachment);

        assertThat(page.component()).isEqualTo("attachment-details-page");
        assertThat(page.text("/attachment/files/0/state")).isEqualTo("TEXT");
        assertThat(page.text("/attachment/files/0/text")).isEqualTo(body);
        assertThat(page.text("/attachment/files/0/fileName")).isEqualTo("report.txt");
        assertThat(page.text("/attachment/files/0/mediaType")).isEqualTo("text/plain");
        assertThat(page.at("/attachment/files/0/sizeBytes").asInt()).isEqualTo(body.length());
        assertThat(page.text("/attachment/files/0/sha256"))
                .isEqualTo(Sha256.ofBytes(body.getBytes(StandardCharsets.UTF_8)).hex());
        assertThat(page.text("/attachment/uploadedBy")).isEqualTo(Seeds.AUTHOR);
        assertThat(page.text("/attachment/uploadedAt")).isNotBlank();
        String download = "/attachments/" + attachment + "/download";
        assertThat(browser.perform(browser.get(download)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsByteArray()).isEqualTo(body.getBytes(StandardCharsets.UTF_8));
        assertNoPlaces(page.everything(), attachment);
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

        Page page = details(browser, attachment);

        assertThat(page.text("/attachment/files/0/text")).isEqualTo("x".repeat(262_144));
        assertThat(page.flag("/attachment/files/0/truncated")).isTrue();
        Page withoutPreview = browser.page("/attachments/" + attachment + "/details?preview=false");
        assertThat(withoutPreview.at("/preview").asBoolean(true)).isFalse();
        assertThat(withoutPreview.text("/attachment/files/0/fileName")).isEqualTo("long.txt");
        assertThat(withoutPreview.everything()).doesNotContain("x".repeat(128));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7576")
    @Test
    @DisplayName("ata023_nonTextIsADownload: a binary attachment is offered as a download; the download streams the same bytes with attachment and application/octet-stream, and no path")
    void ata023_nonTextIsADownload() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "issue with a pdf");
        byte[] body = new byte[300_000];
        new Random(7).nextBytes(body);
        String attachment = seeds.attachment("보고서 1.pdf", "application/pdf", body);
        seeds.disputeWithAttachment(issue, attachment);
        Browser browser = Browser.signedIn(mvc);

        Page page = details(browser, attachment);
        MockHttpServletResponse download = browser.perform(browser.get("/attachments/" + attachment + "/download"))
                .andExpect(status().isOk()).andReturn().getResponse();

        assertThat(page.text("/attachment/files/0/state")).isEqualTo("DOWNLOAD");
        assertThat(page.text("/attachment/files/0/text")).isEmpty();
        assertNoPlaces(page.everything(), attachment);
        assertThat(download.getContentAsByteArray()).isEqualTo(body);
        assertThat(download.getContentType()).isEqualTo("application/octet-stream");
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

        Page page = details(browser, attachment);

        assertThat(page.text("/attachment/files/0/state")).isEqualTo("DOWNLOAD");
        assertThat(page.text("/attachment/files/0/text")).isEmpty();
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
        Page unknown = details(owner, id);
        assertThat(unknown.text("/attachment/state")).isEqualTo("NOT_FOUND");
        assertThat(unknown.at("/attachment/files").size()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10322")
    @Test
    @DisplayName("The viewer of an attached file is given Markdown and any readable text as recorded, an image under its image type, "
            + "and says when a format has no view")
    void theViewerGivesEachFileInItsWay() throws Exception {
        seeds.project();
        byte[] pixels = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
        String attachment = seeds.bundle(List.of(
                new BundleFile("notes.md", "application/octet-stream", "# Result\n<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8)),
                new BundleFile("build.log", "application/octet-stream", "line <b>1</b>\n\u001b[32mdone".getBytes(StandardCharsets.UTF_8)),
                new BundleFile("screen.png", "image/png", pixels),
                new BundleFile("trace.bin", "application/octet-stream", new byte[] {1, 2, 3}),
                new BundleFile("page.html", "text/html", "<h1>raw</h1>".getBytes(StandardCharsets.UTF_8))));
        Browser browser = Browser.signedIn(mvc);

        Page markdown = view(browser, attachment, 0);
        assertThat(markdown.component()).isEqualTo("attachment-viewer-page");
        assertThat(markdown.text("/attachment/files/0/fileName")).isEqualTo("notes.md");
        assertThat(markdown.text("/attachment/files/0/state")).isEqualTo("TEXT");
        assertThat(markdown.text("/attachment/files/0/text")).isEqualTo("# Result\n<script>alert(1)</script>");
        Page log = view(browser, attachment, 1);
        assertThat(log.text("/attachment/files/0/state")).isEqualTo("TEXT");
        assertThat(log.text("/attachment/files/0/text")).startsWith("line <b>1</b>\n");
        assertThat(view(browser, attachment, 2).text("/attachment/files/0/state")).isEqualTo("IMAGE");
        Page binary = view(browser, attachment, 3);
        assertThat(binary.text("/attachment/files/0/state")).isEqualTo("DOWNLOAD");
        assertThat(binary.at("/attachment/files/0/seq").asInt()).isEqualTo(3);
        Page html = view(browser, attachment, 4);
        assertThat(html.text("/attachment/files/0/state")).isEqualTo("TEXT");
        assertThat(html.text("/attachment/files/0/text")).isEqualTo("<h1>raw</h1>");
        assertThat(view(browser, attachment, 5).text("/attachment/state")).isEqualTo("NOT_FOUND");
        assertNoPlaces(markdown.everything(), attachment);

        MockHttpServletResponse image = browser.perform(browser.get("/attachments/" + attachment + "/image?seq=2"))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(image.getContentAsByteArray()).isEqualTo(pixels);
        assertThat(image.getContentType()).isEqualTo("image/png");
        browser.perform(browser.get("/attachments/" + attachment + "/image?seq=4")).andExpect(status().isNotFound());
        browser.perform(browser.get("/attachments/not-an-id/view")).andExpect(status().isNotFound());
    }

    private static Page view(Browser browser, String attachment, int seq) throws Exception {
        return browser.page("/attachments/" + attachment + "/view?seq=" + seq);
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

        Page page = details(browser, attachment);
        assertThat(page.texts("/attachment/files", "/fileName")).containsExactly("summary.md", "trace.bin");
        assertThat(page.texts("/attachment/files", "/mediaType")).containsExactly("text/markdown", "application/octet-stream");
        assertThat(page.texts("/attachment/files", "/seq")).containsExactly("0", "1");
        // the list of several files carries no text; the viewer of one has it
        assertThat(page.text("/attachment/files/0/text")).isEmpty();
        assertThat(view(browser, attachment, 0).text("/attachment/files/0/text")).startsWith("# Bundle Summary");
        assertNoPlaces(page.everything(), attachment);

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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10649")
    @Test
    @DisplayName("a request that carries the old partial header is answered with the whole details page and viewer page")
    void thePartialHeaderChangesNothing() throws Exception {
        seeds.project();
        String attachment = seeds.attachment("notes.txt", "text/plain", "notes".getBytes(StandardCharsets.UTF_8));
        Browser browser = Browser.signedIn(mvc);

        for (Map.Entry<String, String> address : Map.of("details", "attachment-details-page", "view", "attachment-viewer-page")
                .entrySet()) {
            Page page = Page.of(browser.perform(browser.get("/attachments/" + attachment + "/" + address.getKey())
                    .header("X-Veridger-Partial", "1")).andExpect(status().isOk()));
            assertThat(page.component()).isEqualTo(address.getValue());
        }
    }
}
