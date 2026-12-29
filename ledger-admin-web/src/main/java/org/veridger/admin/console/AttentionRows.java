// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;
import org.veridger.admin.console.OverviewService.AttentionRow;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.application.read.AttentionService;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.value.AuthorId;

/** The rows of the attention list of the overview, with their texts in the language of the page. */
@Component
@RequiredArgsConstructor
class AttentionRows {

    private final SessionAliasService aliases;
    private final Labels labels;
    private final Links links;
    private final MessageSource messages;

    List<AttentionRow> of(List<AttentionService.HydratedItem> hydrated, Map<String, String> names) {
        Map<String, LedgerSession> owners = sessionsOfOwners(hydrated);
        Locale locale = LocaleContextHolder.getLocale();
        String none = Objects.requireNonNullElse(messages.getMessage("common.noneValue", null, "—", locale), "—");
        List<AttentionRow> rows = new ArrayList<>(hydrated.size());
        for (AttentionService.HydratedItem item : hydrated) {
            String kLabel = labels.attention(item.kind());
            String eLabel = labels.entity(item.entity());
            String href = Objects.toString(links.historyItemHref(item.entity(), item.id()), "");
            String owner = item.owner() == null ? none : ownerLabel(item.owner(), owners.get(item.owner()));
            String updatedIso = item.updatedAt() == null ? "" : item.updatedAt().toString();
            String projName = names.getOrDefault(item.projectId(), item.projectId());
            rows.add(new AttentionRow(item.kind(), kLabel, item.entity(), eLabel, item.id(), href,
                    Objects.toString(item.title(), ""), owner, updatedIso, item.projectId(), projName));
        }
        return rows;
    }

    /** The latest generation of each session that owns a row, by its author, read with one query. */
    private Map<String, LedgerSession> sessionsOfOwners(List<AttentionService.HydratedItem> hydrated) {
        List<String> authors = hydrated.stream().map(AttentionService.HydratedItem::owner).filter(Objects::nonNull)
                .filter(AuthorId::isSessionId).distinct().toList();
        // the generations of an author come in their order, so the later one is kept
        return aliases.sessionsFor(authors).stream()
                .collect(Collectors.toMap(LedgerSession::author, Function.identity(), (_, newer) -> newer));
    }

    /** The alias of the session that owns a row, or the author where it has none. */
    private static String ownerLabel(String author, @Nullable LedgerSession session) {
        String alias = session == null ? null : session.alias();
        return alias == null ? author : alias;
    }

    String label(AttentionKind kind) {
        return labels.attention(kind.name());
    }
}
