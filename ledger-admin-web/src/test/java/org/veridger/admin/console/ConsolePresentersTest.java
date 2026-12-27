// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.veridger.testing.Refusals.refusal;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.OutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.stereotype.Controller;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.JdkIdGenerator;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.MapBindingResult;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.web.AdminHttpExceptionAdvice;
import org.veridger.admin.web.AdminProblems;
import org.veridger.admin.web.FormErrors;
import org.veridger.admin.web.SecurityErrorPages;
import org.veridger.application.admin.GrantService.SyncResult;
import org.veridger.application.admin.MilestoneService.BulkStatusResult;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.RefusedPages;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.application.attachment.AttachmentLocations.Change;
import org.veridger.database.validation.ViolationTranslator;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.LedgerSession.Flag;
import org.veridger.domain.rule.MilestoneStatus;

/**
 * what the console does with the answer of the one service call of a handler (ARC-021): the choice of the
 * flash sentence, the hand-over of a page and of the page that a refusal shows again, the check of an attachment identifier and
 * the answer of a download. None of these classes calls a service.
 */
@VeridgerKind("UNIT")
class ConsolePresentersTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0346")
    @Test
    @DisplayName("ATD-09: the page shows a refused place (its name or its choice) and a refused limit again, and neither once it was saved "
            + "(also when the place was already in use); the two forms of the storage card have names of their own")
    void atd09_refusedInputsAreKept() {
        assertThat(FlashKeys.rejectedPlace(Change.INVALID_NAME, "Bad Name")).isEqualTo("Bad Name");
        assertThat(FlashKeys.rejectedPlace(Change.NOT_EMPTY, "taken")).isEqualTo("taken");
        assertThat(FlashKeys.rejectedPlace(Change.SAVED, "fresh")).isNull();
        assertThat(FlashKeys.rejectedPlace(Change.UNCHANGED, "same")).isNull();
        assertThat(FlashKeys.STORAGE_SELECT_FORM).isNotEqualTo(FlashKeys.STORAGE_CREATE_FORM);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7303")
    @ParameterizedTest(name = "saved {0}, typed {1}: shown again {2}")
    @CsvSource({"false, 10241, 10241", "false, , ", "true, 64, "})
    @DisplayName("ATD-09: a refused limit is shown again as it was typed, and none once it was saved")
    void atd09_aRefusedLimitIsKept(boolean saved, @Nullable Integer typed, @Nullable Integer shownAgain) {
        assertThat(FlashKeys.rejectedLimit(saved, typed)).isEqualTo(shownAgain);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0342")
    @Test
    @DisplayName("the sentence after a synchronization is the unchanged one when nothing was added or revoked, else the synced one; the sentences of a place of attachments follow the answer")
    void flashKeys() {
        assertThat(FlashKeys.grantSync(new SyncResult(0, 0, 0))).isEqualTo("flash.grantUnchanged");
        assertThat(FlashKeys.grantSync(new SyncResult(1, 0, 0))).isEqualTo("flash.grantSynced");
        assertThat(FlashKeys.grantSync(new SyncResult(0, 2, 0))).isEqualTo("flash.grantSynced");
        assertThat(FlashKeys.grantSync(new SyncResult(0, 0, 1))).isEqualTo("flash.grantSynced");
        assertThat(FlashKeys.storageChoice(Change.NOT_ALLOWED)).isEqualTo("attachments.storage.not_allowed");
        assertThat(FlashKeys.storageCreation(Change.SAVED)).isEqualTo("attachments.storage.created");
        assertThat(FlashKeys.storageCreation(Change.INVALID_NAME)).isEqualTo("attachments.storage.invalid_name");
        assertThat(FlashKeys.storageCreation(Change.UNAVAILABLE)).isEqualTo("attachments.storage.new.unavailable");
        assertThat(FlashKeys.storageChoice(Change.UNAVAILABLE)).isEqualTo("attachments.storage.unavailable");
        assertThat(FlashKeys.storageSaved(Change.SAVED)).isTrue();
        assertThat(FlashKeys.storageSaved(Change.UNCHANGED)).isTrue();
        assertThat(FlashKeys.storageSaved(Change.UNAVAILABLE)).isFalse();
        assertThat(FlashKeys.milestoneSingleStatus(true)).isEqualTo("milestones.statusSaved");
        assertThat(FlashKeys.milestoneSingleStatus(false)).isEqualTo("milestones.statusUnchanged");
        assertThat(FlashKeys.milestoneTab("   ")).isEqualTo("ACTIVE");
        assertThat(FlashKeys.milestoneTab("all")).isEqualTo("ALL");
        assertThat(FlashKeys.milestoneTab("closed")).isEqualTo("CLOSED");
        assertThat(FlashKeys.milestoneTab("TAMPERED")).isEqualTo("ACTIVE");
        assertThat(FlashKeys.milestoneStatus(new BulkStatusResult(MilestoneStatus.CLOSED, List.of(), 2)))
                .isEqualTo(FlashKeys.FlashMessage.of("milestones.statusUnchanged"));
        assertThat(FlashKeys.milestoneStatus(new BulkStatusResult(MilestoneStatus.CLOSED, List.of("1.0"), 0)))
                .isEqualTo(FlashKeys.FlashMessage.of("milestones.statusSaved"));
        assertThat(FlashKeys.milestoneStatus(new BulkStatusResult(MilestoneStatus.ARCHIVED, List.of("1.0", "2.0"), 0)))
                .isEqualTo(new FlashKeys.FlashMessage("milestones.bulkStatusSaved.ARCHIVED", List.of(2)));
        assertThat(FlashKeys.milestoneStatus(new BulkStatusResult(MilestoneStatus.ACTIVE, List.of("1.0"), 1)))
                .isEqualTo(new FlashKeys.FlashMessage("milestones.bulkStatusPartial.ACTIVE", List.of(1, 1)));
        RedirectAttributesModelMap flash = new RedirectAttributesModelMap();
        FlashKeys.apply(flash, FlashKeys.FlashMessage.of("milestones.saved"));
        assertThat(flash.getFlashAttributes().get("flashKey")).isEqualTo("milestones.saved");
        assertThat(flash.getFlashAttributes()).doesNotContainKey("flashArgs");
        FlashKeys.apply(flash, new FlashKeys.FlashMessage("milestones.bulkStatusSaved.CLOSED", List.of(3)));
        assertThat(flash.getFlashAttributes().get("flashKey")).isEqualTo("milestones.bulkStatusSaved.CLOSED");
        assertThat((Object[]) flash.getFlashAttributes().get("flashArgs")).containsExactly(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0343")
    @Test
    @DisplayName("a page is answered as its view and its model, with the sessions it carries (a page without sessions leaves the labels to read the authors they ask for); the page of a refusal is registered, and an input failure that was found before is raised after the registration")
    void pages() throws Exception {
        // the page carries its sessions, so the service of every session is not asked
        SessionNames names = new SessionNames(mock(SessionAliasService.class));
        List<String> readings = new ArrayList<>();
        Pages pages = new Pages(names, new SafeMarkdown());
        LedgerSession session = new LedgerSession("claude:pages09", 1, "Pages nine", Flag.YES, Flag.NO, 0,
                Instant.parse("2026-11-30T00:00:00Z"));
        MockHttpServletRequest request = new MockHttpServletRequest();

        ModelAndView alpha = pages.page("alpha-view", new PageModel(Map.of("alpha", 1), List.of(session)));
        ModelAndView beta = pages.page("beta-view", PageModel.of(Map.of("beta", 2, "markdown", "shadow")));
        pages.failure(request, "view").show(() -> PageModel.of(Map.of("gamma", 3)));
        pages.failure(request, "view", Map.of("path", "input"))
                .show(() -> PageModel.of(Map.of("gamma", 3, "markdown", "shadow")));

        assertThat(alpha.getViewName()).isEqualTo("alpha-view");
        assertThat(alpha.getModel()).containsEntry("alpha", 1);
        assertThat(alpha.getModel().get("markdown")).isInstanceOf(SafeMarkdown.class);
        assertThat(beta.getViewName()).isEqualTo("beta-view");
        assertThat(beta.getModel()).containsEntry("beta", 2);
        assertThat(beta.getModel().get("markdown")).isInstanceOf(SafeMarkdown.class);
        assertThat(names.label("claude:pages09")).isEqualTo("Pages nine");
        assertThat(Collections.list(request.getAttributeNames())).hasSize(1);
        MockHttpServletRequest pending = new MockHttpServletRequest();
        assertThatThrownBy(() -> pages.failureAfter(pending, "view", () -> {
            throw new IllegalStateException("the input failed");
        }).show(() -> PageModel.of(Map.of()))).isInstanceOf(IllegalStateException.class);
        assertThat(Collections.list(pending.getAttributeNames())).hasSize(1);
        assertThat(pages.<PageModel>failureFrom(request, "view", page -> page)).isNotNull();

        assertThat(readings).as("the page of a refusal is not read before the refusal").isEmpty();
        ModelAndView refused = refusedForm(readings, form -> pages.failure(form, "refused-view", Map.of("path", "input"))
                .show(() -> PageModel.of(Map.of("gamma", 3, "markdown", "shadow"))));
        assertThat(refused.getViewName()).isEqualTo("refused-view");
        assertThat(refused.getModel()).containsEntry("gamma", 3).containsEntry("firstErrorField", "input");
        assertThat(refused.getModel().get("markdown")).isInstanceOf(SafeMarkdown.class);
        // the whole page is read in the one place that has a transaction for it, with what the console adds to it
        assertThat(refusedForm(readings, form -> pages.<Integer>failureFrom(form, "view",
                number -> PageModel.of(Map.of("within", readings.size(), "number", number))).show(() -> 7)).getModel())
                .containsEntry("within", 2).containsEntry("number", 7);
        assertThat(refusedForm(readings, form -> pages.failureThatSaves(form, "view", Map.of("path", "input"))
                .show(() -> PageModel.of(Map.of("delta", 4)))).getModel()).containsEntry("delta", 4);
        assertThat(readings).containsExactly("read", "read", "read and save");
    }

    /** What a browser gets for a form that registers its page and is then refused; {@code readings} takes how the page is read. */
    private static ModelAndView refusedForm(List<String> readings, Consumer<HttpServletRequest> registration) throws Exception {
        StaticMessageSource messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        AcceptHeaderLocaleResolver locales = new AcceptHeaderLocaleResolver();
        AdminHttpExceptionAdvice advice = new AdminHttpExceptionAdvice(new AdminProblems(messages, new JdkIdGenerator()), locales,
                new SecurityErrorPages(new SpringTemplateEngine(), messages, locales),
                new StaticListableBeanFactory(Map.of("refusedPages", notedIn(readings))).getBeanProvider(RefusedPages.class));
        return Objects.requireNonNull(MockMvcBuilders.standaloneSetup(new RefusedForm(registration)).setControllerAdvice(advice).build()
                .perform(post("/form").accept(MediaType.TEXT_HTML)).andExpect(status().isBadRequest()).andReturn().getModelAndView());
    }

    /** Reads a page and notes in {@code readings} whether the reading may save. */
    private static RefusedPages notedIn(List<String> readings) {
        return new RefusedPages() {
            @Override
            public <T> T read(Supplier<T> page) {
                readings.add("read");
                return super.read(page);
            }

            @Override
            public <T> T readAndSave(Supplier<T> page) {
                readings.add("read and save");
                return super.readAndSave(page);
            }
        };
    }

    /** A form that registers its page and is refused. */
    @Controller
    @RequiredArgsConstructor
    static class RefusedForm {

        private final Consumer<HttpServletRequest> registration;

        @PostMapping("/form")
        void send(HttpServletRequest request) {
            registration.accept(request);
            throw ValidationException.invalid("path", ValidationReason.REQUIRED);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0345")
    @Test
    @DisplayName("the pending failure of a form is raised only when the form did not bind")
    void pendingFailure() {
        FormErrors forms = new FormErrors(new ViolationTranslator());
        MapBindingResult clean = new MapBindingResult(new HashMap<>(), "form");
        MapBindingResult failed = new MapBindingResult(new HashMap<>(), "form");
        failed.addError(new FieldError("form", "code", "x", true, null, null, null));

        forms.pending(clean).run();

        assertThatThrownBy(() -> forms.pending(failed).run()).satisfies(refusal("code", ValidationReason.UNKNOWN_VALUE, "x"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8022")
    @Test
    @DisplayName("a field that cannot be read as its type is told by its type: only a number is asked for as a number")
    void aFieldIsRefusedByItsType() {
        FormErrors forms = new FormErrors(new ViolationTranslator());
        BeanPropertyBindingResult errors = new BeanPropertyBindingResult(null, "form");
        Map.of("count", int.class, "flag", boolean.class, "status", MilestoneStatus.class).forEach((field, type) -> {
            errors.recordFieldValue(field, type, "x");
            errors.addError(new FieldError("form", field, "x", true, null, null, "not read"));
        });

        assertThatThrownBy(() -> forms.raiseIfAny(errors)).isInstanceOfSatisfying(ValidationException.class,
                failure -> assertThat(failure.issues()).extracting(ValidationIssue::path, ValidationIssue::reason).containsExactly(
                        tuple("count", ValidationReason.NOT_AN_INTEGER), tuple("flag", ValidationReason.UNKNOWN_VALUE),
                        tuple("status", ValidationReason.UNKNOWN_VALUE)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0347")
    @Test
    @DisplayName("an attachment identifier is accepted as it came when it is a UUID, and refused as not found (404) when it is anything else")
    void attachmentIdentifier() {
        String id = "6f1c1a52-3c1e-4d6b-9a52-0a1b2c3d4e5f";

        assertThat(AttachmentRequests.attachmentId(id)).isEqualTo(id);
        assertThatThrownBy(() -> AttachmentRequests.attachmentId("../etc/passwd"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0344")
    @Test
    @DisplayName("the answer of a download is a file to save: status 200, application/octet-stream, the size, the file name as an attachment and nosniff, and the body goes to the stream of the answer")
    void downloadDelivery() throws IOException {
        MockHttpServletResponse response = new MockHttpServletResponse();

        try (OutputStream body = ResponseDelivery.toSave(response).open("report ä.txt", 5L)) {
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
