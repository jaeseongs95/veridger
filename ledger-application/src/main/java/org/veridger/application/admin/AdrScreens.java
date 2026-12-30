// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.admin.DetailScreens.StatusForm;
import org.veridger.application.admin.ListScreens.ListScreen;
import org.veridger.application.read.AdrReadService;
import org.veridger.application.read.AdrReadService.AdrDetail;
import org.veridger.application.read.AdrReadService.AdrItem;
import org.veridger.application.read.AdrReadService.ChainEntry;
import org.veridger.application.read.Page;
import org.veridger.application.write.AdrService;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The screens of the architecture decision records at the console: the list of a project and the detail of one record, and
 * the one write the console makes on a record, a decision of the owner (accept or reject a proposed record, deprecate an
 * accepted one). Records are written and superseded by agents through MCP.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class AdrScreens {

    /** How far the detail shows the supersede chain on each side before the rest is folded. */
    public static final int CHAIN_NEAR = 2;

    /** The narrowing and the page of the list; blank values are absent, a blank status is the default (valid). */
    public record AdrRequest(@Nullable String project, @Nullable List<String> status, @Nullable String query, int limit,
            @Nullable String cursor) {
    }

    private final ChoiceLists choices;
    private final AdrReadService adrs;
    private final AdrService writes;

    /** The list page of a project; no page when no project can be listed. */
    public ListScreen<AdrItem> list(AdrRequest request) {
        return list(request, AdrReadService.Order.NEWEST);
    }

    /** The list page of a project in {@code order}. */
    public ListScreen<AdrItem> list(AdrRequest request, AdrReadService.Order order) {
        ProjectChoice project = choices.project(request.project());
        if (project.selected() == null) {
            return new ListScreen<>(project, Map.of(), null);
        }
        Page<AdrItem> page = adrs.list(new AdrReadService.ListQuery(project.selected(), null,
                request.query(), request.limit(), request.cursor()), request.status(), order);
        return new ListScreen<>(project, Map.of(), page);
    }

    /**
     * The detail page of a record: the record ({@code adr}), the part of its chain near it ({@code chainNear}: up to
     * {@link #CHAIN_NEAR} records on each side) and whether more of it is folded ({@code chainFolded}), and the panel of the
     * decision of the owner.
     */
    public PageModel detail(String id) {
        return withStatusPanel(adrs.detail(id), null);
    }

    /** Moves the record as the signed-in owner; a refusal shows the page again with the form as it was sent. */
    @Transactional
    public void changeStatus(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure) {
        failure.show(() -> withStatusPanel(adrs.detail(form.id()), form));
        writes.change(owner, FormOperationKey.required(form.operationKey()), form.id(), form.version(), form.to(),
                form.reason());
    }

    private PageModel withStatusPanel(AdrDetail adr, @Nullable StatusForm refused) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("adr", adr);
        model.put("changeTotal", adrs.changeCount(adr.id()));
        List<ChainEntry> near = adr.chain().entries().stream().filter(entry -> Math.abs(entry.depth()) <= CHAIN_NEAR)
                .toList();
        model.put("chainNear", near);
        // a truncated chain holds more records than the near part, so it is folded as well
        model.put("chainFolded", near.size() < adr.chain().entries().size());
        List<String> targets = AdrService.consoleTargets(AdrStatus.valueOf(adr.status())).stream().map(Enum::name)
                .toList();
        model.put("statusChoices", new ItemStatusService.Choices(HistoryEntity.ADR.token(), adr.id(), adr.status(),
                adr.version(), targets, null));
        DetailScreens.putStatusForm(model, refused);
        return PageModel.of(model);
    }
}
