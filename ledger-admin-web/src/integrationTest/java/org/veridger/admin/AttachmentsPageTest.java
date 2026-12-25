// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.SecureRandom;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.CopyButton;
import org.veridger.admin.support.MutableClock;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.AttachmentUploadPolicy;
import org.veridger.application.attachment.PrivateFiles;
import org.veridger.application.attachment.StorageKeys;
import org.veridger.database.repository.AttachmentStorageRepository;
import org.veridger.domain.value.StorageKey;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The attachments page ({@code /attachments}) of an installation with attachments and no other prepared place: it sets where new
 * uploads go and the size of the file list, and it no longer runs the attachment check when it is opened.
 */
@VeridgerKind("INT")
@AdminTest
class AttachmentsPageTest {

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
            return Files.createTempDirectory("ledger-admin-attachments");
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static String newKey() {
        AttachmentProperties properties = new AttachmentProperties(DIRECTORY, KEY_DIRECTORY, "placeholder",
                DataSize.ofMegabytes(64), DataSize.ofMegabytes(512), DataSize.ofGigabytes(10), 4, DataSize.ofMegabytes(64),
                Duration.ofMinutes(10), Duration.ofHours(24), Duration.ofMinutes(1));
        return new AttachmentKeys(properties, new PrivateFiles(), new SecureRandom()).create();
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private Seeds seeds;

    @Autowired
    private AttachmentStore store;

    @Autowired
    private AttachmentKeys keys;

    @Autowired
    private StorageKeys storageKeys;

    @Autowired
    private AttachmentStorageRepository storages;

    @Autowired
    private MutableClock clock;

    @Autowired
    private AttachmentUploadPolicy uploadPolicy;

    /** The page with every run of white space as one space, so that the markup is compared and not its line breaks. */
    private static String page(Browser browser, String language) throws Exception {
        return browser.perform(browser.get("/attachments").header(HttpHeaders.ACCEPT_LANGUAGE, language))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString().replaceAll("\\s+", " ");
    }

    /** The markup of the card of the page with this id (from its opening tag to the end of the section). */
    private static String card(String page, String id) {
        int start = page.indexOf("<section id=\"" + id + "\"");
        assertThat(start).as("the card " + id).isNotNegative();
        return page.substring(start, page.indexOf("</section>", start));
    }

    @BeforeEach
    void folders() {
        store.prepare();
    }

    private StorageKey keyOf(String attachmentId) {
        return storages.current(attachmentId, 0).orElseThrow().storageKey();
    }

    private static Path pathOf(StorageKey key) {
        return DIRECTORY.resolve(key.folder()).resolve(key.hex());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7582")
    @Test
    @DisplayName("ATD-01: opening the page runs no attachment check: with a missing attachment, an unreferenced one and a file "
            + "without a row, the page has no counts, no lists of ids, no failure of a check and no check result in its model, "
            + "and every file is left where it was")
    void atd01_openingThePageRunsNoCheck() throws Exception {
        Seeded project = seeds.project();
        String gone = seeds.attachment("gone.txt", "text/plain", "removed".getBytes(StandardCharsets.UTF_8));
        String loose = seeds.attachment("loose.txt", "text/plain", "no row".getBytes(StandardCharsets.UTF_8));
        seeds.disputeWithAttachment(seeds.issue(project, "issue of a missing file"), gone);
        StorageKey goneKey = keyOf(gone);
        StorageKey orphan = storageKeys.next();
        store.rekey(keyOf(loose), KEY_ID, orphan, keys.create());
        Files.setLastModifiedTime(pathOf(orphan), FileTime.from(clock.instant().minus(Duration.ofHours(48))));
        store.remove(goneKey);
        Browser browser = Browser.signedIn(mvc);

        String page = browser.perform(browser.get("/attachments")).andExpect(status().isOk())
                .andExpect(model().attributeDoesNotExist("health")).andReturn().getResponse().getContentAsString();

        assertThat(page).doesNotContain("kpi-grid", "id=\"attachments-counts\"", "id=\"attachments-total\"",
                "id=\"attachments-orphans\"", "id=\"attachments-missing\"", "id=\"attachments-damaged\"",
                "id=\"attachments-unreferenced\"", "id=\"attachments-failed\"", gone, loose);
        assertThat(pathOf(orphan)).exists();
        assertThat(store.listQuarantined()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7583")
    @Test
    @DisplayName("ATD-02: an unauthenticated caller of the attachments page is sent to the sign-in")
    void atd02_thePageNeedsTheSignIn() throws Exception {
        Browser anonymous = new Browser(mvc);

        anonymous.perform(anonymous.get("/attachments")).andExpect(status().is3xxRedirection());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7584")
    @Test
    @DisplayName("ATD-03: the page has the title of its menu, a link to the deliverables, a read-only summary of the place and the "
            + "limit, a storage card that says there is no other prepared place (no select, no free text) and makes a new place "
            + "below the shown folder, a limit card with its unit and range, and the server commands as a closing note, in English "
            + "and in Korean")
    void atd03_layoutAndWording() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        int limit = uploadPolicy.manifestLimitKiB();
        String prefix = DIRECTORY.resolve("locations") + DIRECTORY.getFileSystem().getSeparator();

        String english = page(browser, "en");

        assertThat(english).contains("<h1>Attachments</h1>", "href=\"/deliverables\"", ">View deliverables<",
                "aria-labelledby=\"attachment-summary-heading\"", "id=\"attachment-current-path\">" + DIRECTORY + "<",
                "id=\"attachment-current-limit\">" + limit + " KiB<")
                .doesNotContain("<datalist", "Attachment check", "id=\"attachments-not-configured\"");
        assertThat(CopyButton.of(english)).as("the copy button of the storage location")
                .containsExactly(new CopyButton(CopyButton.LOOK, DIRECTORY.toString(), "Copy the storage location path", "Copy"));
        String storage = card(english, "attachment-storage");
        assertThat(storage).contains("aria-labelledby=\"attachment-storage-heading\"",
                "id=\"attachment-storage-no-other\"", "There is no other prepared location. Create a new location below.",
                "id=\"attachment-storage-prefix\" class=\"input-group-text\">" + prefix + "<",
                "name=\"name\" type=\"text\" required maxlength=\"63\" autocomplete=\"off\"", "spellcheck=\"false\"",
                "pattern=\"[a-z0-9][a-z0-9_\\-]{0,62}\"",
                "aria-describedby=\"attachment-storage-prefix attachment-storage-new-rule attachment-storage-new-help\"",
                "Lower-case letters, digits, underscores and hyphens, up to 63 characters.",
                "Attachments already stored stay where they are; a changed location applies from the next upload.")
                .doesNotContain("id=\"attachment-storage-path\"", "aria-invalid", "role=\"alert\"", "role=\"status\"");
        String limitCard = card(english, "attachment-limit");
        assertThat(limitCard).contains("File list size limit (KiB)", "value=\"" + limit + "\"", "min=\"16\"", "max=\"10240\"",
                ">KiB<", "Allowed range: 16–10240 KiB.", "class=\"secondary\">Save limit<",
                "aria-describedby=\"attachment-limit-range attachment-limit-help\"").doesNotContain("aria-invalid");
        assertThat(english).contains("id=\"attachments-commands\"", "<code>ledger-cli attachments-check</code>",
                "<code>ledger-cli attachments-check --purge-orphans</code>", "This page does not move or delete files.");
        assertThat(english.indexOf("id=\"attachment-summary\"")).isLessThan(english.indexOf("id=\"attachment-storage\""));
        assertThat(english.indexOf("id=\"attachment-storage\"")).isLessThan(english.indexOf("id=\"attachment-limit\""));
        assertThat(english.indexOf("id=\"attachment-limit\"")).isLessThan(english.indexOf("id=\"attachments-commands\""));

        String korean = page(browser, "ko");
        assertThat(korean).contains("<h1>첨부</h1>", "산출물 보기", "현재 설정", "새 업로드 저장 위치", "파일 목록 크기 한도 (KiB)",
                "다른 준비된 위치가 없습니다. 아래에서 새 위치를 만드세요.", "허용 범위: 16–10240 KiB", "한도 저장",
                "이 화면은 파일을 옮기거나 지우지 않습니다.").doesNotContain("첨부 점검");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7585")
    @Test
    @DisplayName("ATD-04: a refused name of a new place is shown again in its input, marked invalid and tied to the alert, which "
            + "is in the block of the new place between its heading and its input (role alert, not status); the limit card shows "
            + "nothing; the next load shows neither")
    void atd04_refusedNameIsKept() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");

        browser.perform(browser.form("/attachments/storage/new", Form.of("name", "Bad Name",
                    "shown", browser.shown("/attachments", "/attachments/storage/new")), csrf))
                .andExpect(status().is3xxRedirection());
        String refused = page(browser, "en");

        String storage = card(refused, "attachment-storage");
        assertThat(storage).contains("id=\"attachment-storage-new-message\" class=\"alert alert-warning\" role=\"alert\"",
                "Use a plain name of lower-case letters", "value=\"Bad Name\"", "aria-invalid=\"true\"",
                "aria-describedby=\"attachment-storage-new-message attachment-storage-prefix")
                .doesNotContain("id=\"attachment-storage-select-message\"");
        int message = storage.indexOf("id=\"attachment-storage-new-message\"");
        assertThat(message).as("below the heading of the new place")
                .isGreaterThan(storage.indexOf("id=\"attachment-storage-new-heading\""));
        assertThat(message).as("above the name input").isLessThan(storage.indexOf("id=\"attachment-storage-name\""));
        assertThat(card(refused, "attachment-limit")).doesNotContain("class=\"alert");
        String again = page(browser, "en");
        assertThat(card(again, "attachment-storage")).doesNotContain("-message\"", "Bad Name",
                "aria-invalid");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7586")
    @Test
    @DisplayName("ATD-05: a refused limit is shown again in its input, marked invalid and tied to the alert of the limit card; a "
            + "saved limit is a status in the limit card, the input and the summary show it, and nothing is marked invalid")
    void atd05_limitResultsInTheirCard() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");
        int before = uploadPolicy.manifestLimitKiB();
        try {
            browser.perform(browser.form("/attachments/upload-limit", Form.of("manifestLimit", "10241",
                    "shown", browser.shown("/attachments", "/attachments/upload-limit")), csrf))
                    .andExpect(status().is3xxRedirection());
            String refused = page(browser, "en");
            String limitCard = card(refused, "attachment-limit");
            assertThat(limitCard).contains("id=\"attachment-limit-message\" class=\"alert alert-warning\" role=\"alert\"",
                    "Enter a file list size limit from 16 to 10240 KiB.", "value=\"10241\"", "aria-invalid=\"true\"",
                    "aria-describedby=\"attachment-limit-message attachment-limit-range attachment-limit-help\"");
            assertThat(card(refused, "attachment-storage")).doesNotContain("class=\"alert");
            assertThat(uploadPolicy.manifestLimitKiB()).isEqualTo(before);
            assertThat(card(page(browser, "ko"), "attachment-limit")).as("the range is written the same way in both sentences")
                    .contains("허용 범위: 16–10240 KiB.</p>").doesNotContain("16~10240");
            browser.perform(browser.form("/attachments/upload-limit", Form.of("manifestLimit", "10241",
                    "shown", browser.shown("/attachments", "/attachments/upload-limit")), csrf))
                    .andExpect(status().is3xxRedirection());
            assertThat(card(page(browser, "ko"), "attachment-limit"))
                    .contains("파일 목록 크기 한도는 16–10240 KiB로 입력해 주세요.").doesNotContain("16~10240");

            browser.perform(browser.form("/attachments/upload-limit", Form.of("manifestLimit", "64",
                    "shown", browser.shown("/attachments", "/attachments/upload-limit")), csrf))
                    .andExpect(status().is3xxRedirection());
            String saved = page(browser, "en");
            assertThat(card(saved, "attachment-limit")).contains(
                    "id=\"attachment-limit-message\" class=\"alert alert-success\" role=\"status\"",
                    "The file list size limit was saved.", "value=\"64\"").doesNotContain("aria-invalid");
            assertThat(saved).contains("id=\"attachment-current-limit\">64 KiB<");
        } finally {
            browser.perform(browser.form("/attachments/upload-limit", Form.of("manifestLimit", Integer.toString(before),
                    "shown", browser.shown("/attachments", "/attachments/upload-limit")),
                    csrf)).andExpect(status().is3xxRedirection());
        }
    }
}
