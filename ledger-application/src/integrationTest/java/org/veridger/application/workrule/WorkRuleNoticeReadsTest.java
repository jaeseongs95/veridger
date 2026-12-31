// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.RuleNotice;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.testing.TestOwners;

/**
 * What the notice of a write reads. Its property gives it a database of its own: whether any project has published rules is a
 * question about the whole database, and other tests publish theirs.
 */
@VeridgerKind("INT")
@LedgerServiceTest
@TestPropertySource(properties = "test.context=rule-notice-reads")
class WorkRuleNoticeReadsTest {

    private static final Pattern FROM_HISTORY = Pattern.compile("(?i)from\\s+\"?history\"?\\b");

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWA603")
    @Test
    @DisplayName("without published rules a notice asks one statement; with rules it reads the history rows together")
    void readsOfANotice(Scenario s) {
        WorkRuleNoticeService notices = s.bean(WorkRuleNoticeService.class);
        List<SaveResult> saved = List.of(s.newIssue("one"), s.newIssue("two"), s.newIssue("three"));
        List<Long> historyIds = saved.stream().map(SaveResult::historyId).toList();
        List<String> entityIds = saved.stream().map(SaveResult::id).toList();

        s.ctx().spy().clear();
        assertThat(notices.forHints(Scenario.AUTHOR, List.of(s.projectId()), historyIds, entityIds)).isEmpty();
        assertThat(s.ctx().spy().statements()).hasSize(1);

        s.stageDraft(s.code(), new DraftInput(null, WorkRuleDraftAction.ADD, "MUST",
                List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10, "A rule", "Must follow"));
        s.bean(WorkRulePublishService.class).publishAsOwner(s.code(), "rules for the notice", null, TestOwners.OWNER);

        s.ctx().spy().clear();
        assertThat(notices.forHints(Scenario.AUTHOR, null, historyIds, null))
                .extracting(RuleNotice::projectId, RuleNotice::rev)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(s.projectId(), 1L));
        assertThat(s.ctx().spy().statements()).filteredOn(sql -> FROM_HISTORY.matcher(sql).find()).hasSize(1);
    }
}
