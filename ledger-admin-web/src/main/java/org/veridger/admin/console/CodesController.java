// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.admin.web.AdminHttpExceptionAdvice;
import org.veridger.admin.web.FormErrors;
import org.veridger.application.admin.CodeScreens;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.CommonCodeService.Confirmations;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.rule.CodeAttributeSlot;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Token;
import org.springframework.stereotype.Controller;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The common codes: the list (retired ones included), the form that adds or changes one, and the refusal to delete
 * one. A retired code is made active again only with the explicit confirmation of the form. The form is bound to the
 * closed sets ({@link CodeGroup}, {@link CodeState}, {@link CodeDirection}): a value that is none of them fails the binding, which
 * {@link FormErrors} reports as the failure of invalid input with the allowed values. The attribute columns come as the ten
 * values of {@code atrb} in the order of the columns; a form without them (the confirmation that retires or restores a code)
 * leaves the attributes as they are, and a blank value clears its column.
 */
@Controller
@RequiredArgsConstructor
public class CodesController {

    /** The inputs of the form by the wire path of the failure; an attribute column is the name of its own input. */
    static final Map<String, String> CODE_INPUTS = codeInputs();

    /** The one input of the confirmation that changes the state of a code; the editor has a checkbox of the same meaning. */
    static final Map<String, String> STATE_INPUTS = Map.of("confirm_reactivation", "stateConfirmReactivation");

    private static Map<String, String> codeInputs() {
        Map<String, String> inputs = new HashMap<>(Map.of("confirm_impact", "confirmImpact", "confirm_reactivation",
                "confirmReactivation", "group", "group", "code", "code", "name_ko", "nameKo", "sort_order", "sortOrder",
                "state", "state", "direction", "direction", AdminHttpExceptionAdvice.TAKEN_VALUE, "code"));
        for (int slot = 1; slot <= CodeAttributeSlot.SLOTS; slot++) {
            inputs.put(CodeAttributeSlot.column(slot), CodeAttributeSlot.column(slot));
        }
        return Map.copyOf(inputs);
    }

    /**
     * The form; {@code confirmReactivation} is the checkbox that confirms making a retired code active again, and
     * {@code confirmImpact} confirms changing a declared operational attribute slot of an existing code. A state that
     * is left empty is ACTIVE. The direction is for a code of the group RELATION_KIND; left empty, a new code is CANONICAL and
     * an existing code keeps the direction it has. {@code version} is the version of the code that the form was filled from; a form
     * that adds a code has none.
     */
    public record CodeForm(@Nullable CodeGroup group, @Nullable String code,
            @NotBlank(message = "{reason.REQUIRED}") @Nullable String nameKo,
            @Nullable String nameEn, @Nullable String descriptionKo, @Nullable String descriptionEn,
            @Nullable Integer sortOrder, @Nullable CodeState state, @Nullable CodeDirection direction,
            @Nullable String confirmReactivation, @Nullable List<String> atrb, @Nullable String confirmImpact,
            @Nullable Long version) {

        /** The value typed for one attribute column (1 to 10), or null when the form sent none. */
        public @Nullable String attribute(int slot) {
            return atrb == null || slot > atrb.size() ? null : atrb.get(slot - 1);
        }

        /** The command of the service: it takes the texts of the wire; a value that was left empty stays empty (the service defaults it). */
        CodeCommand command() {
            return new CodeCommand(token(group), code, nameKo, nameEn, descriptionKo, descriptionEn, sortOrder,
                    token(state), token(direction), atrb);
        }

        /** Which of the two confirmations are ticked. */
        Confirmations confirmations() {
            return new Confirmations(confirmReactivation != null, confirmsImpact());
        }

        /** Whether the checkbox that confirms changing an operational attribute is ticked. */
        public boolean confirmsImpact() {
            return confirmImpact != null && !confirmImpact.isBlank();
        }

        private static @Nullable String token(@Nullable Token value) {
            return value == null ? null : value.token();
        }
    }

    private final CodeScreens screens;
    private final Pages pages;
    private final FormErrors forms;

    @GetMapping("/codes")
    ModelAndView page() {
        return pages.page("codes", screens.page());
    }

    @PostMapping("/codes")
    String set(@Valid @ModelAttribute CodeForm form, BindingResult errors, OwnerIdentity actor,
            HttpServletRequest request, RedirectAttributes flash) {
        screens.set(form.command(), form.version(), form.confirmations(), actor, form,
                pages.failureAfter(request, "codes", CODE_INPUTS, forms.pending(errors)));
        return FlashKeys.redirect(flash, "flash.codeSaved", "/codes");
    }

    /**
     * Retires a code or makes it active again from its confirmation: the form carries the code as the page showed it with the new
     * state. A refusal opens the confirmation again, not the editor.
     */
    @PostMapping("/codes/state")
    String changeState(@ModelAttribute CodeForm form, OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        screens.set(form.command(), form.version(), form.confirmations(), actor, null,
                pages.failure(request, "codes", STATE_INPUTS, Pages.keeping("codeStateForm", form)));
        return FlashKeys.redirect(flash, "flash.codeSaved", "/codes");
    }

    /** Common codes are never deleted: a retired code stays and is set to INACTIVE instead. */
    @DeleteMapping("/codes")
    String deleteByMethod() {
        throw new AdminException(AdminCode.COMMON_CODE_DELETE_FORBIDDEN, List.of());
    }

    @PostMapping("/codes/delete")
    String deleteByForm() {
        throw new AdminException(AdminCode.COMMON_CODE_DELETE_FORBIDDEN, List.of());
    }
}
