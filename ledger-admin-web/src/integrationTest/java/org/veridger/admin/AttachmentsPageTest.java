// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.MutableClock;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.AttachmentUploadPolicy;
import org.veridger.application.attachment.StorageKeys;
import org.veridger.database.repository.AttachmentStorageRepository;
import org.veridger.domain.value.StorageKey;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The attachments page ({@code /attachments}) of an installation with attachments and no other prepared place: it sets where new
 * uploads go and the size of the file list, and it no longer runs the attachment check when it is opened.
 */
@VeridgerKind("INT")
@AdminServerTest
@RequiredArgsConstructor
class AttachmentsPageTest {

    private final MockMvc mvc;

    private final AttachmentProperties properties;

    private final Seeds seeds;

    private final AttachmentStore store;

    private final AttachmentKeys keys;

    private final StorageKeys storageKeys;

    private final AttachmentStorageRepository storages;

    private final MutableClock clock;

    private final AttachmentUploadPolicy uploadPolicy;

    /** The attachments page in a language. */
    private static Page page(Browser browser, String language) throws Exception {
        return Page.of(browser.perform(browser.get("/attachments").header(HttpHeaders.ACCEPT_LANGUAGE, language))
                .andExpect(status().isOk()));
    }

    /** The fingerprint of the value that the page shows at {@code pointer}, as a form of the page sends it. */
    private static String shown(Browser browser, String pointer) throws Exception {
        return Objects.requireNonNull(browser.page("/attachments").text(pointer), pointer);
    }

    @BeforeEach
    void folders() {
        store.prepare();
    }

    private StorageKey keyOf(String attachmentId) {
        return storages.current(attachmentId, 0).orElseThrow().storageKey();
    }

    private Path directory() {
        return properties.directory();
    }

    private Path pathOf(StorageKey key) {
        return directory().resolve(key.folder()).resolve(key.hex());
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
        store.rekey(keyOf(loose), Objects.requireNonNull(properties.activeKeyId()), orphan, keys.create());
        Files.setLastModifiedTime(pathOf(orphan), FileTime.from(clock.instant().minus(Duration.ofHours(48))));
        store.remove(goneKey);
        Browser browser = Browser.signedIn(mvc);

        Page page = Page.of(browser.perform(browser.get("/attachments")).andExpect(status().isOk())
                .andExpect(model().attributeDoesNotExist("health")));

        assertThat(page.component()).isEqualTo("attachments");
        assertThat(page.at("/health").isMissingNode()).isTrue();
        assertThat(page.everything()).doesNotContain(gone, loose, orphan.hex());
        assertThat(pathOf(orphan)).exists();
        assertThat(store.listQuarantined()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7584")
    @Test
    @DisplayName("ATD-03: the page is given the storage location and the size limit in use, the range of the limit, the folder a new "
            + "place is made in and no other prepared place, in English and in Korean")
    void atd03_whatThePageIsTold() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        int limit = uploadPolicy.manifestLimitKiB();
        String prefix = directory().resolve("locations") + directory().getFileSystem().getSeparator();

        for (String language : List.of("en", "ko")) {
            Page page = page(browser, language);
            assertThat(page.component()).isEqualTo("attachments");
            assertThat(page.text("/app/locale")).isEqualTo(language);
            assertThat(page.flag("/configured")).isTrue();
            assertThat(page.text("/storagePath")).isEqualTo(directory().toString());
            assertThat(page.texts("/storagePaths", "")).containsExactly(directory().toString());
            assertThat(page.text("/locationsPrefix")).isEqualTo(prefix);
            assertThat(page.at("/manifestLimit").asInt()).isEqualTo(limit);
            assertThat(page.at("/minManifestLimit").asInt()).isEqualTo(16);
            assertThat(page.at("/maxManifestLimit").asInt()).isEqualTo(10_240);
            assertThat(page.text("/storageMessage")).isNull();
            assertThat(page.text("/uploadLimitSaved")).isNull();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7585")
    @Test
    @DisplayName("ATD-04: a refused name of a new place comes back to the page with the reason and the form that sent it; the limit "
            + "has no result; the next load has neither")
    void atd04_refusedNameIsKept() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");

        browser.perform(browser.form("/attachments/storage/new", Form.of("name", "Bad Name",
                    "shown", shown(browser, "/storageShown")), csrf))
                .andExpect(status().is3xxRedirection());
        Page refused = page(browser, "en");

        assertThat(refused.text("/storageMessage")).isEqualTo("attachments.storage.invalid_name");
        assertThat(refused.text("/storageForm")).isEqualTo("create");
        assertThat(refused.at("/storageSaved").asBoolean(true)).isFalse();
        assertThat(refused.text("/storageRejectedName")).isEqualTo("Bad Name");
        assertThat(refused.text("/uploadLimitSaved")).isNull();
        Page again = page(browser, "en");
        assertThat(again.text("/storageMessage")).isNull();
        assertThat(again.text("/storageRejectedName")).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7586")
    @Test
    @DisplayName("ATD-05: a refused limit comes back to the page as typed with the result not saved; a saved limit is told as saved "
            + "and is the limit of the page")
    void atd05_limitResults() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");
        int before = uploadPolicy.manifestLimitKiB();
        try {
            browser.perform(browser.form("/attachments/upload-limit", Form.of("manifestLimit", "10241",
                    "shown", shown(browser, "/limitShown")), csrf))
                    .andExpect(status().is3xxRedirection());
            Page refused = page(browser, "en");
            assertThat(refused.at("/uploadLimitSaved").asBoolean(true)).isFalse();
            assertThat(refused.at("/rejectedManifestLimit").asInt()).isEqualTo(10_241);
            assertThat(refused.text("/storageMessage")).isNull();
            assertThat(uploadPolicy.manifestLimitKiB()).isEqualTo(before);

            browser.perform(browser.form("/attachments/upload-limit", Form.of("manifestLimit", "64",
                    "shown", shown(browser, "/limitShown")), csrf))
                    .andExpect(status().is3xxRedirection());
            Page saved = page(browser, "en");
            assertThat(saved.flag("/uploadLimitSaved")).isTrue();
            assertThat(saved.at("/manifestLimit").asInt()).isEqualTo(64);
            assertThat(saved.text("/rejectedManifestLimit")).isNull();
        } finally {
            browser.perform(browser.form("/attachments/upload-limit", Form.of("manifestLimit", Integer.toString(before),
                    "shown", shown(browser, "/limitShown")),
                    csrf)).andExpect(status().is3xxRedirection());
        }
    }
}
