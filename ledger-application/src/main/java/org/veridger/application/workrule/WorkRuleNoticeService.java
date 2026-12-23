// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.workrule.WorkRuleModels.RuleNotice;
import org.veridger.application.write.BatchResult;
import org.veridger.application.write.WriteResult;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.value.AuthorId;

/**
 * Dynamically computes {@code rules_notice} entries for MCP write responses (including idempotent replays) without
 * ever storing notices in {@code request_receipt}.
 */
@Service
@Transactional(readOnly = true)
public class WorkRuleNoticeService {

    private final WorkRuleReadService readService;
    private final HistoryRepository history;
    private final EntityLookupRepository lookup;

    public WorkRuleNoticeService(WorkRuleReadService readService, HistoryRepository history,
            EntityLookupRepository lookup) {
        this.readService = readService;
        this.history = history;
        this.lookup = lookup;
    }

    /** Computes notices for a single write result, optionally enriched with extra target project IDs (e.g. dual-project link/move). */
    public List<RuleNotice> forWrite(@Nullable WriteResult result, @Nullable Collection<@Nullable String> extraProjects) {
        if (result == null || result instanceof WriteResult.RulesAckResult) {
            return List.of();
        }
        String authorText = authorOf(result);
        if (!AuthorId.isSessionId(authorText)) {
            return List.of();
        }
        Set<String> projects = new LinkedHashSet<>();
        collectProjects(result, projects);
        if (extraProjects != null) {
            for (String p : extraProjects) {
                if (p != null && !p.isBlank()) {
                    projects.add(p);
                }
            }
        }
        return readService.noticesFor(AuthorId.of(authorText), projects);
    }

    /** Computes notices across all distinct target projects of a {@code ledger_batch} result. */
    public List<RuleNotice> forBatch(@Nullable BatchResult batch, @Nullable Collection<@Nullable String> extraProjects) {
        if (batch == null || batch.results().isEmpty()) {
            return List.of();
        }
        String authorText = null;
        Set<String> projects = new LinkedHashSet<>();
        for (WriteResult r : batch.results()) {
            if (authorText == null) {
                authorText = authorOf(r);
            }
            collectProjects(r, projects);
        }
        if (extraProjects != null) {
            for (String p : extraProjects) {
                if (p != null && !p.isBlank()) {
                    projects.add(p);
                }
            }
        }
        if (!AuthorId.isSessionId(authorText)) {
            return List.of();
        }
        return readService.noticesFor(AuthorId.of(authorText), projects);
    }

    /** Computes notices from MCP output metadata (author, explicit project IDs, history IDs, and linked entity IDs). */
    public List<RuleNotice> forHints(@Nullable String authorText, @Nullable Collection<@Nullable String> projectIds,
            @Nullable Collection<@Nullable Long> historyIds, @Nullable Collection<@Nullable String> entityIds) {
        if (!AuthorId.isSessionId(authorText)) {
            return List.of();
        }
        Set<String> projects = new LinkedHashSet<>();
        if (projectIds != null) {
            for (String p : projectIds) {
                if (p != null && !p.isBlank()) {
                    projects.add(p);
                }
            }
        }
        if (historyIds != null) {
            for (Long hid : historyIds) {
                if (hid != null && hid > 0) {
                    addHistoryProject(hid, projects);
                }
            }
        }
        if (entityIds != null && !entityIds.isEmpty()) {
            projects.addAll(projectsOfEntities(entityIds));
        }
        return readService.noticesFor(AuthorId.of(authorText), projects);
    }

    /** Resolves project IDs for arbitrary entity IDs (issue, spec, task, criterion, adr) for link/move notice coverage. */
    public Set<String> projectsOfEntities(@Nullable Collection<@Nullable String> entityIds) {
        if (entityIds == null || entityIds.isEmpty()) {
            return Set.of();
        }
        List<String> nonBlank = entityIds.stream().filter(id -> id != null && !id.isBlank()).distinct().toList();
        if (nonBlank.isEmpty()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (EntityLookupRepository.TypedFound found : lookup.findAny(nonBlank)) {
            addIfPresent(found.row().projectId(), out);
        }
        return out;
    }

    private void collectProjects(WriteResult result, Set<String> out) {
        switch (result) {
            case WriteResult.SaveResult r -> addHistoryProject(r.historyId(), out);
            case WriteResult.TransitionResult r -> addHistoryProject(r.historyId(), out);
            case WriteResult.RecordDeliverableResult r -> addHistoryProject(r.historyId(), out);
            case WriteResult.RecordCaseResult r -> addHistoryProject(r.historyId(), out);
            case WriteResult.LinkResult r -> addHistoryProject(r.historyId(), out);
            case WriteResult.CorrectResult r -> addHistoryProject(r.historyId(), out);
            case WriteResult.AdrResult r -> addIfPresent(r.projectId(), out);
            case WriteResult.RecordVerificationResult r -> addIfPresent(r.projectId(), out);
            case WriteResult.TestCaseSaveResult r -> addIfPresent(r.projectId(), out);
            case WriteResult.TestSyncResult r -> addIfPresent(r.projectId(), out);
            case WriteResult.TestResultsResult r -> addIfPresent(r.projectId(), out);
            case WriteResult.TestScopeResult r -> addIfPresent(r.projectId(), out);
            case WriteResult.TestWaiverResult r -> addIfPresent(r.projectId(), out);
            case WriteResult.TestTagResult r -> addIfPresent(r.projectId(), out);
            case WriteResult.MilestoneResult r -> addIfPresent(r.projectId(), out);
            case WriteResult.RuleProposeResult r -> addIfPresent(r.projectId(), out);
            case WriteResult.RuleDecideResult r -> addIfPresent(r.projectId(), out);
            case WriteResult.RulesPublishResult r -> addIfPresent(r.projectId(), out);
            case WriteResult.RulesAckResult ignored -> {
            }
        }
    }

    private void addHistoryProject(long historyId, Set<String> out) {
        Optional<HistoryEntry> row = history.findById(historyId);
        if (row.isPresent() && row.orElseThrow().projectId() != null) {
            out.add(row.orElseThrow().projectId());
        }
    }

    private static void addIfPresent(@Nullable String projectId, Set<String> out) {
        if (projectId != null && !projectId.isBlank()) {
            out.add(projectId);
        }
    }

    private static String authorOf(WriteResult result) {
        return switch (result) {
            case WriteResult.SaveResult r -> r.author();
            case WriteResult.TransitionResult r -> r.author();
            case WriteResult.RecordDeliverableResult r -> r.author();
            case WriteResult.RecordCaseResult r -> r.author();
            case WriteResult.LinkResult r -> r.author();
            case WriteResult.CorrectResult r -> r.author();
            case WriteResult.AdrResult r -> r.author();
            case WriteResult.RecordVerificationResult r -> r.author();
            case WriteResult.TestCaseSaveResult r -> r.author();
            case WriteResult.TestSyncResult r -> r.author();
            case WriteResult.TestResultsResult r -> r.author();
            case WriteResult.TestScopeResult r -> r.author();
            case WriteResult.TestWaiverResult r -> r.author();
            case WriteResult.TestTagResult r -> r.author();
            case WriteResult.MilestoneResult r -> r.author();
            case WriteResult.RuleProposeResult r -> r.author();
            case WriteResult.RuleDecideResult r -> r.author();
            case WriteResult.RulesPublishResult r -> r.author();
            case WriteResult.RulesAckResult r -> r.author();
        };
    }
}
