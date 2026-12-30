// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.List;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.DetailScreens;
import org.veridger.application.admin.DetailScreens.StatusForm;
import org.veridger.application.admin.ListScreens;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** The specifications of a project (filtered, paged) and the detail of one with its deliverables and recent history. */
@Controller
@RequiredArgsConstructor
public class SpecsController {

    /** The filters and the paging position of the specification list. */
    public record SpecFilter(@Nullable String project, @Nullable List<String> status, @Nullable List<String> priority, @Nullable List<String> owner, @Nullable List<String> attention,
            @Nullable String milestone, @Nullable Integer limit, @Nullable String cursor, @Nullable String back,
            @Nullable String q) {

        /** The narrowing and the page the screen is asked for. */
        ListScreens.SpecRequest request() {
            return new ListScreens.SpecRequest(project, status, priority, owner, attention, milestone,
                    Paging.limitOf(limit), cursor, q);
        }
    }

    private final ListScreens lists;
    private final DetailScreens details;
    private final ListPages listPages;
    private final Pages pages;

    @GetMapping("/specs")
    ModelAndView list(@ModelAttribute("filter") SpecFilter filter, @ModelAttribute("dates") ListDateFilter dates) {
        return pages.page("specs", listPages.specs(filter, dates, lists.specs(filter.request(), dates.query(false))));
    }

    /**
     * The page of one specification. The id is a query parameter and not a path segment: specification ids may be free
     * text containing characters (a slash, a number sign, a question mark) that a path segment cannot carry.
     */
    @GetMapping("/specs/detail")
    ModelAndView detail(@RequestParam("id") String id) {
        return pages.page("spec", details.spec(id));
    }

    @PostMapping("/specs/milestones")
    String milestone(@RequestParam("id") String id, @RequestParam String name,
            @RequestParam(defaultValue = "false") boolean remove, HttpServletRequest request,
            RedirectAttributes flash) {
        details.changeSpecMilestone(id, name, remove, pages.failure(request, "spec"));
        flash.addAttribute("id", id);
        return FlashKeys.redirect(flash, "milestones.itemLinkSaved", "/specs/detail#project-milestones");
    }

    /** The owner moves the specification to another state; a refusal shows the page again with the reason. */
    @PostMapping("/specs/status")
    String status(@RequestParam("id") String id, @RequestParam(required = false) Long version,
            @RequestParam(required = false) String to, @RequestParam(required = false) String reason,
            @RequestParam(required = false) String operationKey,
            @RequestParam(required = false) String verificationWaivedReason,
            @RequestParam(required = false) String testsWaivedReason, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        details.changeSpecStatus(owner, new StatusForm(HistoryEntity.SPEC, id, version, to, reason, operationKey,
                verificationWaivedReason, testsWaivedReason, null),
                pages.failure(request, "spec", Pages.REASON_INPUTS));
        flash.addAttribute("id", id);
        return FlashKeys.redirect(flash, "status.changed", "/specs/detail");
    }
}
