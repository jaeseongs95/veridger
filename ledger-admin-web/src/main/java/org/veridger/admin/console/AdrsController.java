// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.AdrScreens;
import org.veridger.application.admin.DetailScreens.StatusForm;
import org.veridger.application.read.AdrReadService;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The architecture decision records of a project (filtered, paged, newest number first) and the detail of one record with
 * its supersede chain, its links and its recent history. The owner may decide a record here; writing and superseding stay
 * with the agents (MCP).
 */
@Controller
@RequiredArgsConstructor
public class AdrsController {

    /** The filters and the paging position of the list; a blank status is the default, the records in force or proposed. */
    public record AdrFilter(@Nullable String project, @Nullable List<String> status, @Nullable String q, @Nullable Integer limit, @Nullable String cursor, @Nullable String back) {

        /** The narrowing and the page the screen is asked for. */
        AdrScreens.AdrRequest request() {
            return new AdrScreens.AdrRequest(project, status, q, Paging.limitOf(limit), cursor);
        }
    }

    /** The column the list is ordered by ({@code created} or {@code decided}) and its direction; both blank for the newest first. */
    public record AdrOrder(@Nullable String sort, @Nullable String direction) {

        static final String CREATED = "created";
        static final String DECIDED = "decided";

        AdrReadService.Order order() {
            boolean ascending = direction != null && SortDirection.fromWireValue(direction)
                    .orElseThrow(() -> ValidationException.invalid("direction", ValidationReason.UNKNOWN_VALUE,
                            SortDirection.wireValues(), direction)) == SortDirection.ASC;
            if (sort == null || sort.isEmpty() || CREATED.equals(sort)) {
                return ascending ? AdrReadService.Order.OLDEST : AdrReadService.Order.NEWEST;
            }
            if (DECIDED.equals(sort)) {
                return ascending ? AdrReadService.Order.DECIDED_OLDEST : AdrReadService.Order.DECIDED_NEWEST;
            }
            throw ValidationException.invalid("sort", ValidationReason.UNKNOWN_VALUE, List.of(CREATED, DECIDED), sort);
        }
    }

    private final AdrScreens screens;
    private final ListPages listPages;
    private final Pages pages;

    @GetMapping("/adrs")
    ModelAndView list(@ModelAttribute("filter") AdrFilter filter, @ModelAttribute("order") AdrOrder order) {
        return pages.page("adrs", listPages.adrs(filter, order, screens.list(filter.request(), order.order())));
    }

    /** The page of one record; the id ({@code <CODE>-ADR-NNNN}) is a path segment. */
    @GetMapping("/adrs/{id}")
    ModelAndView detail(@PathVariable String id) {
        return pages.page("adr", screens.detail(id));
    }

    /** The owner decides the record; a refusal shows the page again with the reason. */
    @PostMapping("/adrs/{id}/status")
    String status(@PathVariable String id, @RequestParam(required = false) Long version,
            @RequestParam(required = false) String to, @RequestParam(required = false) String reason,
            @RequestParam(required = false) String operationKey, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        screens.changeStatus(owner, new StatusForm(HistoryEntity.ADR, id, version, to, reason, operationKey, null, null, null),
                pages.failure(request, "adr", Pages.REASON_INPUTS));
        flash.addAttribute("id", id);
        return FlashKeys.redirect(flash, "status.changed", "/adrs/{id}");
    }
}
