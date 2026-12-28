// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.application.admin.PurposeScreens;
import org.veridger.domain.value.OwnerIdentity;

/** The purposes of a project: the owner confirms, refuses or retires them, and sees where they stand in a milestone. */
@Controller
@RequiredArgsConstructor
public class PurposesController {

    /** The project and milestone of the page. */
    public record PurposeFilter(@Nullable String project, @Nullable String milestone) {
    }

    /** What a decision form sends. */
    public record DecisionInput(@Nullable String project, @Nullable String id, @Nullable String action, @Nullable Long version,
            @Nullable String milestone, @Nullable String operationKey) {
    }

    private final PurposeScreens screens;
    private final Pages pages;

    @GetMapping("/purposes")
    ModelAndView list(@ModelAttribute("filter") PurposeFilter filter) {
        return pages.page("purposes", screens.purposes(new PurposeScreens.PurposeRequest(filter.project(), filter.milestone())));
    }

    @PostMapping("/purposes/decide")
    String decide(@ModelAttribute DecisionInput input, OwnerIdentity owner, HttpServletRequest request, RedirectAttributes flash) {
        PurposeScreens.Decided decided = screens.decide(new PurposeScreens.DecisionForm(input.project(), input.id(), input.action(), input.version(),
                input.milestone(), input.operationKey()), owner, pages.failure(request, "purposes"));
        Map<String, @Nullable String> shown = new LinkedHashMap<>();
        shown.put("project", input.project());
        shown.put("milestone", input.milestone());
        String back = Links.address("/purposes", shown);
        String message = switch (decided.action()) {
            case CONFIRM -> "purposes.decided.confirm";
            case REFUSE -> "purposes.decided.refuse";
            case RETIRE -> "purposes.decided.retire";
            case PROPOSE, PROPOSE_RETIRE -> throw new IllegalStateException("Not a decision of the owner: " + decided.action());
        };
        return FlashKeys.redirect(flash, new FlashKeys.FlashMessage(message, List.of(decided.id())), back);
    }
}
