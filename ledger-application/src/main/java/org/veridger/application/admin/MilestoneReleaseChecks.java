// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.tests.PurposeChecks;
import org.veridger.application.tests.RecordChecks;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.application.workrule.WorkRuleReadService;

/**
 * What the page of a milestone says to look at before its release: the rules of the project for a release and, where the
 * project keeps tests, how its purposes stand and how far the records of the milestone are checked.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class MilestoneReleaseChecks {

    private final WorkRuleReadService workRules;
    private final PurposeChecks purposeChecks;
    private final RecordChecks recordChecks;

    /** Puts the checks of the milestone into the model of the page. */
    void put(Map<String, @Nullable Object> model, String project, String milestoneId, boolean testsEnabled) {
        model.put("beforeReleaseRules", workRules.beforeReleaseChecklist(project));
        model.put("purposeChecks", testsEnabled ? purposeChecks.ofMilestone(project, milestoneId) : List.of());
        model.put("recordCoverage", testsEnabled ? new RecordCounts(recordChecks.milestone(project, milestoneId).kinds().stream()
                .map(of -> new KindCounts(of.kind(), of.counts())).toList()) : null);
    }

    /** How many records of each kind stand how: the page shows the counts and links to the records behind them. */
    record RecordCounts(List<KindCounts> kinds) {
    }

    /** The counts of one kind. */
    record KindCounts(HistoryEntity kind, Map<RecordChecks.Standing, Integer> counts) {
    }
}
