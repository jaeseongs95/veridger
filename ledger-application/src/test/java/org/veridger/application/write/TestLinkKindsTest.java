// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.tests.RecordChecks;
import org.veridger.domain.rule.HistoryEntity;

/**
 * Every kind of record is placed once: a test case is linked to it, or it shows the cases of the records it names, or it is the
 * context, the path between records or the tests themselves. A new kind of record fails here until it is placed.
 */
@VeridgerKind("UNIT")
class TestLinkKindsTest {

    /** What a kind of record is to the test cases. */
    private enum Place {
        /** A test case is linked to it, as checking it. */
        LINKED,
        /** It names a record and shows the cases and results of that record, without links of its own. */
        SHOWS_EVIDENCE,
        /** It is where the cases run, which is no check. */
        CONTEXT,
        /** It joins two records; an indirect check follows it. */
        BETWEEN_RECORDS,
        /** It is a case, a run, a link or a tag: the side that checks. */
        TESTS,
        /** It is the way to a work rule, which is linked instead. */
        RULE_PROCESS,
        /** Its feature was removed; only the history keeps it. */
        REMOVED
    }

    private static final Map<HistoryEntity, Place> PLACES = new EnumMap<>(HistoryEntity.class);

    static {
        Stream.of(HistoryEntity.ISSUE, HistoryEntity.TASK, HistoryEntity.SPEC, HistoryEntity.ISSUE_CASE, HistoryEntity.ADR,
                HistoryEntity.RULE, HistoryEntity.PURPOSE).forEach(kind -> PLACES.put(kind, Place.LINKED));
        Stream.of(HistoryEntity.DELIVERABLE, HistoryEntity.VERIFICATION).forEach(kind -> PLACES.put(kind, Place.SHOWS_EVIDENCE));
        PLACES.put(HistoryEntity.MILESTONE, Place.CONTEXT);
        Stream.of(HistoryEntity.ISSUE_TASK, HistoryEntity.ISSUE_SPEC, HistoryEntity.SPEC_TASK, HistoryEntity.ISSUE_RELATION,
                HistoryEntity.ADR_LINK, HistoryEntity.ISSUE_RULE_LINK).forEach(kind -> PLACES.put(kind, Place.BETWEEN_RECORDS));
        Stream.of(HistoryEntity.TEST_CASE, HistoryEntity.TEST_PLAN, HistoryEntity.TEST_RUN, HistoryEntity.TEST_SCOPE,
                HistoryEntity.TEST_TAG).forEach(kind -> PLACES.put(kind, Place.TESTS));
        Stream.of(HistoryEntity.RULE_PROPOSAL, HistoryEntity.RULE_ACK).forEach(kind -> PLACES.put(kind, Place.RULE_PROCESS));
        Stream.of(HistoryEntity.CRITERION, HistoryEntity.CRITERION_LINK).forEach(kind -> PLACES.put(kind, Place.REMOVED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8321")
    @Test
    @DisplayName("every kind of record has its place for test cases, the links take exactly the kinds that are checked, and the "
            + "coverage counts each of them once, in a milestone or in the project")
    void everyKindOfRecordHasItsPlace() {
        assertThat(PLACES).as("a kind of record without its place").containsOnlyKeys(HistoryEntity.values());

        Set<HistoryEntity> linked = PLACES.entrySet().stream().filter(e -> e.getValue() == Place.LINKED).map(Map.Entry::getKey)
                .collect(Collectors.toSet());
        assertThat(Arrays.stream(TestLinkOperation.OwnerKind.values()).map(kind -> HistoryEntity.valueOf(kind.name())))
                .containsExactlyInAnyOrderElementsOf(linked);
        assertThat(Stream.concat(RecordChecks.MILESTONE_KINDS.stream(), RecordChecks.PROJECT_KINDS.stream()))
                .doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(linked);
        assertThat(Arrays.stream(TestLinkOperation.OwnerKind.values()).filter(TestLinkOperation.OwnerKind::judged)
                .map(kind -> HistoryEntity.valueOf(kind.name())))
                .as("the records whose completion needs their cases").containsExactlyInAnyOrder(HistoryEntity.ISSUE,
                        HistoryEntity.TASK);
        assertThat(Arrays.stream(TestLinkOperation.OwnerKind.values()).filter(TestLinkOperation.OwnerKind::itemized)
                .map(kind -> HistoryEntity.valueOf(kind.name())))
                .as("the records whose text has items").containsExactlyInAnyOrder(HistoryEntity.SPEC, HistoryEntity.TASK);
    }
}
