// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.DeliverableScreens;
import org.springframework.stereotype.Controller;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;

/** The deliverables of every project, filtered and paged, and the page of one deliverable with its attachment (read only). */
@Controller
@RequiredArgsConstructor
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

    /** The list; {@code q} searches the summaries. */
    @GetMapping("/deliverables")
    ModelAndView list(@ModelAttribute("filter") DeliverableFilter filter,
            @ModelAttribute("dates") ListDateFilter dates, @RequestParam(name = "q", required = false) String q) {
        return pages.page("deliverables", listPages.deliverables(filter, dates,
                StringUtils.hasText(q) ? screens.search(filter.request(), dates.query(true), q)
                        : screens.deliverables(filter.request(), dates.query(true))));
    }

    /** One deliverable; {@code from} is the address of the list page it was opened from, for the way back. */
    @GetMapping("/deliverables/{id}")
    ModelAndView detail(@PathVariable("id") String id, @RequestParam(name = "from", required = false) String from) {
        return pages.page("deliverable", listPages.deliverable(screens.deliverable(id), from));
    }
}
