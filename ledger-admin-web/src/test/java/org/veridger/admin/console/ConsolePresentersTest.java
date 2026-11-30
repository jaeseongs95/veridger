// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.validation.MapBindingResult;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;
import org.veridger.admin.web.FormErrors;
import org.veridger.application.admin.GrantService.SyncResult;
import org.veridger.application.admin.PageModel;
import org.veridger.application.attachment.AttachmentLocations.Change;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.LedgerSession.Flag;

/**
 * I0133-08 .. I0133-11: what the console does with the answer of the one service call of a handler (ARC-021): the choice of the
 * flash sentence, the hand-over of a page and of the page that a refusal shows again, the check of an attachment identifier and
 * the answer of a download. None of these classes calls a service.
 */
class ConsolePresentersTest {

    @Test
    @DisplayName("I0133-08: the sentence after a synchronization is the unchanged one when nothing was added or revoked, else the synced one; the sentences of a place of attachments follow the answer; a milestone message and its return parameters follow the archive flag")
    void i0133_08_flashKeys() {
        RedirectAttributesModelMap archived = new RedirectAttributesModelMap();
        RedirectAttributesModelMap restored = new RedirectAttributesModelMap();

        FlashKeys.milestoneReturn(archived, "1.0.0", true);
        FlashKeys.milestoneReturn(restored, " ", false);

        assertThat(FlashKeys.grantSync(new SyncResult(0, 0))).isEqualTo("flash.grantUnchanged");
        assertThat(FlashKeys.grantSync(new SyncResult(1, 0))).isEqualTo("flash.grantSynced");
        assertThat(FlashKeys.grantSync(new SyncResult(0, 2))).isEqualTo("flash.grantSynced");
        assertThat(FlashKeys.storageChoice(Change.NOT_ALLOWED)).isEqualTo("attachments.storage.not_allowed");
        assertThat(FlashKeys.storageCreation(Change.SAVED)).isEqualTo("attachments.storage.created");
        assertThat(FlashKeys.storageCreation(Change.INVALID_NAME)).isEqualTo("attachments.storage.invalid_name");
        assertThat(FlashKeys.storageSaved(Change.SAVED)).isTrue();
        assertThat(FlashKeys.storageSaved(Change.UNCHANGED)).isTrue();
        assertThat(FlashKeys.storageSaved(Change.UNAVAILABLE)).isFalse();
        assertThat(FlashKeys.milestone(true)).isEqualTo("flash.milestoneArchived");
        assertThat(FlashKeys.milestone(false)).isEqualTo("flash.milestoneRestored");
        assertThat(archived).containsEntry("projectVersion", "1.0.0").doesNotContainKey("archived");
        // a redirect parameter (addAttribute) is a query parameter: the map holds its text, as the handler gave before I-0133
        assertThat(restored).containsEntry("archived", "true").doesNotContainKey("projectVersion");
    }

    @Test
    @DisplayName("I0133-09: a page is put into the model with the sessions it carries (a page without sessions leaves the labels to read every session); the page of a refusal is registered, and an input failure that was found before is raised after the registration")
    void i0133_09_pages() {
        SessionNames names = new SessionNames(null);
        Pages pages = new Pages(names);
        ExtendedModelMap model = new ExtendedModelMap();
        LedgerSession session = new LedgerSession("claude:pages09", 1, "Pages nine", Flag.YES, Flag.NO, 0,
                Instant.parse("2026-11-30T00:00:00Z"));
        MockHttpServletRequest request = new MockHttpServletRequest();

        pages.fill(model, new PageModel(Map.of("alpha", 1), List.of(session)));
        pages.fill(model, PageModel.of(Map.of("beta", 2)));
        pages.failure(request, "view").show(() -> PageModel.of(Map.of("gamma", 3)));
        pages.failure(request, "view", Map.of("path", "input")).show(() -> PageModel.of(Map.of("gamma", 3)));

        assertThat(model.asMap()).containsEntry("alpha", 1).containsEntry("beta", 2);
        assertThat(names.label("claude:pages09")).isEqualTo("Pages nine");
        assertThat(Collections.list(request.getAttributeNames())).hasSize(1);
        MockHttpServletRequest pending = new MockHttpServletRequest();
        assertThatThrownBy(() -> pages.failureAfter(pending, "view", () -> {
            throw new IllegalStateException("the input failed");
        }).show(() -> PageModel.of(Map.of()))).isInstanceOf(IllegalStateException.class);
        assertThat(Collections.list(pending.getAttributeNames())).hasSize(1);
        assertThat(pages.<PageModel>failureFrom(request, "view", page -> page)).isNotNull();
    }

    @Test
    @DisplayName("I0133-09: the pending failure of a form is raised only when the form did not bind")
    void i0133_09_pendingFailure() {
        FormErrors forms = new FormErrors();
        MapBindingResult clean = new MapBindingResult(new HashMap<>(), "form");
        MapBindingResult failed = new MapBindingResult(new HashMap<>(), "form");
        failed.rejectValue("code", "invalid");

        forms.pending(clean).run();

        assertThat(failed.hasErrors()).isTrue();
        assertThatThrownBy(() -> forms.pending(failed).run()).isInstanceOf(ValidationException.class);
    }

    @Test
    @DisplayName("I0133-10: an attachment identifier is accepted as it came when it is a UUID, and refused as not found (404) when it is anything else")
    void i0133_10_attachmentIdentifier() {
        String id = "6f1c1a52-3c1e-4d6b-9a52-0a1b2c3d4e5f";

        assertThat(AttachmentRequests.attachmentId(id)).isEqualTo(id);
        assertThatThrownBy(() -> AttachmentRequests.attachmentId("../etc/passwd"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    @DisplayName("I0133-11: the answer of a download is a file to save: status 200, application/octet-stream, the size, the file name as an attachment and nosniff, and the body goes to the stream of the answer")
    void i0133_11_downloadDelivery() throws IOException {
        MockHttpServletResponse response = new MockHttpServletResponse();

        try (OutputStream body = new ResponseDelivery(response).open("report ä.txt", 5L)) {
            body.write("hello".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).isEqualTo("application/octet-stream");
        assertThat(response.getContentLengthLong()).isEqualTo(5L);
        assertThat(response.getHeader("Content-Disposition")).startsWith("attachment").contains("filename*=UTF-8''");
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getContentAsString()).isEqualTo("hello");
    }
}
