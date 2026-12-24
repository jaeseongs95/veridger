// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.veridger.application.workrule.WorkRuleModels;
import org.veridger.application.workrule.WorkRuleNoticeService;
import org.veridger.domain.error.LedgerException;

/**
 * Dynamically computes and attaches {@code rules_notice} to MCP write responses (including idempotent replays and
 * multi-project batches) at response serialization time, without ever persisting notices in {@code request_receipt}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WorkRuleNoticeEnricher {

    private final WorkRuleNoticeService noticeService;

    /**
     * Enriches a write response DTO with fresh {@code rules_notice} entries when applicable; passes non-write DTOs through. A
     * lookup that fails is logged, and the write is answered as it was stored.
     */
    public Object enrich(Object output, @Nullable Map<String, Object> arguments) {
        if (!(output instanceof WorkRuleOutputs.Noticeable<?>)) {
            return output;
        }
        Set<String> projects = new LinkedHashSet<>();
        List<Long> historyIds = new ArrayList<>();
        Set<String> entities = new LinkedHashSet<>();

        extractFromOutput(output, projects, historyIds, entities);
        String author = authorOf(output);
        extractExtraTargets(arguments, projects, entities);

        List<WorkRuleModels.RuleNotice> notices;
        try {
            notices = noticeService.forHints(author, projects, historyIds, entities);
        } catch (DataAccessException | TransactionException | LedgerException failure) {
            // the write is committed: its answer stands, and an error here would make the caller write again
            LOG.warn("The rules_notice of a committed write could not be looked up; the write is answered without it", failure);
            return output;
        }
        if (notices.isEmpty()) {
            return output;
        }
        List<WorkRuleOutputs.RuleNotice> wire = WorkRuleOutputs.notices(notices);
        return ((WorkRuleOutputs.Noticeable<?>) output).withRulesNotice(wire);
    }

    private static @Nullable String authorOf(Object output) {
        return switch (output) {
            case WriteOutputs.Saved r -> r.author();
            case WriteOutputs.Transitioned r -> r.author();
            case WriteOutputs.DeliverableRecorded r -> r.author();
            case WriteOutputs.CaseRecorded r -> r.author();
            case WriteOutputs.Linked r -> r.author();
            case WriteOutputs.Corrected r -> r.author();
            case WriteOutputs.VerificationRecorded r -> r.author();
            case WriteOutputs.TestCaseSaved r -> r.author();
            case WriteOutputs.TestSynced r -> r.author();
            case WriteOutputs.TestResultsRecorded r -> r.author();
            case WriteOutputs.Batched r -> r.author();
            case AdrOutputs.AdrSaved r -> r.author();
            case WorkRuleOutputs.RuleProposed r -> r.author();
            case WorkRuleOutputs.RuleDecided r -> r.author();
            case WorkRuleOutputs.RulesPublished r -> r.author();
            default -> null;
        };
    }

    private static void extractFromOutput(Object output, Set<String> projects, List<Long> historyIds,
            Set<String> entities) {
        switch (output) {
            case WriteOutputs.Saved r -> {
                addHistory(historyIds, r.historyId());
                addText(entities, r.id());
            }
            case WriteOutputs.Transitioned r -> {
                addHistory(historyIds, r.historyId());
                addText(entities, r.id());
            }
            case WriteOutputs.DeliverableRecorded r -> {
                addHistory(historyIds, r.historyId());
                addHistory(historyIds, r.transitionHistoryId());
                addText(entities, r.targetId());
            }
            case WriteOutputs.CaseRecorded r -> {
                addHistory(historyIds, r.historyId());
                addText(entities, r.issue());
            }
            case WriteOutputs.Linked r -> addHistory(historyIds, r.historyId());
            case WriteOutputs.Corrected r -> {
                addHistory(historyIds, r.historyId());
                addHistory(historyIds, r.corrects());
            }
            case WriteOutputs.VerificationRecorded r -> {
                addText(projects, r.projectId());
                addHistory(historyIds, r.historyId());
            }
            case WriteOutputs.TestCaseSaved r -> {
                addText(projects, r.projectId());
                addHistory(historyIds, r.historyId());
                addText(entities, r.id());
            }
            case WriteOutputs.TestSynced r -> {
                addText(projects, r.projectId());
                addHistory(historyIds, r.historyId());
            }
            case WriteOutputs.TestResultsRecorded r -> {
                addText(projects, r.projectId());
                addHistory(historyIds, r.historyId());
            }
            case WriteOutputs.MilestoneChanged r -> addText(projects, r.projectId());
            case WriteOutputs.TestScopeChanged r -> {
                addText(projects, r.projectId());
                addHistory(historyIds, r.historyId());
            }
            case WriteOutputs.Batched r -> {
                for (WriteOutputs.Result item : r.results()) {
                    extractFromOutput(item, projects, historyIds, entities);
                }
            }
            case AdrOutputs.AdrSaved r -> {
                addText(projects, r.projectId());
                addHistory(historyIds, r.historyId());
            }
            case WorkRuleOutputs.RuleProposed r -> {
                addText(projects, r.projectId());
                addHistory(historyIds, r.historyId());
            }
            case WorkRuleOutputs.RuleDecided r -> {
                addText(projects, r.projectId());
                addHistory(historyIds, r.historyId());
            }
            case WorkRuleOutputs.RulesPublished r -> addText(projects, r.projectId());
            default -> {
                // Non-write DTO
            }
        }
    }

    private static void extractExtraTargets(@Nullable Map<String, Object> arguments, Set<String> projects,
            Set<String> entities) {
        if (arguments == null) {
            return;
        }
        addObjectText(projects, arguments.get("project_id"));
        addObjectText(entities, arguments.get("a"));
        addObjectText(entities, arguments.get("b"));
        Object ops = arguments.get("ops");
        if (ops instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    addObjectText(projects, map.get("project_id"));
                    addObjectText(entities, map.get("a"));
                    addObjectText(entities, map.get("b"));
                    Object fields = map.get("fields");
                    if (fields instanceof Map<?, ?> f) {
                        addObjectText(projects, f.get("project_id"));
                    }
                }
            }
        }
    }

    private static void addHistory(List<Long> ids, @Nullable Long id) {
        if (id != null && id > 0) {
            ids.add(id);
        }
    }

    private static void addText(Set<String> target, @Nullable String text) {
        if (text != null && !text.isBlank()) {
            target.add(text);
        }
    }

    private static void addObjectText(Set<String> target, @Nullable Object value) {
        if (value instanceof String text && !text.isBlank()) {
            target.add(text);
        }
    }
}
