// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;
import org.veridger.admin.console.OverviewService.AttentionRow;
import org.veridger.application.admin.PageSessions;
import org.veridger.application.read.AttentionService;
import org.veridger.domain.rule.AttentionKind;

/** The rows of the attention list of the overview, with their texts in the language of the page. */
@Component
@RequiredArgsConstructor
class AttentionRows {

    private final PageSessions pageSessions;
    private final Labels labels;
    private final Links links;
    private final SessionNames sessionNames;
    private final MessageSource messages;

    List<AttentionRow> of(List<AttentionService.HydratedItem> hydrated, Map<String, String> names) {
        sessionNames.use(pageSessions.of(hydrated.stream().map(AttentionService.HydratedItem::owner)));
        Locale locale = LocaleContextHolder.getLocale();
        String none = Objects.requireNonNullElse(messages.getMessage("common.noneValue", null, "—", locale), "—");
        List<AttentionRow> rows = new ArrayList<>(hydrated.size());
        for (AttentionService.HydratedItem item : hydrated) {
            String kLabel = labels.attention(item.kind());
            String eLabel = labels.entity(item.entity());
            String href = Objects.toString(links.historyItemHref(item.entity(), item.id()), "");
            String owner = item.owner() == null ? none : sessionNames.label(item.owner());
            String updatedIso = item.updatedAt() == null ? "" : item.updatedAt().toString();
            String projName = names.getOrDefault(item.projectId(), item.projectId());
            rows.add(new AttentionRow(item.kind(), kLabel, item.entity(), eLabel, item.id(), href,
                    Objects.toString(item.title(), ""), owner, updatedIso, item.projectId(), projName));
        }
        return rows;
    }

    String label(AttentionKind kind) {
        return labels.attention(kind.name());
    }
}
