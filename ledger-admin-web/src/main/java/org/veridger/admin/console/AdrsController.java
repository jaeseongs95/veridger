// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.AdrScreens;
import org.veridger.application.admin.DetailScreens.StatusForm;
import org.veridger.domain.rule.HistoryEntity;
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
 * The architecture decision records of a project (filtered, paged, newest number first) and the detail of one record with
 * its supersede chain, its links and its recent history. The owner may decide a record here; writing and superseding stay
 * with the agents (MCP).
 */
@Controller
public class AdrsController {

    /** The filters and the paging position of the list; a blank status is the default, the records in force or proposed. */
    public record AdrFilter(@Nullable String project, @Nullable String status, @Nullable String q, @Nullable Integer limit, @Nullable String cursor, @Nullable String back) {

        /** The narrowing and the page the screen is asked for. */
        AdrScreens.AdrRequest request() {
            return new AdrScreens.AdrRequest(project, status, q, Paging.limitOf(limit), cursor);
        }
    }

    private final AdrScreens screens;
    private final ListPages listPages;
    private final Pages pages;

    public AdrsController(AdrScreens screens, ListPages listPages, Pages pages) {
        this.screens = screens;
        this.listPages = listPages;
        this.pages = pages;
    }

    @GetMapping("/adrs")
    String list(@ModelAttribute("filter") AdrFilter filter, Model model) {
        pages.fill(model, listPages.adrs(filter, screens.list(filter.request())));
        return "adrs";
    }

    /** The page of one record; the id ({@code <CODE>-ADR-NNNN}) is a path segment. */
    @GetMapping("/adrs/{id}")
    String detail(@PathVariable String id, Model model) {
        pages.fill(model, screens.detail(id));
        return "adr";
    }

    /** The owner decides the record; a refusal shows the page again with the reason. */
    @PostMapping("/adrs/{id}/status")
    String status(@PathVariable String id, @RequestParam(required = false) Long version,
            @RequestParam(required = false) String to, @RequestParam(required = false) String reason,
            @RequestParam(required = false) String operationKey, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        screens.changeStatus(owner, new StatusForm(HistoryEntity.ADR, id, version, to, reason, operationKey),
                pages.failure(request, "adr", Pages.REASON_INPUTS));
        flash.addFlashAttribute("flashKey", "status.changed");
        flash.addAttribute("id", id);
        return "redirect:/adrs/{id}";
    }
}
