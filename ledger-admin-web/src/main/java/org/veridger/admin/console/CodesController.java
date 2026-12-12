// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.veridger.admin.web.FormErrors;
import org.veridger.application.admin.CodeScreens;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Token;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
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
public class CodesController {

    /**
     * The form; {@code confirmReactivation} is the checkbox that confirms making a retired code active again. A state that
     * is left empty is ACTIVE. The direction is for a code of the group RELATION_KIND; left empty, a new code is CANONICAL and
     * an existing code keeps the direction it has.
     */
    public record CodeForm(CodeGroup group, String code, String nameKo, String nameEn, String descriptionKo,
            String descriptionEn, Integer sortOrder, CodeState state, CodeDirection direction,
            String confirmReactivation, List<String> atrb) {

        /** The form of a client that sends no attribute columns: the code keeps the values it has. */
        public CodeForm(CodeGroup group, String code, String nameKo, String nameEn, String descriptionKo,
                String descriptionEn, Integer sortOrder, CodeState state, CodeDirection direction,
                String confirmReactivation) {
            this(group, code, nameKo, nameEn, descriptionKo, descriptionEn, sortOrder, state, direction,
                    confirmReactivation, null);
        }

        /** The value typed for one attribute column (1 .. 10), or null when the form sent none. */
        public String attribute(int slot) {
            return atrb == null || slot > atrb.size() ? null : atrb.get(slot - 1);
        }

        /** The command of the service: it takes the texts of the wire; a value that was left empty stays empty (the service defaults it). */
        CodeCommand command() {
            return new CodeCommand(token(group), code, nameKo, nameEn, descriptionKo, descriptionEn, sortOrder,
                    token(state), token(direction), atrb);
        }

        /** Whether the checkbox that confirms making a retired code active again is ticked. */
        boolean confirmsReactivation() {
            return confirmReactivation != null;
        }

        private static String token(Token value) {
            return value == null ? null : value.token();
        }
    }

    private final CodeScreens screens;
    private final Pages pages;
    private final FormErrors forms;

    public CodesController(CodeScreens screens, Pages pages, FormErrors forms) {
        this.screens = screens;
        this.pages = pages;
        this.forms = forms;
    }

    @GetMapping("/codes")
    String page(Model model) {
        pages.fill(model, screens.page());
        return "codes";
    }

    @PostMapping("/codes")
    String set(@Valid @ModelAttribute CodeForm form, BindingResult errors, OwnerIdentity actor,
            HttpServletRequest request, RedirectAttributes flash) {
        screens.set(form.command(), form.confirmsReactivation(), actor, form,
                pages.failureAfter(request, "codes", forms.pending(errors)));
        flash.addFlashAttribute("flashKey", "flash.codeSaved");
        return "redirect:/codes";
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
