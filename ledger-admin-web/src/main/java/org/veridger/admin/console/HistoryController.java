// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.ListScreens;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;

/** The append-only history, filtered and paged with an optional date order. */
@Controller
public class HistoryController {

    /** The filters and the paging position of the history list; an absent project means every project. */
    public record HistoryFilter(@Nullable String project, @Nullable String entity, @Nullable String entityId, @Nullable String op, @Nullable String authorId,
            @Nullable String milestone, @Nullable Integer limit, @Nullable String cursor, @Nullable String back) {

        /** The narrowing and the page the screen is asked for. */
        ListScreens.HistoryRequest request() {
            return new ListScreens.HistoryRequest(project, entity, entityId, op, authorId, milestone,
                    Paging.limitOf(limit), cursor);
        }
    }

    private final ListScreens screens;
    private final ListPages listPages;
    private final Pages pages;

    public HistoryController(ListScreens screens, ListPages listPages, Pages pages) {
        this.screens = screens;
        this.listPages = listPages;
        this.pages = pages;
    }

    @GetMapping("/history")
    String list(@ModelAttribute("filter") HistoryFilter filter, @ModelAttribute("dates") ListDateFilter dates,
            Model model) {
        pages.fill(model, listPages.history(filter, dates, screens.history(filter.request(), dates.query(true))));
        return "history";
    }
}
