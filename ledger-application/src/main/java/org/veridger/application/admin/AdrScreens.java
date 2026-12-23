// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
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
import org.veridger.application.read.DetailService;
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
public class AdrScreens {

    /** How far the detail shows the supersede chain on each side before the rest is folded. */
    public static final int CHAIN_NEAR = 2;

    /** The narrowing and the page of the list; blank values are absent, a blank status is the default (valid). */
    public record AdrRequest(@Nullable String project, @Nullable String status, @Nullable String query, int limit,
            @Nullable String cursor) {
    }

    private final ChoiceLists choices;
    private final AdrReadService adrs;
    private final AdrService writes;
    private final PageSessions pageSessions;

    public AdrScreens(ChoiceLists choices, AdrReadService adrs, AdrService writes, PageSessions pageSessions) {
        this.choices = choices;
        this.adrs = adrs;
        this.writes = writes;
        this.pageSessions = pageSessions;
    }

    /** The list page of a project; no page when no project can be listed. */
    public ListScreen<AdrItem> list(AdrRequest request) {
        ProjectChoice project = choices.project(request.project());
        if (project.selected() == null) {
            return new ListScreen<>(project, Map.of(), null, null);
        }
        Page<AdrItem> page = adrs.list(new AdrReadService.ListQuery(project.selected(), request.status(),
                request.query(), request.limit(), request.cursor()));
        return new ListScreen<>(project, Map.of(), page, null);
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
        List<ChainEntry> near = adr.chain().entries().stream().filter(entry -> Math.abs(entry.depth()) <= CHAIN_NEAR)
                .toList();
        model.put("chainNear", near);
        // a truncated chain holds more records than the near part, so it is folded as well
        model.put("chainFolded", near.size() < adr.chain().entries().size());
        List<String> targets = AdrService.consoleTargets(AdrStatus.valueOf(adr.status())).stream().map(Enum::name)
                .toList();
        model.put("statusChoices", new ItemStatusService.Choices(HistoryEntity.ADR.token(), adr.id(), adr.status(),
                adr.version(), targets, null));
        model.put("statusOperationKey", refused == null ? FormOperationKey.fresh()
                : FormOperationKey.forForm(refused.operationKey()));
        if (refused != null) {
            model.put("statusForm", refused);
            model.put("statusFormFailed", true);
        }
        return new PageModel(model, pageSessions.of(Stream.concat(Stream.of(adr.createdBy(), adr.ownerActorId()),
                adr.recentChanges().stream().map(DetailService.ChangeSummary::author))));
    }
}
