// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.DeliverableScreens;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

/** The deliverables of every project, filtered and paged, and the page of one deliverable with its attachment (read only). */
@Controller
public class DeliverablesController {

    /** The filters and the paging position of the deliverable list; an absent project means every project. */
    public record DeliverableFilter(@Nullable String project, @Nullable String milestone, @Nullable String target, @Nullable String kind, @Nullable String check,
            @Nullable String attachment, @Nullable String targetId, @Nullable Integer limit, @Nullable String cursor, @Nullable String back) {

        /** The narrowing and the page the screen is asked for. */
        DeliverableScreens.DeliverableRequest request() {
            return new DeliverableScreens.DeliverableRequest(project, milestone, target, kind, check, attachment, targetId,
                    Paging.limitOf(limit), cursor);
        }
    }

    private final DeliverableScreens screens;
    private final ListPages listPages;
    private final Pages pages;

    public DeliverablesController(DeliverableScreens screens, ListPages listPages, Pages pages) {
        this.screens = screens;
        this.listPages = listPages;
        this.pages = pages;
    }

    @GetMapping("/deliverables")
    String list(@ModelAttribute("filter") DeliverableFilter filter, @ModelAttribute("dates") ListDateFilter dates,
            Model model) {
        pages.fill(model, listPages.deliverables(filter, dates, screens.deliverables(filter.request(), dates.query(true))));
        return "deliverables";
    }

    /** One deliverable; {@code from} is the address of the list page it was opened from, for the way back. */
    @GetMapping("/deliverables/{id}")
    String detail(@PathVariable("id") String id, @RequestParam(name = "from", required = false) String from, Model model) {
        pages.fill(model, listPages.deliverable(screens.deliverable(id), from));
        return "deliverable";
    }
}
