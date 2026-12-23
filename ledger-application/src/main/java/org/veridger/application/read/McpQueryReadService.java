// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.gate.ReadGate;

/**
 * {@link ReadGate}-enforcing MCP facade for search, attention, statistics, history, and verification reads. Each MCP
 * tool adapter invokes a single method here in one read-only transaction.
 */
@Service
@Transactional(readOnly = true)
public class McpQueryReadService {

    private final ReadGate readGate;
    private final SearchService search;
    private final AttentionService attention;
    private final StatsService stats;
    private final HistoryService history;
    private final VerificationReadService verifications;

    public McpQueryReadService(ReadGate readGate, SearchService search, AttentionService attention,
            StatsService stats, HistoryService history, VerificationReadService verifications) {
        this.readGate = readGate;
        this.search = search;
        this.attention = attention;
        this.stats = stats;
        this.history = history;
        this.verifications = verifications;
    }

    public Page<SearchService.Hit> search(String actor, SearchService.SearchQuery query) {
        ReadGate.ReadSession session = readGate.openProjectsRead(actor, query.project());
        return search.search(query, session.allowedProjects());
    }

    public Page<AttentionService.HydratedItem> attention(String actor, AttentionService.AttentionQuery query,
            Boolean includeContext) {
        ReadGate.ReadSession session = readGate.openProjectsRead(actor, query.project());
        return attention.attentionPage(query, includeContext, session.allowedProjects());
    }

    public StatsService.Stats stats(String actor, StatsService.StatsQuery query) {
        ReadGate.ReadSession session = readGate.openProjectsRead(actor, query.project());
        return stats.stats(query, session.allowedProjects());
    }

    public HistoryService.HistoryPage history(String actor, HistoryService.HistoryQuery query) {
        ReadGate.ReadSession session = readGate.openProjectsRead(actor, query.project());
        return history.history(query, session.allowedProjects(), readGate.allowedProjectsOf(session.author()));
    }

    public VerificationReadService.Detail verification(String actor, String id) {
        ReadGate.ReadSession session = readGate.openAnyRead(actor);
        return verifications.detail(id, session.allowedProjects());
    }

    public VerificationReadService.ListPage verifications(String actor, VerificationReadService.Query query) {
        ReadGate.ReadSession session = readGate.openProjectsRead(actor, query.project());
        return verifications.list(query, session.allowedProjects());
    }
}
