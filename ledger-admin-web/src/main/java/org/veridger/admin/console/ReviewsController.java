// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.beans.PropertyEditorSupport;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Controller;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.application.admin.ReviewScreens;
import org.veridger.domain.value.OwnerIdentity;

/** The independent review of the console: the work that waits for a reviewer or was returned, and the guidelines of the owner. */
@Controller
@RequiredArgsConstructor
public class ReviewsController {

    /** The input of the guidelines form by the wire path of a failure. */
    static final Map<String, String> INPUTS = Map.of("guidelines", "guidelines");

    /** The narrowing and the paging position of the list; an absent project means every project. */
    public record ReviewFilter(@Nullable String project, @Nullable String show, @Nullable Integer limit, @Nullable String cursor,
            @Nullable String back) {

        ReviewScreens.ReviewRequest request() {
            return new ReviewScreens.ReviewRequest(project, show, Paging.limitOf(limit), cursor);
        }
    }

    /** What the guidelines form sends: the text and the version that the owner read, none before the first saving. */
    public record GuidelinesInput(@Nullable String guidelines, @Nullable Long version) {

        ReviewScreens.GuidelinesForm form() {
            return new ReviewScreens.GuidelinesForm(guidelines, version == null ? 0 : version);
        }
    }

    private final ReviewScreens screens;
    private final ListPages listPages;
    private final Pages pages;

    /**
     * A reviewer reads the guidelines exactly as the owner wrote them, so their text is not trimmed as the texts of the other forms
     * are: an indented first line and the line break at the end stay.
     */
    @InitBinder("sentGuidelines")
    void keepTextAsWritten(WebDataBinder binder) {
        binder.registerCustomEditor(String.class, new PropertyEditorSupport() {
            @Override
            public void setAsText(String text) {
                setValue(text);
            }
        });
    }

    /** The list; {@code kind} keeps one kind of record and {@code q} searches the titles and IDs. */
    @GetMapping("/reviews")
    ModelAndView list(@ModelAttribute("filter") ReviewFilter filter, @RequestParam(name = "kind", required = false) String kind,
            @RequestParam(name = "q", required = false) String q) {
        return pages.page("reviews", listPages.reviews(filter, StringUtils.hasText(kind) || StringUtils.hasText(q)
                ? screens.search(filter.request(), kind, q) : screens.reviews(filter.request())));
    }

    @GetMapping("/reviews/guidelines")
    ModelAndView guidelines() {
        return pages.page("review-guidelines", screens.guidelines());
    }

    /** Saves the guidelines; a refusal shows the page again with the text that was sent. */
    @PostMapping("/reviews/guidelines")
    String save(@ModelAttribute("sentGuidelines") GuidelinesInput input, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        screens.save(input.form(), owner, pages.failure(request, "review-guidelines", INPUTS));
        return FlashKeys.redirect(flash, "reviewGuidelines.saved", "/reviews/guidelines");
    }
}
