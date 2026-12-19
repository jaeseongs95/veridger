// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.ProjectAttributeScreens;
import org.veridger.application.admin.ProjectAttributeService.DefinitionCommand;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The definitions of the project attributes (owner only): the list, retired ones included, and the form that adds or changes
 * one. A definition is never deleted; one that is not used any more is set to INACTIVE. The system attributes keep their name,
 * format and code group.
 */
@Controller
public class ProjectAttributesController {

    /**
     * The form, as texts of the wire; the service checks every value. The yes/no choices come as {@code true} or {@code false};
     * one left empty keeps the value the definition has (a new definition takes no).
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
    private static final Map<String, String> INPUTS = Map.of("attr_name", "name", "val_type", "type", "code_group",
            "codeGroup", "multi_use", "multi", "main_use", "main", "max_count", "maxCount", "show_when", "showWhen",
            "default_val", "defaultValue", "name_ko", "nameKo", "name_en", "nameEn");

    private final ProjectAttributeScreens screens;
    private final Pages pages;

    public ProjectAttributesController(ProjectAttributeScreens screens, Pages pages) {
        this.screens = screens;
        this.pages = pages;
    }

    @GetMapping("/project-attributes")
    String page(Model model) {
        pages.fill(model, screens.page());
        return "project-attributes";
    }

    @PostMapping("/project-attributes")
    String define(@ModelAttribute DefinitionForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        screens.define(form.command(), actor, form, pages.failure(request, "project-attributes", INPUTS));
        flash.addFlashAttribute("flashKey", "flash.attributeSaved");
        return "redirect:/project-attributes";
    }
}
