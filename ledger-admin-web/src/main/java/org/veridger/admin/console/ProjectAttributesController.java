// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.ProjectAttributeScreens;
import org.veridger.application.admin.ProjectAttributeService.DefinitionCommand;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.beans.propertyeditors.StringTrimmerEditor;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.admin.web.AdminHttpExceptionAdvice;

/**
 * The definitions of the project attributes (owner only): the list, retired ones included, and the form that adds or changes
 * one. A definition is never deleted; one that is no longer used is set to INACTIVE. The system attributes keep their name,
 * format and code group.
 */
@Controller
public class ProjectAttributesController {

    /**
     * The form, as texts of the wire; the service checks every value. The yes/no choices come as {@code true} or {@code false};
     * one left empty keeps the value the definition has (a new definition takes no). A text the form did not send is null and
     * keeps what the definition has; one sent empty is empty ({@link #keepEmptyTexts}): a required one is refused, any other
     * is cleared.
     */
    public record DefinitionForm(@Nullable String name, @Nullable String nameKo, @Nullable String nameEn, @Nullable String type, @Nullable String codeGroup, @Nullable Boolean multi,
            @Nullable Boolean main, @Nullable Boolean required, @Nullable Integer maxCount, @Nullable String defaultValue, @Nullable String showWhen, @Nullable Integer sortOrder,
            @Nullable String state, @Nullable Long version) {

        DefinitionCommand command() {
            return new DefinitionCommand(name, nameKo, nameEn, type, codeGroup, multi, main, required, maxCount,
                    defaultValue, showWhen, sortOrder, state, version);
        }
    }

    /** The inputs of the form by the wire path of the failure that names them. */
    private static final Map<String, String> INPUTS = Map.ofEntries(Map.entry("attr_name", "name"),
            Map.entry("val_type", "type"), Map.entry("code_group", "codeGroup"), Map.entry("multi_use", "multi"),
            Map.entry("main_use", "main"), Map.entry("max_count", "maxCount"), Map.entry("show_when", "showWhen"),
            Map.entry("default_val", "defaultValue"), Map.entry("name_ko", "nameKo"), Map.entry("name_en", "nameEn"),
            Map.entry("state", "state"),
            Map.entry(AdminHttpExceptionAdvice.TAKEN_VALUE, "name"));

    private final ProjectAttributeScreens screens;
    private final Pages pages;

    public ProjectAttributesController(ProjectAttributeScreens screens, Pages pages) {
        this.screens = screens;
        this.pages = pages;
    }

    /**
     * The service takes null as "keep the value", so a text that the owner emptied must not become null here as it does in the
     * other forms: the change would be left out and reported as saved.
     */
    @InitBinder("definitionForm")
    void keepEmptyTexts(WebDataBinder binder) {
        binder.registerCustomEditor(String.class, new StringTrimmerEditor(false));
    }

    @GetMapping("/project-attributes")
    ModelAndView page() {
        return pages.page("project-attributes", screens.page());
    }

    @PostMapping("/project-attributes")
    String define(@ModelAttribute DefinitionForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        screens.define(form.command(), actor, form, pages.failure(request, "project-attributes", INPUTS));
        return FlashKeys.redirect(flash, "flash.attributeSaved", "/project-attributes");
    }
}
