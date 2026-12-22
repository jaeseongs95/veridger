// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.DetailScreens;
import org.veridger.application.admin.DetailScreens.StatusForm;
import org.veridger.application.admin.ListScreens;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** The specifications of a project (filtered, paged) and the detail of one with its deliverables and recent history. */
@Controller
public class SpecsController {

    /** The filters and the paging position of the specification list. */
    public record SpecFilter(@Nullable String project, @Nullable String status, @Nullable String priority, @Nullable String owner, @Nullable String attention,
            @Nullable String milestone, @Nullable Integer limit, @Nullable String cursor, @Nullable String back) {

        /** The narrowing and the page the screen is asked for. */
        ListScreens.SpecRequest request() {
            return new ListScreens.SpecRequest(project, status, priority, owner, attention, milestone,
                    Paging.limitOf(limit), cursor);
        }
    }

    private final ListScreens lists;
    private final DetailScreens details;
    private final ListPages listPages;
    private final Pages pages;

    public SpecsController(ListScreens lists, DetailScreens details, ListPages listPages, Pages pages) {
        this.lists = lists;
        this.details = details;
        this.listPages = listPages;
        this.pages = pages;
    }

    @GetMapping("/specs")
    String list(@ModelAttribute("filter") SpecFilter filter, @ModelAttribute("dates") ListDateFilter dates,
            Model model) {
        pages.fill(model, listPages.specs(filter, dates, lists.specs(filter.request(), dates.query(false))));
        return "specs";
    }

    /**
     * The page of one specification. The id is a query parameter and not a path segment: specification ids may be free
     * text containing characters (a slash, a number sign, a question mark) that a path segment cannot carry.
     */
    @GetMapping("/specs/detail")
    String detail(@RequestParam("id") String id, Model model) {
        pages.fill(model, details.spec(id));
        return "spec";
    }

    @PostMapping("/specs/milestones")
    String milestone(@RequestParam("id") String id, @RequestParam String name,
            @RequestParam(defaultValue = "false") boolean remove, HttpServletRequest request,
            RedirectAttributes flash) {
        details.changeSpecMilestone(id, name, remove, pages.failure(request, "spec"));
        flash.addFlashAttribute("flashKey", "milestones.itemLinkSaved");
        flash.addAttribute("id", id);
        return "redirect:/specs/detail#project-milestones";
    }

    /** The owner moves the specification to another state; a refusal shows the page again with the reason. */
    @PostMapping("/specs/status")
    String status(@RequestParam("id") String id, @RequestParam(required = false) Long version,
            @RequestParam(required = false) String to, @RequestParam(required = false) String reason,
            @RequestParam(required = false) String operationKey,
            @RequestParam(required = false) String verificationWaivedReason, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        details.changeSpecStatus(owner, new StatusForm(HistoryEntity.SPEC, id, version, to, reason, operationKey,
                verificationWaivedReason),
                pages.failure(request, "spec", Pages.REASON_INPUTS));
        flash.addFlashAttribute("flashKey", "status.changed");
        flash.addAttribute("id", id);
        return "redirect:/specs/detail";
    }
}
