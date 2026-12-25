// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.AttachmentFolders;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.AttachmentUploadPolicy;
import org.veridger.database.repository.AttachmentLocationRepository;
import org.veridger.database.repository.AttachmentStorageRepository;
import org.veridger.testing.TestOwners;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.StreamUtils;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * the owner makes a place for new uploads on the attachments page by a name alone. The next upload (the real upload flow, in
 * this process, with no restart) is stored in the folder below {@code <attachment directory>/locations}, the earlier files stay where
 * they are and stay readable, and every refusal changes nothing.
 */
@VeridgerKind("INT")
@AdminTest
class AttachmentLocationScreenTest extends AttachmentFolders {

    private static final String NEW_UNAVAILABLE_EN = "The server cannot make a location of this name: a link, a file or a folder "
            + "it cannot read is in its place. Choose another name, or ask the server administrator to check the attachment "
            + "directory.";
    private static final String NEW_UNAVAILABLE_KO = "서버가 이 이름으로 위치를 만들 수 없습니다. 그 자리에 링크나 파일, 또는 읽을 수 "
            + "없는 폴더가 있습니다. 다른 이름을 입력하거나 서버 관리자에게 첨부 디렉터리 점검을 요청하세요.";
    private static final String SELECT_UNAVAILABLE_EN = "The server cannot use this location. Check that its folder exists and "
            + "that the service account can write to it.";
    private static final String SELECT_UNAVAILABLE_KO = "서버가 이 저장 위치를 사용할 수 없습니다. 폴더가 있는지, 서비스 계정이 쓸 수 "
            + "있는지 확인하세요.";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private Seeds seeds;

    @Autowired
    private AttachmentStore store;

    @Autowired
    private AttachmentLocationRepository locations;

    @Autowired
    private AttachmentStorageRepository storages;

    @Autowired
    private AttachmentUploadPolicy uploadPolicy;

    @BeforeEach
    void folders() {
        store.prepare();
    }

    private String page(Browser browser, String language) throws Exception {
        return browser.perform(browser.get("/attachments").header(HttpHeaders.ACCEPT_LANGUAGE, language))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private void createPlace(Browser browser, String csrf, String name) throws Exception {
        browser.perform(browser.form("/attachments/storage/new", Form.of("name", name,
                    "shown", browser.shown("/attachments", "/attachments/storage/new")), csrf))
                .andExpect(status().is3xxRedirection());
    }

    private void useInstallationDirectory(Browser browser, String csrf) throws Exception {
        browser.perform(browser.form("/attachments/storage", Form.of("directory", DIRECTORY.toString(),
                    "shown", browser.shown("/attachments", "/attachments/storage/new")), csrf))
                .andExpect(status().is3xxRedirection());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10137")
    @Test
    @DisplayName("A place chosen from the list, a place made by its name and the upload limit are saved only when the page showed the value in use: after another change each form is refused with CHANGED_SINCE_READ, its page keeps the first reading and the value as typed, and the other change stays; without a reading the form is incomplete")
    void aFormIsRefusedWhenItsValueChangedMeanwhile() throws Exception {
        Files.createDirectories(ALTERNATE);
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");
        String place = browser.shown("/attachments", "/attachments/storage/new");
        String limit = browser.shown("/attachments", "/attachments/upload-limit");
        int limitBefore = uploadPolicy.manifestLimitKiB();
        try {
            createPlace(browser, csrf, "theirs");
            uploadPolicy.setManifestLimitKiB(300, limit, TestOwners.OWNER);
            String theirs = locations.active();

            refusedWith(browser, csrf, "/attachments/storage", "directory", ALTERNATE.toString(), place);
            assertThat(refusedWith(browser, csrf, "/attachments/storage/new", "name", "mine", place)).contains("value=\"mine\"");
            assertThat(refusedWith(browser, csrf, "/attachments/upload-limit", "manifestLimit", "400", limit))
                    .contains("value=\"400\"");

            assertThat(locations.active()).isEqualTo(theirs);
            assertThat(uploadPolicy.manifestLimitKiB()).isEqualTo(300);
        } finally {
            useInstallationDirectory(browser, csrf);
            uploadPolicy.setManifestLimitKiB(limitBefore, uploadPolicy.shown(), TestOwners.OWNER);
        }
    }

    /** Sends the form with the reading of a page that is no longer true and without one; the page of the first refusal. */
    private static String refusedWith(Browser browser, String csrf, String action, String field, String value, String shown)
            throws Exception {
        String page = browser.perform(browser.form(action, Form.of(field, value, "shown", shown), csrf))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("Open the page again");
        assertThat(Browser.shownIn(page, action)).as("%s keeps the first reading", action).isEqualTo(shown);
        browser.perform(browser.form(action, Form.of(field, value), csrf).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].path").value("shown"));
        return page;
    }

    private static void link(Path link, Path target) throws IOException {
        org.veridger.testing.DirectoryLinks.createDirectoryLink(link, target);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7560")
    @Test
    @DisplayName("a new place made by name on the page is used by the next upload with no restart; the folder is made owner-only by the upload; earlier files stay readable at their place; without login or CSRF token the request is refused")
    void createThenUpload() throws Exception {
        seeds.project();
        byte[] before = {1, 2, 3};
        byte[] after = {4, 5, 6};
        String earlier = seeds.attachment("before.bin", "application/octet-stream", before);
        Path place = DIRECTORY.resolve("locations").resolve("archive-30");
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");

        browser.perform(browser.form("/attachments/storage/new", Form.of("name", "archive-30"), null))
                .andExpect(status().isForbidden());
        assertThat(locations.active()).isNull();
        Browser anonymous = new Browser(mvc);
        anonymous.perform(anonymous.form("/attachments/storage/new", Form.of("name", "archive-30"),
                anonymous.csrfOf("/login"))).andExpect(status().is3xxRedirection());
        assertThat(locations.active()).isNull();
        try {
            createPlace(browser, csrf, "archive-30");
            assertThat(page(browser, "en")).contains("Saved the new location.");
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
            String listed = page(browser, "en");
            assertThat(listed).contains("value=\"" + place + "\"");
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

            String html = page(browser, "en");
            assertThat(html).contains("value=\"" + place + "\"");
            assertThat(place).doesNotExist();

            useInstallationDirectory(browser, csrf);
            assertThat(locations.active()).isNull();
            browser.perform(browser.form("/attachments/storage", Form.of("directory", place.toString(),
                    "shown", browser.shown("/attachments", "/attachments/storage/new")), csrf))
                    .andExpect(status().is3xxRedirection());
            assertThat(locations.active()).isEqualTo(place.toString());
        } finally {
            useInstallationDirectory(browser, csrf);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7562")
    @Test
    @DisplayName("names that leave the folder or are not plain names (.., separators, a drive, upper case, a device name) are refused with the sentence of the rule, in English and in Korean; nothing is recorded and no folder appears")
    void refusals() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");

        for (String name : new String[] {"..", "../escape", "a/b", "a\\b", "C:", "Archive", "con", "x.y", ""}) {
            createPlace(browser, csrf, name);
            assertThat(page(browser, "en")).as(name).contains("Use a plain name of lower-case letters");
            assertThat(locations.active()).as(name).isNull();
        }
        createPlace(browser, csrf, "..");
        assertThat(page(browser, "ko")).contains("영문 소문자, 숫자, 밑줄, 하이픈만 쓴 이름");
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

        assertThat(page(browser, "en")).contains("already exists and holds files that are not attachments");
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

            assertThat(page(browser, "en")).contains(NEW_UNAVAILABLE_EN)
                    .doesNotContain("this directory", "Check that its folder exists");
            createPlace(browser, csrf, "link-34");
            assertThat(page(browser, "ko")).contains(NEW_UNAVAILABLE_KO).doesNotContain("이 경로", "폴더가 있는지");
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
    @DisplayName("ATD-11: a place the server cannot use is refused with the sentence of the form that sent it, in English and in "
            + "Korean: the form of a new place asks for another name and not to check that a folder exists (the server makes that "
            + "folder), the select of the prepared places asks to check the folder and the account; each alert is in the block of "
            + "its form and nothing is recorded")
    void atd11_unavailableReadsByItsForm() throws Exception {
        Files.createDirectories(ALTERNATE);
        Path file = Files.createDirectories(DIRECTORY.resolve("locations")).resolve("file-11");
        Files.writeString(file, "not a folder");
        try {
            Browser browser = Browser.signedIn(mvc);
            String csrf = browser.csrfOf("/attachments");

            createPlace(browser, csrf, "file-11");
            assertThat(page(browser, "en").replaceAll("\\s+", " ")).contains(
                    alert("attachment-storage-new-message", NEW_UNAVAILABLE_EN))
                    .doesNotContain(SELECT_UNAVAILABLE_EN, "Check that its folder exists",
                            "id=\"attachment-storage-select-message\"");
            createPlace(browser, csrf, "file-11");
            assertThat(page(browser, "ko").replaceAll("\\s+", " ")).contains(
                    alert("attachment-storage-new-message", NEW_UNAVAILABLE_KO))
                    .doesNotContain(SELECT_UNAVAILABLE_KO, "폴더가 있는지");

            // the select offers the places made on this page again; one that cannot be used is refused there with its sentence
            browser.perform(browser.form("/attachments/storage", Form.of("directory", file.toString(),
                    "shown", browser.shown("/attachments", "/attachments/storage/new")), csrf))
                    .andExpect(status().is3xxRedirection());
            assertThat(page(browser, "en").replaceAll("\\s+", " ")).contains(
                    alert("attachment-storage-select-message", SELECT_UNAVAILABLE_EN))
                    .doesNotContain(NEW_UNAVAILABLE_EN, "id=\"attachment-storage-new-message\"");
            browser.perform(browser.form("/attachments/storage", Form.of("directory", file.toString(),
                    "shown", browser.shown("/attachments", "/attachments/storage/new")), csrf))
                    .andExpect(status().is3xxRedirection());
            assertThat(page(browser, "ko").replaceAll("\\s+", " ")).contains(
                    alert("attachment-storage-select-message", SELECT_UNAVAILABLE_KO))
                    .doesNotContain(NEW_UNAVAILABLE_KO);
            assertThat(locations.active()).isNull();
            assertThat(file).hasContent("not a folder");
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7566")
    @Test
    @DisplayName("the path of an allowed directory of local.yaml is still selected as before (compatibility), and the page shows the form of the new name with its rule and the folder, in English and in Korean")
    void allowedDirectoryAndTheForm() throws Exception {
        Files.createDirectories(ALTERNATE);
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");
        try {
            browser.perform(browser.form("/attachments/storage", Form.of("directory", ALTERNATE.toString(),
                    "shown", browser.shown("/attachments", "/attachments/storage/new")), csrf))
                    .andExpect(status().is3xxRedirection());
            assertThat(locations.active()).isEqualTo(ALTERNATE.toString());
        } finally {
            useInstallationDirectory(browser, csrf);
        }

        String english = page(browser, "en");
        assertThat(english).contains("action=\"/attachments/storage/new\"", "id=\"attachment-storage-name\"",
                "maxlength=\"63\"", "pattern=\"[a-z0-9][a-z0-9_\\-]{0,62}\"", "New location name",
                DIRECTORY.resolve("locations").toString());
        assertThat(page(browser, "ko")).contains("새 저장 위치 이름", "만들고 사용");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7567")
    @Test
    @DisplayName("ATD-06: with another prepared place the storage card offers a select of the allowed places (the place in use first, "
            + "marked and chosen) with a secondary button and no free text; choosing the place in use is a status in the storage "
            + "card, choosing a place that is not allowed is an alert tied to the select")
    void atd06_selectOfThePreparedPlaces() throws Exception {
        Files.createDirectories(ALTERNATE);
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");

        String english = page(browser, "en").replaceAll("\\s+", " ");

        assertThat(english).contains("<select id=\"attachment-storage-path\" name=\"directory\" required",
                "<option value=\"" + DIRECTORY + "\" selected=\"selected\">In use: " + DIRECTORY + "</option>",
                "<option value=\"" + ALTERNATE + "\">" + ALTERNATE + "</option>",
                "class=\"secondary\">Use this location<", "aria-describedby=\"attachment-storage-help\"")
                .doesNotContain("<datalist", "id=\"attachment-storage-no-other\"", "type=\"text\" required maxlength=\"1000\"");
        assertThat(english.indexOf("In use: " + DIRECTORY)).isLessThan(english.indexOf(">" + ALTERNATE + "<"));
        assertThat(page(browser, "ko")).contains(">사용 중: " + DIRECTORY + "</option>", "이 위치 사용", "준비된 위치로 바꾸기");

        useInstallationDirectory(browser, csrf);
        String unchanged = page(browser, "en").replaceAll("\\s+", " ");
        assertThat(unchanged).contains(
                "id=\"attachment-storage-select-message\" class=\"alert alert-success\" role=\"status\"",
                "This location is already in use.").doesNotContain("aria-invalid", "id=\"attachment-storage-new-message\"");
        assertUniqueIds(unchanged);
        useInstallationDirectory(browser, csrf);
        assertThat(page(browser, "ko")).contains("이미 사용 중인 저장 위치입니다.").doesNotContain("저장 경로");

        browser.perform(browser.form("/attachments/storage", Form.of("directory", KEY_DIRECTORY.toString(),
                    "shown", browser.shown("/attachments", "/attachments/storage/new")), csrf))
                .andExpect(status().is3xxRedirection());
        String refused = page(browser, "en").replaceAll("\\s+", " ");
        assertThat(refused).contains("id=\"attachment-storage-select-message\" class=\"alert alert-warning\" role=\"alert\"",
                "Choose one of the prepared locations.", "aria-invalid=\"true\"")
                .doesNotContain("id=\"attachment-storage-new-message\"");
        assertUniqueIds(refused);
        String select = tag(refused, "select", "attachment-storage-path");
        assertThat(select).contains("aria-invalid=\"true\"",
                "aria-describedby=\"attachment-storage-select-message attachment-storage-help\"");
        assertThat(describedBy(refused, select)).as("the select is described by its own alert, which is on the page")
                .first().isEqualTo("attachment-storage-select-message");
        assertThat(tag(refused, "input", "attachment-storage-name")).as("the form that was not sent is not marked")
                .doesNotContain("aria-invalid", "-message");
        assertThat(refused.indexOf("id=\"attachment-storage-select-message\"")).as("in the block of the prepared places")
                .isGreaterThan(refused.indexOf("id=\"attachment-storage-select-heading\""))
                .isLessThan(refused.indexOf("id=\"attachment-storage-path\""));
        browser.perform(browser.form("/attachments/storage", Form.of("directory", KEY_DIRECTORY.toString(),
                    "shown", browser.shown("/attachments", "/attachments/storage/new")), csrf))
                .andExpect(status().is3xxRedirection());
        assertThat(page(browser, "ko")).contains("준비된 위치 중에서 선택하세요.").doesNotContain("저장 경로");
        assertThat(locations.active()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7568")
    @Test
    @DisplayName("ATD-10: with another prepared place, a refused name marks only the name input and ties only it to the alert, "
            + "which is in the block of the new place; a saved place is a status in the block of the form that sent it; the select "
            + "is never marked; each form has an alert of its own id, and no id of the page or of the template is used twice")
    void atd10_refusalMarksOnlyItsForm() throws Exception {
        Files.createDirectories(ALTERNATE);
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/attachments");

        browser.perform(browser.form("/attachments/storage/new", Form.of("name", "Bad Name",
                    "shown", browser.shown("/attachments", "/attachments/storage/new")), csrf))
                .andExpect(status().is3xxRedirection());
        String refused = page(browser, "en").replaceAll("\\s+", " ");

        String name = tag(refused, "input", "attachment-storage-name");
        assertThat(name).contains("value=\"Bad Name\"", "aria-invalid=\"true\"",
                "aria-describedby=\"attachment-storage-new-message attachment-storage-prefix");
        assertThat(describedBy(refused, name)).as("the name input is described by its own alert, which is on the page")
                .first().isEqualTo("attachment-storage-new-message");
        assertThat(tag(refused, "select", "attachment-storage-path")).as("the form that was not sent is not marked")
                .doesNotContain("aria-invalid", "-message")
                .contains("aria-describedby=\"attachment-storage-help\"");
        assertThat(refused).doesNotContain("id=\"attachment-storage-select-message\"");
        assertUniqueIds(refused);
        int message = refused.indexOf("id=\"attachment-storage-new-message\" class=\"alert alert-warning\" role=\"alert\"");
        assertThat(message).as("in the block of the new place")
                .isGreaterThan(refused.indexOf("id=\"attachment-storage-new-heading\""))
                .isLessThan(refused.indexOf("id=\"attachment-storage-name\""));

        try {
            createPlace(browser, csrf, "saved-10");
            String created = page(browser, "en").replaceAll("\\s+", " ");
            assertThat(created.indexOf("id=\"attachment-storage-new-message\" class=\"alert alert-success\" role=\"status\""))
                    .as("the status of the new place is in its block")
                    .isGreaterThan(created.indexOf("id=\"attachment-storage-new-heading\""));
            assertThat(created).doesNotContain("aria-invalid", "id=\"attachment-storage-select-message\"");
            assertUniqueIds(created);
        } finally {
            useInstallationDirectory(browser, csrf);
        }
        String selected = page(browser, "en").replaceAll("\\s+", " ");
        assertThat(selected.indexOf("id=\"attachment-storage-select-message\" class=\"alert alert-success\" role=\"status\""))
                .as("the status of the select is in its block")
                .isGreaterThan(selected.indexOf("id=\"attachment-storage-select-heading\""))
                .isLessThan(selected.indexOf("id=\"attachment-storage-new-heading\""));
        assertThat(selected).doesNotContain("id=\"attachment-storage-new-message\"");
        assertUniqueIds(selected);

        assertThat(ids(attachmentsTemplate())).as("every literal id of the template, whatever its condition, is "
                + "written once, so that no change of a condition can make two elements share one")
                .doesNotHaveDuplicates()
                .contains("attachment-storage-select-message", "attachment-storage-new-message");
    }

    /** A refusal of a storage form as the page shows it, whitespace collapsed. */
    private static String alert(String id, String sentence) {
        return "id=\"" + id + "\" class=\"alert alert-warning\" role=\"alert\">" + sentence + "</p>";
    }

    /** The values of the id attributes of a page or a template, in order. */
    private static List<String> ids(String html) {
        return Pattern.compile("\\sid=\"([^\"]+)\"").matcher(html).results().map(found -> found.group(1)).toList();
    }

    /** No two elements of the page share an id. */
    private static void assertUniqueIds(String page) {
        assertThat(ids(page)).as("the ids of the page").doesNotHaveDuplicates();
    }

    /** The ids that the aria-describedby of this tag names, each of which has to be the id of one element of the page. */
    private static List<String> describedBy(String page, String tag) {
        Matcher found = Pattern.compile("aria-describedby=\"([^\"]+)\"").matcher(tag);
        assertThat(found.find()).as("aria-describedby of %s", tag).isTrue();
        List<String> names = List.of(found.group(1).split(" "));
        List<String> ids = ids(page);
        assertThat(names).allSatisfy(name -> assertThat(ids).as("an element with the id %s", name).containsOnlyOnce(name));
        return names;
    }

    /** The source of a template of the admin web, as it is packaged. */
    private static String attachmentsTemplate() {
        String name = "attachments.html";
        try (var in = AttachmentLocationScreenTest.class.getResourceAsStream("/templates/" + name)) {
            assertThat(in).as("the template %s", name).isNotNull();
            return StreamUtils.copyToString(in, StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** The opening tag of the element with this name and id. */
    private static String tag(String page, String element, String id) {
        int start = page.indexOf("<" + element + " id=\"" + id + "\"");
        assertThat(start).as("the %s %s", element, id).isNotNegative();
        return page.substring(start, page.indexOf('>', start) + 1);
    }
}
