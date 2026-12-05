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
import org.veridger.admin.support.MutableClock;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.PrivateFiles;
import org.veridger.application.attachment.StorageKeys;
import org.veridger.database.repository.AttachmentStorageRepository;
import org.veridger.domain.value.StorageKey;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.unit.DataSize;

/**
 * The attachments page ({@code /attachments}) of an installation with attachments and no other prepared place: it sets where new
 * uploads go and the size of the file list, and it no longer runs the attachment check when it is opened.
 */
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

    @Test
    @DisplayName("ATD-02: an unauthenticated caller of the attachments page is sent to the sign-in")
    void atd02_thePageNeedsTheSignIn() throws Exception {
        Browser anonymous = new Browser(mvc);

        anonymous.perform(anonymous.get("/attachments")).andExpect(status().is3xxRedirection());
    }
}
