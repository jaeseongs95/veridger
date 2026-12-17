// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.model.HistoryEntry;

/**
 * Compile-time constant guarantees for {@link HistoryQueryRepository#MILESTONES},
 * {@link HistoryQueryRepository#CRITERION_MILESTONES}, and {@link HistoryQueryRepository#IN_MILESTONE}.
 */
class HistoryQueryRepositoryConstantsTest {

    @Test
    @DisplayName("the milestone history statements and filter match the fixed template assembly")
    void theTextsAreTheOnesTheMethodsBuilt() {
        assertThat(OldAssembly.MILESTONES).startsWith("SELECT DISTINCT h.id, m.name FROM history h JOIN")
                .contains("'issue'", "'spec'", "'task'", "'SPEC_TASK'", "'#'");
        assertThat(OldAssembly.CRITERION_MILESTONES).startsWith("SELECT DISTINCT h.id, m.name FROM history h JOIN")
                .contains("milestone_criterion", "'CRITERION_LINK'");
        assertThat(OldAssembly.IN_MILESTONE).contains(":milestoneId", "h.owner_key IN (SELECT ref.item_id",
                "h.entity = 'MILESTONE'");

        assertThat(HistoryQueryRepository.MILESTONES).isEqualTo(OldAssembly.MILESTONES);
        assertThat(HistoryQueryRepository.CRITERION_MILESTONES).isEqualTo(OldAssembly.CRITERION_MILESTONES);
        assertThat(HistoryQueryRepository.IN_MILESTONE).isEqualTo(OldAssembly.IN_MILESTONE);
    }

    @Test
    @DisplayName("MILESTONES and CRITERION_MILESTONES hold compile-time ConstantValue in bytecode")
    void theStatementIsACompileTimeConstant() throws IOException {
        assertThat(holdsConstantValue(Probe.class, "LITERAL")).as("a field of constants").isTrue();
        assertThat(holdsConstantValue(Probe.class, "CALLED")).as("a field of a method call").isFalse();

        assertThat(holdsConstantValue(HistoryQueryRepository.class, "MILESTONES")).isTrue();
        assertThat(holdsConstantValue(HistoryQueryRepository.class, "CRITERION_MILESTONES")).isTrue();
    }

    static final class Probe {
        private static final String PART = "a";
        static final String LITERAL = "(" + PART + " OR " + 1 + ")";
        static final String CALLED = String.valueOf(1);

        private Probe() {
        }
    }

    private static boolean holdsConstantValue(Class<?> type, String field) throws IOException {
        String file = type.getName().substring(type.getPackageName().length() + 1) + ".class";
        try (InputStream in = type.getResourceAsStream(file)) {
            assertThat(in).as(file).isNotNull();
            return ClassFile.of().parse(in.readAllBytes()).fields().stream()
                    .filter(candidate -> candidate.fieldName().equalsString(field))
                    .map(candidate -> candidate.findAttribute(Attributes.constantValue()).isPresent())
                    .findFirst().orElseThrow();
        }
    }

    private static final class OldAssembly {
        private OldAssembly() {
        }

        private static String beforeFirstSeparator(String key) {
            String at = "POSITION('@' IN " + key + ")";
            String bar = "POSITION('|' IN " + key + ")";
            return "SUBSTRING(" + key + " FROM 1 FOR CASE WHEN " + at + " = 0 THEN (CASE WHEN " + bar + " = 0 THEN 0 ELSE "
                    + bar + " - 1 END) WHEN " + bar + " = 0 OR " + at + " < " + bar + " THEN " + at + " - 1 ELSE " + bar
                    + " - 1 END)";
        }

        private static String afterPrefixBeforeAt(String key, int prefixLength) {
            String rest = "SUBSTRING(" + key + " FROM " + (prefixLength + 1) + ")";
            return "SUBSTRING(" + rest + " FROM 1 FOR CASE WHEN POSITION('@' IN " + rest + ") = 0 THEN 0 ELSE POSITION('@' IN "
                    + rest + ") - 1 END)";
        }

        private static final int DIGEST_TAIL_LENGTH = 65;

        private static String deliverableKeyOf(String id, String deliverable, String target, String token) {
            String key = "(" + token + " || " + id + " || '@' || " + deliverable + ".kind || ':' || " + deliverable
                    + ".deliverable_ref)";
            int kept = HistoryEntry.MAX_ENTITY_ID_LENGTH - DIGEST_TAIL_LENGTH;
            int from = token.length() - 1;
            return "(SUBSTRING(h.entity_id FROM " + from + " FOR CHAR_LENGTH(" + id + ")) = " + id
                    + " AND SUBSTRING(h.entity_id FROM " + from + " + CHAR_LENGTH(" + id + ") FOR 1) = '@' "
                    + "AND EXISTS (SELECT 1 FROM deliverable " + deliverable + " WHERE " + deliverable + ".target_entity = "
                    + target + " AND " + deliverable + ".target_id = " + id + " AND (h.entity_id = " + key
                    + " OR (CHAR_LENGTH(" + key + ") > " + HistoryEntry.MAX_ENTITY_ID_LENGTH
                    + " AND CHAR_LENGTH(h.entity_id) = " + HistoryEntry.MAX_ENTITY_ID_LENGTH
                    + " AND SUBSTRING(h.entity_id FROM " + (kept + 1) + " FOR 1) = '#' AND SUBSTRING(h.entity_id FROM 1 FOR "
                    + kept + ") = SUBSTRING(" + key + " FROM 1 FOR " + kept + ")))))";
        }

        private static final String MILESTONE_ISSUE_ARMS = "(h.entity IN ('ISSUE_CASE', 'ISSUE_TASK', 'ISSUE_RELATION', "
                + "'ISSUE_SPEC', 'DELIVERABLE') AND ref.item_id = " + beforeFirstSeparator("h.entity_id")
                + " AND EXISTS (SELECT 1 FROM issue p WHERE p.id = ref.item_id AND p.project_id = ref.project_id)) "
                + "OR (h.entity = 'DELIVERABLE' AND SUBSTRING(h.entity_id FROM 1 FOR 6) = 'issue:' AND ref.item_id = "
                + afterPrefixBeforeAt("h.entity_id", 6)
                + " AND EXISTS (SELECT 1 FROM issue p WHERE p.id = ref.item_id AND p.project_id = ref.project_id))";

        private static final String ITEM_PREFIXES_KEY = "SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(ref.item_id)) = ref.item_id "
                + "AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(ref.item_id) + 1 FOR 1) IN ('@', '|')";

        private static String itemWithoutLongerOwner(String table) {
            return "EXISTS (SELECT 1 FROM " + table + " p WHERE p.id = ref.item_id AND p.project_id = ref.project_id) "
                    + "AND NOT EXISTS (SELECT 1 FROM " + table + " q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(ref.item_id) "
                    + "AND SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(q.id)) = q.id "
                    + "AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(q.id) + 1 FOR 1) IN ('@', '|'))";
        }

        private static String itemWithoutLongerDeliverableOwner(String table, String target, String token) {
            return "EXISTS (SELECT 1 FROM " + table + " p WHERE p.id = ref.item_id AND p.project_id = ref.project_id) "
                    + "AND NOT EXISTS (SELECT 1 FROM " + table + " q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(ref.item_id) AND "
                    + deliverableKeyOf("q.id", "dvq", target, token) + ")";
        }

        private static final String MILESTONE_SPEC_ARMS = "(h.entity = 'SPEC_TASK' AND " + ITEM_PREFIXES_KEY + " AND "
                + itemWithoutLongerOwner("spec") + ") OR (h.entity = 'DELIVERABLE' AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'spec:' AND "
                + deliverableKeyOf("ref.item_id", "dvp", "'SPEC'", "'spec:'") + " AND "
                + itemWithoutLongerDeliverableOwner("spec", "'SPEC'", "'spec:'") + ")";

        private static final String MILESTONE_TASK_ARMS = "(h.entity = 'DELIVERABLE' AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'task:' AND "
                + deliverableKeyOf("ref.item_id", "dvp", "'TASK'", "'task:'") + " AND "
                + itemWithoutLongerDeliverableOwner("task", "'TASK'", "'task:'") + ")";

        private static final String CRITERION_ROWS = "h.entity = 'CRITERION_LINK'";

        private static final String MILESTONE_CRITERION_UNKEYED_ARMS = "(SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(p.id)) = p.id "
                + "AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(p.id) + 1 FOR 1) IN ('@', '|') "
                + "AND NOT EXISTS (SELECT 1 FROM milestone_criterion q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(p.id) "
                + "AND SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(q.id)) = q.id "
                + "AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(q.id) + 1 FOR 1) IN ('@', '|')))";

        private static String milestoneOwner(String kindLiteral, String directEntityLiteral, String arms, String gate,
                String ownerTable) {
            String keyRows = ownerTable == null ? arms : "(h.owner_key IS NULL AND (" + arms + "))";
            String storedRows = ownerTable == null ? "" : " OR (" + gate + " AND h.owner_key = ref.item_id AND EXISTS "
                    + "(SELECT 1 FROM " + ownerTable + " p WHERE p.id = ref.item_id AND p.project_id = ref.project_id))";
            return "(ref.item_kind = " + kindLiteral + " AND ((h.entity = " + directEntityLiteral
                    + " AND h.entity_id = ref.item_id) OR " + keyRows + storedRows + "))";
        }

        private static String inMilestone(String kindLiteral, String directEntityLiteral, String arms, String gate,
                String ownerTable) {
            String items = "SELECT 1 FROM milestone_item ref WHERE ref.project_id = :project "
                    + "AND ref.milestone_id = :milestoneId AND ref.item_kind = " + kindLiteral;
            if (ownerTable == null) {
                String direct = "(h.entity = " + directEntityLiteral + " AND h.entity_id IN (SELECT ref.item_id FROM "
                        + "milestone_item ref WHERE ref.project_id = :project AND ref.milestone_id = :milestoneId "
                        + "AND ref.item_kind = " + kindLiteral + "))";
                return "(" + direct + " OR (" + gate + " AND EXISTS (" + items + " AND (" + arms + "))))";
            }
            String owners = "SELECT ref.item_id FROM milestone_item ref JOIN " + ownerTable
                    + " p ON p.id = ref.item_id AND p.project_id = ref.project_id WHERE ref.project_id = :project "
                    + "AND ref.milestone_id = :milestoneId AND ref.item_kind = " + kindLiteral;
            String direct = "(h.entity = " + directEntityLiteral + " AND h.entity_id IN (" + owners + "))";
            return "(" + direct + " OR (" + gate + " AND (h.owner_key IN (" + owners + ") OR (h.owner_key IS NULL AND EXISTS ("
                    + items + " AND (" + arms + "))))))";
        }

        private static String inCriterionMilestone() {
            String ids = "SELECT c.id FROM milestone_criterion c WHERE c.project_id = :project AND c.milestone_id = :milestoneId";
            String direct = "(h.entity = 'CRITERION' AND h.entity_id IN (" + ids + "))";
            String unkeyed = "EXISTS (SELECT 1 FROM milestone_criterion p WHERE p.project_id = :project "
                    + "AND p.milestone_id = :milestoneId AND " + MILESTONE_CRITERION_UNKEYED_ARMS + ")";
            return "(" + direct + " OR (" + CRITERION_ROWS + " AND (h.owner_key IN (" + ids
                    + ") OR (h.owner_key IS NULL AND " + unkeyed + "))))";
        }

        private static final String ISSUE_ROWS = "h.entity IN ('ISSUE_CASE', 'ISSUE_TASK', 'ISSUE_RELATION', 'ISSUE_SPEC', "
                + "'DELIVERABLE')";
        private static final String SPEC_ROWS = "(h.entity = 'SPEC_TASK' OR (h.entity = 'DELIVERABLE' "
                + "AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'spec:'))";
        private static final String TASK_ROWS = "(h.entity = 'DELIVERABLE' AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'task:')";

        private static final String MILESTONE_OWNER = "("
                + milestoneOwner("'issue'", "'ISSUE'", MILESTONE_ISSUE_ARMS, null, null) + " OR "
                + milestoneOwner("'spec'", "'SPEC'", MILESTONE_SPEC_ARMS, SPEC_ROWS, "spec") + " OR "
                + milestoneOwner("'task'", "'TASK'", MILESTONE_TASK_ARMS, TASK_ROWS, "task") + ")";

        private static final String IN_MILESTONE = "("
                + inMilestone("'issue'", "'ISSUE'", MILESTONE_ISSUE_ARMS, ISSUE_ROWS, null) + " OR "
                + inMilestone("'spec'", "'SPEC'", MILESTONE_SPEC_ARMS, SPEC_ROWS, "spec") + " OR "
                + inMilestone("'task'", "'TASK'", MILESTONE_TASK_ARMS, TASK_ROWS, "task") + " OR "
                + inCriterionMilestone() + " OR "
                // the rows of the milestone itself (from 15.0.0)
                + "(h.entity = 'MILESTONE' AND h.project_id = :project AND h.entity_id = :milestoneId) OR "
                + "((h.entity = 'ADR' AND h.entity_id IN (SELECT ref.item_id FROM milestone_item ref "
                + "WHERE ref.project_id = :project AND ref.milestone_id = :milestoneId AND ref.item_kind = 'adr')) "
                + "OR (h.entity = 'ADR_LINK' AND h.owner_key IN (SELECT ref.item_id FROM milestone_item ref "
                + "WHERE ref.project_id = :project AND ref.milestone_id = :milestoneId AND ref.item_kind = 'adr'))) OR "
                // the rows of the test cases of the milestone (v17 project-owned catalog + milestone link)
                + "(h.project_id = :project AND ("
                + "(h.entity = 'TEST_RUN' AND h.entity_id IN (SELECT tu.id FROM test_run tu "
                + "WHERE tu.project_id = :project AND tu.milestone_id = :milestoneId)) "
                + "OR (h.entity = 'TEST_CASE' AND ("
                + "h.owner_key = :milestoneId "
                + "OR h.owner_key IN (SELECT tw.id FROM test_case_waiver tw "
                + "WHERE tw.project_id = :project AND tw.milestone_id = :milestoneId) "
                + "OR (h.op NOT IN ('LINK', 'UNLINK') "
                + "AND (h.owner_key IS NULL OR h.owner_key = h.entity_id) "
                + "AND (h.entity_id IN (SELECT tcm.case_id FROM test_case_milestone tcm "
                + "WHERE tcm.project_id = :project AND tcm.milestone_id = :milestoneId) "
                + "OR h.entity_id IN (SELECT tc.prior_id FROM test_case tc JOIN test_case_milestone tcm "
                + "ON tcm.project_id = tc.project_id AND tcm.case_id = tc.id "
                + "WHERE tc.project_id = :project AND tcm.milestone_id = :milestoneId AND tc.prior_id IS NOT NULL))))) "
                + "OR (h.entity = 'TEST_SCOPE' AND h.owner_key IN (SELECT ref.item_id FROM milestone_item ref "
                + "WHERE ref.project_id = :project AND ref.milestone_id = :milestoneId AND ref.item_kind IN ('issue', 'task')))))"
                + ")";

        private static final String MILESTONES = "SELECT DISTINCT h.id, m.name FROM history h "
                + "JOIN milestone_item ref ON " + MILESTONE_OWNER
                + " JOIN milestone m ON m.project_id = ref.project_id AND m.id = ref.milestone_id"
                + " WHERE h.id IN (:ids) ORDER BY h.id, m.name";

        private static final String CRITERION_MILESTONES = "SELECT DISTINCT h.id, m.name FROM history h "
                + "JOIN milestone_criterion p ON h.owner_key IS NULL AND " + CRITERION_ROWS
                + " AND " + MILESTONE_CRITERION_UNKEYED_ARMS
                + " JOIN milestone m ON m.id = p.milestone_id"
                + " WHERE h.id IN (:ids) ORDER BY h.id, m.name";
    }
}
