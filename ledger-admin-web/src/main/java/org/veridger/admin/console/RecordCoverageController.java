// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.servlet.ModelAndView;
import org.veridger.application.admin.RecordCoverageScreens;

/** How far the records of a milestone or of a project are checked by their test cases. */
@Controller
@RequiredArgsConstructor
public class RecordCoverageController {

    /**
     * The project, milestone, kind and standing of the page; {@code withoutRegression} keeps the issues without a case of their
     * own, and {@code list} opens what one count is made of, of one {@code record} or of the whole kind.
     */
    public record CoverageFilter(@Nullable String project, @Nullable String milestone, @Nullable String kind,
            @Nullable String standing, @Nullable Boolean withoutRegression, @Nullable String list, @Nullable String record) {
    }

    private final RecordCoverageScreens screens;
    private final Pages pages;

    @GetMapping("/coverage")
    ModelAndView coverage(@ModelAttribute("filter") CoverageFilter filter) {
        return pages.page("coverage", screens.coverage(new RecordCoverageScreens.CoverageRequest(filter.project(),
                filter.milestone(), filter.kind(), filter.standing(), Boolean.TRUE.equals(filter.withoutRegression()),
                filter.list(), filter.record())));
    }
}
