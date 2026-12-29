// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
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
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.AttachmentUploadPolicy;
import org.veridger.database.repository.AttachmentLocationRepository;
import org.veridger.database.repository.AttachmentStorageRepository;
import org.veridger.testing.TestOwners;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * the owner makes a place for new uploads on the attachments page by a name alone. The next upload (the real upload flow, in
 * this process, with no restart) is stored in the folder below {@code <attachment directory>/locations}, the earlier files stay where
 * they are and stay readable, and every refusal changes nothing.
 */
@VeridgerKind("INT")
@FullAdminTest
@RequiredArgsConstructor
class AttachmentLocationScreenTest extends AttachmentFolders {

    private final MockMvc mvc;

    private final Seeds seeds;

    private final AttachmentStore store;

    private final AttachmentLocationRepository locations;

    private final AttachmentStorageRepository storages;

    private final AttachmentUploadPolicy uploadPolicy;

    @BeforeEach
    void folders() {
        store.prepare();
    }

    /** The fingerprint of the value that the attachments page shows at {@code pointer}, as a form of the page sends it. */
    private static String shown(Browser browser, String pointer) throws Exception {
        return Objects.requireNonNull(browser.page("/attachments").text(pointer), pointer);
    }

    /** What the page after a form of the storage is told: the sentence, the form it belongs to and whether it was saved. */
    private static Page result(Browser browser, String message, String form, boolean saved) throws Exception {
        Page page = browser.page("/attachments");
        assertThat(page.text("/storageMessage")).isEqualTo(message);
        assertThat(page.text("/storageForm")).isEqualTo(form);
        assertThat(page.at("/storageSaved").asBoolean(!saved)).isEqualTo(saved);
        return page;
    }

    private void createPlace(Browser browser, String csrf, String name) throws Exception {
        browser.perform(browser.form("/attachments/storage/new", Form.of("name", name,
                    "shown", shown(browser, "/storageShown")), csrf))
                .andExpect(status().is3xxRedirection());
    }

    private void useInstallationDirectory(Browser browser, String csrf) throws Exception {
        browser.perform(browser.form("/attachments/storage", Form.of("directory", DIRECTORY.toString(),
                    "shown", shown(browser, "/storageShown")), csrf))
                .andExpect(status().is3xxRedirection());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10137")
    @Test
    @DisplayName("A place chosen from the list, a place made by its name and the upload limit are saved only when the page showed the value in use: after another change each form is refused with CHANGED_SINCE_READ, its page keeps the first reading and the value as typed, and the other change stays; without a reading the form is incomplete")
    void aFormIsRefusedWhenItsValueChangedMeanwhile() throws Exception {
        Files.createDirectories(ALTERNATE);
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");
        String place = shown(browser, "/storageShown");
        String limit = shown(browser, "/limitShown");
        int limitBefore = uploadPolicy.manifestLimitKiB();
        try {
            createPlace(browser, csrf, "theirs");
            uploadPolicy.setManifestLimitKiB(300, limit, TestOwners.OWNER);
            String theirs = locations.active();

            Page chosen = refusedWith(browser, csrf, "/attachments/storage", "directory", ALTERNATE.toString(), place);
            assertThat(chosen.text("/storageRejectedPath")).isEqualTo(ALTERNATE.toString());
            assertThat(chosen.text("/rejectedStorageShown")).isEqualTo(place);
            Page made = refusedWith(browser, csrf, "/attachments/storage/new", "name", "mine", place);
            assertThat(made.text("/storageRejectedName")).isEqualTo("mine");
            assertThat(made.text("/rejectedStorageShown")).isEqualTo(place);
            Page sized = refusedWith(browser, csrf, "/attachments/upload-limit", "manifestLimit", "400", limit);
            assertThat(sized.at("/rejectedManifestLimit").asInt()).isEqualTo(400);
            assertThat(sized.text("/rejectedLimitShown")).isEqualTo(limit);

            assertThat(locations.active()).isEqualTo(theirs);
            assertThat(uploadPolicy.manifestLimitKiB()).isEqualTo(300);
        } finally {
            useInstallationDirectory(browser, csrf);
            uploadPolicy.setManifestLimitKiB(limitBefore, uploadPolicy.shown(), TestOwners.OWNER);
        }
    }

    /** Sends the form with the reading of a page that is no longer true and without one; the page of the first refusal. */
    private static Page refusedWith(Browser browser, String csrf, String action, String field, String value, String shown)
            throws Exception {
        Page page = Page.of(browser.perform(browser.form(action, Form.of(field, value, "shown", shown), csrf))
                .andExpect(status().isConflict()));
        assertThat(page.component()).isEqualTo("attachments");
        assertThat(page.refusal()).contains("The content changed after you opened this page, so nothing was saved.");
        assertThat(page.flag("/formOutdated")).as("%s offers the present content", action).isTrue();
        browser.perform(browser.form(action, Form.of(field, value), csrf).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].path").value("shown"));
        return page;
    }

    private static void link(Path link, Path target) throws IOException {
        org.veridger.testing.DirectoryLinks.createDirectoryLink(link, target);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7560")
    @Test
    @DisplayName("a new place made by name on the page is used by the next upload with no restart; the folder is made owner-only by the upload; earlier files stay readable at their place")
    void createThenUpload() throws Exception {
        seeds.project();
        byte[] before = {1, 2, 3};
        byte[] after = {4, 5, 6};
        String earlier = seeds.attachment("before.bin", "application/octet-stream", before);
        Path place = DIRECTORY.resolve("locations").resolve("archive-30");
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");

        try {
            createPlace(browser, csrf, "archive-30");
            result(browser, "attachments.storage.created", "create", true);
            assertThat(locations.active()).isEqualTo(place.toString());
            assertThat(place).as("the page's process makes no folder, the upload does").doesNotExist();

            String recent = seeds.attachment("after.bin", "application/octet-stream", after);

            var storage = storages.current(recent, 0).orElseThrow();
            assertThat(storage.storageDirectory()).isEqualTo(place.toString());
            assertThat(place.resolve(storage.storageKey().folder()).resolve(storage.storageKey().hex())).isRegularFile();
            assertThat(store.at(storage.storageDirectory()).exists(storage.storageKey())).isTrue();
            assertThat(storages.current(earlier, 0).orElseThrow().storageDirectory()).isNull();
            assertThat(browser.perform(browser.get("/attachments/{id}/download", earlier)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsByteArray()).isEqualTo(before);
            assertThat(browser.perform(browser.get("/attachments/{id}/download", recent)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsByteArray()).isEqualTo(after);
            assertThat(browser.page("/attachments").texts("/storagePaths", "")).contains(place.toString());
        } finally {
            useInstallationDirectory(browser, csrf);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7561")
    @Test
    @DisplayName("a place that is chosen and not made yet does not break the page (which reads no attachment file), the page makes no folder for it, and the place can be chosen again from the list")
    void pendingPlaceAndTheList() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");
        Path place = DIRECTORY.resolve("locations").resolve("pending-31");
        try {
            createPlace(browser, csrf, "pending-31");

            Page page = browser.page("/attachments");
            assertThat(page.text("/storagePath")).isEqualTo(place.toString());
            assertThat(page.texts("/storagePaths", "")).contains(place.toString());
            assertThat(place).doesNotExist();

            useInstallationDirectory(browser, csrf);
            assertThat(locations.active()).isNull();
            browser.perform(browser.form("/attachments/storage", Form.of("directory", place.toString(),
                    "shown", shown(browser, "/storageShown")), csrf))
                    .andExpect(status().is3xxRedirection());
            assertThat(locations.active()).isEqualTo(place.toString());
        } finally {
            useInstallationDirectory(browser, csrf);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7562")
    @Test
    @DisplayName("names that leave the folder or are not plain names (.., separators, a drive, upper case, a device name) are refused with the sentence of the rule; nothing is recorded and no folder appears")
    void refusals() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");

        for (String name : new String[] {"..", "../escape", "a/b", "a\\b", "C:", "Archive", "con", "x.y", ""}) {
            createPlace(browser, csrf, name);
            result(browser, "attachments.storage.invalid_name", "create", false);
            assertThat(locations.active()).as(name).isNull();
        }
        assertThat(BASE.resolve("escape")).doesNotExist();
        assertThat(DIRECTORY.resolve("escape")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7563")
    @Test
    @DisplayName("a folder of that name that already exists and holds other files is refused (NOT_EMPTY) and left as it is")
    void foreignFolder() throws Exception {
        Path foreign = Files.createDirectories(DIRECTORY.resolve("locations").resolve("foreign-33"));
        Path file = Files.writeString(foreign.resolve("notes.txt"), "mine");
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");

        createPlace(browser, csrf, "foreign-33");

        result(browser, "attachments.storage.not_empty", "create", false);
        assertThat(locations.active()).isNull();
        assertThat(file).hasContent("mine");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7564")
    @Test
    @DisplayName("(runs where the file system can make a link or junction): a place that is a link or junction out of the attachment directory is refused and nothing is recorded")
    void linkOutOfTheRoot() throws Exception {
        Path outside = Files.createDirectories(BASE.resolve("outside-34"));
        Files.createDirectories(DIRECTORY.resolve("locations"));
        Path linkPath = DIRECTORY.resolve("locations").resolve("link-34");
        link(linkPath, outside);
        try {
            Browser browser = Browser.signedIn(mvc);
            String csrf = browser.csrfOf("/attachments");

            createPlace(browser, csrf, "link-34");

            result(browser, "attachments.storage.new.unavailable", "create", false);
            assertThat(locations.active()).isNull();
            try (var entries = Files.list(outside)) {
                assertThat(entries).isEmpty();
            }
        } finally {
            Files.deleteIfExists(linkPath);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7565")
    @Test
    @DisplayName("ATD-11: a place the server cannot use is refused with the sentence of the form that sent it: the form of a new "
            + "place gets the sentence that asks for another name, the select of the prepared places the one that asks to check "
            + "the folder, and nothing is recorded")
    void atd11_unavailableReadsByItsForm() throws Exception {
        Files.createDirectories(ALTERNATE);
        Path file = Files.createDirectories(DIRECTORY.resolve("locations")).resolve("file-11");
        Files.writeString(file, "not a folder");
        try {
            Browser browser = Browser.signedIn(mvc);
            String csrf = browser.csrfOf("/attachments");

            createPlace(browser, csrf, "file-11");
            result(browser, "attachments.storage.new.unavailable", "create", false);

            // the select offers the places made on this page again; one that cannot be used is refused there with its sentence
            browser.perform(browser.form("/attachments/storage", Form.of("directory", file.toString(),
                    "shown", shown(browser, "/storageShown")), csrf))
                    .andExpect(status().is3xxRedirection());
            result(browser, "attachments.storage.unavailable", "select", false);
            assertThat(locations.active()).isNull();
            assertThat(file).hasContent("not a folder");
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7566")
    @Test
    @DisplayName("the path of an allowed directory of local.yaml is still selected as before (compatibility), and the page is given "
            + "the folder that a new place is made in")
    void allowedDirectoryAndTheForm() throws Exception {
        Files.createDirectories(ALTERNATE);
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");
        try {
            browser.perform(browser.form("/attachments/storage", Form.of("directory", ALTERNATE.toString(),
                    "shown", shown(browser, "/storageShown")), csrf))
                    .andExpect(status().is3xxRedirection());
            assertThat(locations.active()).isEqualTo(ALTERNATE.toString());
        } finally {
            useInstallationDirectory(browser, csrf);
        }

        Path folder = DIRECTORY.resolve("locations");
        assertThat(browser.page("/attachments").text("/locationsPrefix")).isEqualTo(folder + folder.getFileSystem().getSeparator());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7567")
    @Test
    @DisplayName("ATD-06: with another prepared place the page is given the allowed places, the place in use first; choosing the "
            + "place in use is told as saved and choosing a place that is not allowed is refused and kept as chosen")
    void atd06_selectOfThePreparedPlaces() throws Exception {
        Files.createDirectories(ALTERNATE);
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");

        Page first = browser.page("/attachments");

        assertThat(first.text("/storagePath")).isEqualTo(DIRECTORY.toString());
        assertThat(first.texts("/storagePaths", "")).startsWith(DIRECTORY.toString()).contains(ALTERNATE.toString())
                .doesNotHaveDuplicates();

        useInstallationDirectory(browser, csrf);
        result(browser, "attachments.storage.unchanged", "select", true);

        browser.perform(browser.form("/attachments/storage", Form.of("directory", KEY_DIRECTORY.toString(),
                    "shown", shown(browser, "/storageShown")), csrf))
                .andExpect(status().is3xxRedirection());
        Page refused = result(browser, "attachments.storage.not_allowed", "select", false);
        assertThat(refused.text("/storageRejectedPath")).isEqualTo(KEY_DIRECTORY.toString());
        assertThat(locations.active()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7568")
    @Test
    @DisplayName("ATD-10: with another prepared place, a refused name and a saved place are told as the result of the form that "
            + "sent them, the refused name kept")
    void atd10_refusalBelongsToItsForm() throws Exception {
        Files.createDirectories(ALTERNATE);
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");

        browser.perform(browser.form("/attachments/storage/new", Form.of("name", "Bad Name",
                    "shown", shown(browser, "/storageShown")), csrf))
                .andExpect(status().is3xxRedirection());
        Page refused = result(browser, "attachments.storage.invalid_name", "create", false);
        assertThat(refused.text("/storageRejectedName")).isEqualTo("Bad Name");
        assertThat(refused.text("/storageRejectedPath")).isNull();

        try {
            createPlace(browser, csrf, "saved-10");
            Page created = result(browser, "attachments.storage.created", "create", true);
            assertThat(created.text("/storageRejectedName")).isNull();
        } finally {
            useInstallationDirectory(browser, csrf);
        }
        result(browser, "attachments.storage.saved", "select", true);
    }
}
