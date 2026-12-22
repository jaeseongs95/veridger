// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.VerificationScreens;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The verification records of every project (filtered, paged) with the completions that waived one, the page of one record, and its
 * retraction by the owner.
 */
@Controller
public class VerificationsController {

    /** The filters and the paging position of the list; an absent project means every project. */
    public record VerificationFilter(@Nullable String project, @Nullable String show, @Nullable String targetKind, @Nullable String target, @Nullable String actor,
            @Nullable String period, @Nullable String since, @Nullable Boolean latest, @Nullable Integer limit, @Nullable String cursor, @Nullable String back) {

        VerificationScreens.VerificationRequest request() {
            return new VerificationScreens.VerificationRequest(project, show, targetKind, target, actor, Paging.limitOf(limit),
                    cursor, period, since, Boolean.TRUE.equals(latest));
        }
    }

    private final VerificationScreens screens;
    private final ListPages listPages;
    private final Pages pages;

    public VerificationsController(VerificationScreens screens, ListPages listPages, Pages pages) {
        this.screens = screens;
        this.listPages = listPages;
        this.pages = pages;
    }

    @GetMapping("/verifications")
    String list(@ModelAttribute("filter") VerificationFilter filter, Model model) {
        pages.fill(model, listPages.verifications(filter, screens.verifications(filter.request())));
        return "verifications";
    }

    /** One record; {@code from} is the address of the list page it was opened from, for the way back. */
    @GetMapping("/verifications/{id}")
    String detail(@PathVariable("id") String id, @RequestParam(name = "from", required = false) String from, Model model) {
        pages.fill(model, listPages.verification(screens.verification(id), from));
        return "verification";
    }

    /** The owner retracts the record for a reason (D-V3); a refusal shows the page again with the reason of it. */
    @PostMapping("/verifications/{id}/retract")
    String retract(@PathVariable("id") String id, @RequestParam(required = false) String reason,
            @RequestParam(required = false) String operationKey, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        screens.retract(owner, new VerificationScreens.RetractForm(id, reason, operationKey),
                pages.failureFrom(request, "verification", Pages.REASON_INPUTS,
                        page -> listPages.verification(page, null)));
        flash.addFlashAttribute("flashKey", "verification.retract.done");
        return "redirect:/verifications/{id}";
    }
}
