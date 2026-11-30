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
 * T0013B-12 and T0013B-13 (PG_LEDGER_MCP-T-0013, edition 12.0.0): the statement of the list of the versions of a page of history rows
 * is a compile-time constant (the statement that reaches the JDBC client is a fixed text of the source, with no method call that
 * builds it), and its text, with that of the version filter, is the text that the methods built before.
 */
class HistoryQueryRepositoryConstantsTest {

    @Test
    @DisplayName("T0013B-12 the statement of the list of the versions, and the condition of the filter by version, are the same text as the "
            + "one that the methods built (the old templates are copied into this test)")
    void theTextsAreTheOnesTheMethodsBuilt() {
        assertThat(OldAssembly.PROJECT_VERSIONS).as("the copy of the old statement").startsWith("SELECT DISTINCT h.id, pv.name FROM history h JOIN")
                .contains("'issue'", "'spec'", "'task'", "'criterion'", "'SPEC_TASK'", "'CRITERION_LINK'", "'#'");
        assertThat(OldAssembly.IN_VERSION).as("the copy of the old condition").contains(":projectVersionId", "h.owner_key IN (SELECT ref.item_id");

        assertThat(HistoryQueryRepository.PROJECT_VERSIONS).isEqualTo(OldAssembly.PROJECT_VERSIONS);
        assertThat(HistoryQueryRepository.IN_VERSION).isEqualTo(OldAssembly.IN_VERSION);
    }

    @Test
    @DisplayName("T0013B-13 the statement of the list of the versions is a compile-time constant: its field holds a constant value in the "
            + "class file, as the field of a literal does and the field of a method call does not")
    void theStatementIsACompileTimeConstant() throws IOException {
        assertThat(holdsConstantValue(Probe.class, "LITERAL")).as("a field of constants").isTrue();
        assertThat(holdsConstantValue(Probe.class, "CALLED")).as("a field of a method call").isFalse();

        assertThat(holdsConstantValue(HistoryQueryRepository.class, "PROJECT_VERSIONS")).isTrue();
    }

    /** A field of a literal and constants, and a field of a method call: what the class file keeps of each. */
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

    /**
     * The statements as the methods built them (the source of the commit before the constants), copied and not read from the
     * source: the text of the key of a history row, the arms of every kind, the condition of an item and the two statements.
     */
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
            // the key starts with <token><id>@ in any case: that is read first, the deliverables only of the keys that do
            return "(SUBSTRING(h.entity_id FROM " + from + " FOR CHAR_LENGTH(" + id + ")) = " + id
                    + " AND SUBSTRING(h.entity_id FROM " + from + " + CHAR_LENGTH(" + id + ") FOR 1) = '@' "
                    + "AND EXISTS (SELECT 1 FROM deliverable " + deliverable + " WHERE " + deliverable + ".target_entity = "
                    + target + " AND " + deliverable + ".target_id = " + id + " AND (h.entity_id = " + key
                    + " OR (CHAR_LENGTH(" + key + ") > " + HistoryEntry.MAX_ENTITY_ID_LENGTH
                    + " AND CHAR_LENGTH(h.entity_id) = " + HistoryEntry.MAX_ENTITY_ID_LENGTH
                    + " AND SUBSTRING(h.entity_id FROM " + (kept + 1) + " FOR 1) = '#' AND SUBSTRING(h.entity_id FROM 1 FOR "
                    + kept + ") = SUBSTRING(" + key + " FROM 1 FOR " + kept + ")))))";
        }

        private static final String VERSION_ISSUE_ARMS = "(h.entity IN ('ISSUE_CASE', 'ISSUE_TASK', 'ISSUE_RELATION', "
                + "'ISSUE_SPEC', 'DELIVERABLE') AND ref.item_id = " + beforeFirstSeparator("h.entity_id")
                + " AND EXISTS (SELECT 1 FROM issue p WHERE p.id = ref.item_id AND p.project_id = ref.project_id)) "
                + "OR (h.entity = 'DELIVERABLE' AND SUBSTRING(h.entity_id FROM 1 FOR 6) = 'issue:' AND ref.item_id = "
                + afterPrefixBeforeAt("h.entity_id", 6)
                + " AND EXISTS (SELECT 1 FROM issue p WHERE p.id = ref.item_id AND p.project_id = ref.project_id))";

        /** The id of the item {@code ref} is a prefix of the key of the history row, followed by one of the separators. */
        private static final String ITEM_PREFIXES_KEY = "SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(ref.item_id)) = ref.item_id "
                + "AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(ref.item_id) + 1 FOR 1) IN ('@', '|')";

        /** The item {@code ref} is an entity of {@code table} of its project, and no longer id of the table prefixes the key. */
        private static String itemWithoutLongerOwner(String table) {
            return "EXISTS (SELECT 1 FROM " + table + " p WHERE p.id = ref.item_id AND p.project_id = ref.project_id) "
                    + "AND NOT EXISTS (SELECT 1 FROM " + table + " q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(ref.item_id) "
                    + "AND SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(q.id)) = q.id "
                    + "AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(q.id) + 1 FOR 1) IN ('@', '|'))";
        }

        /** As {@link #itemWithoutLongerOwner}, for the key of a deliverable: a longer id has a deliverable of that key. */
        private static String itemWithoutLongerDeliverableOwner(String table, String target, String token) {
            return "EXISTS (SELECT 1 FROM " + table + " p WHERE p.id = ref.item_id AND p.project_id = ref.project_id) "
                    + "AND NOT EXISTS (SELECT 1 FROM " + table + " q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(ref.item_id) AND "
                    + deliverableKeyOf("q.id", "dvq", target, token) + ")";
        }

        private static final String VERSION_SPEC_ARMS = "(h.entity = 'SPEC_TASK' AND " + ITEM_PREFIXES_KEY + " AND "
                + itemWithoutLongerOwner("spec") + ") OR (h.entity = 'DELIVERABLE' AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'spec:' AND "
                + deliverableKeyOf("ref.item_id", "dvp", "'SPEC'", "'spec:'") + " AND "
                + itemWithoutLongerDeliverableOwner("spec", "'SPEC'", "'spec:'") + ")";

        private static final String VERSION_TASK_ARMS = "(h.entity = 'DELIVERABLE' AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'task:' AND "
                + deliverableKeyOf("ref.item_id", "dvp", "'TASK'", "'task:'") + " AND "
                + itemWithoutLongerDeliverableOwner("task", "'TASK'", "'task:'") + ")";

        private static final String VERSION_CRITERION_ARMS = "(h.entity = 'CRITERION_LINK' AND " + ITEM_PREFIXES_KEY + " AND "
                + itemWithoutLongerOwner("milestone_criterion") + ")";

        /**
         * The row {@code ref} is an item of the kind that the history row is about: its direct row, the row that stores the item as its
         * owner, or one of the arms (read for a row that stores no owner). The kind and the direct entity are the fixed SQL literals of
         * the kind (for example {@code 'issue'}, {@code 'ISSUE'}), so that every kind has its own fixed text and the planner reads the
         * kind as a constant.
         *
         * @param gate       the rows that store the owner of this kind (null for the kind issue, which reads its rows by the key)
         * @param ownerTable the table of the entities of this kind (null for the kind issue)
         */
        private static String versionOwner(String kindLiteral, String directEntityLiteral, String arms, String gate,
                String ownerTable) {
            String keyRows = ownerTable == null ? arms : "(h.owner_key IS NULL AND (" + arms + "))";
            String storedRows = ownerTable == null ? "" : " OR (" + gate + " AND h.owner_key = ref.item_id AND EXISTS "
                    + "(SELECT 1 FROM " + ownerTable + " p WHERE p.id = ref.item_id AND p.project_id = ref.project_id))";
            return "(ref.item_kind = " + kindLiteral + " AND ((h.entity = " + directEntityLiteral
                    + " AND h.entity_id = ref.item_id) OR " + keyRows + storedRows + "))";
        }

        /**
         * The history row is the direct row of an item of the kind, or a row that stores an item of the kind as its owner (read behind
         * {@code gate}), or belongs to it by one of the arms (a row that stores no owner, read behind {@code gate}); the kind and the
         * direct entity are fixed SQL literals as in {@link #versionOwner}. The owner of a stored row is looked up in the items of the
         * kind that are entities of {@code ownerTable} of their project, as the arms require; the kind issue has no stored reading.
         */
        private static String inVersion(String kindLiteral, String directEntityLiteral, String arms, String gate,
                String ownerTable) {
            String items = "SELECT 1 FROM project_version_item ref WHERE ref.project_id = :project "
                    + "AND ref.version_id = :projectVersionId AND ref.item_kind = " + kindLiteral;
            String direct = "(h.entity = " + directEntityLiteral + " AND h.entity_id IN (SELECT ref.item_id FROM "
                    + "project_version_item ref WHERE ref.project_id = :project AND ref.version_id = :projectVersionId "
                    + "AND ref.item_kind = " + kindLiteral + "))";
            if (ownerTable == null) {
                return "(" + direct + " OR (" + gate + " AND EXISTS (" + items + " AND (" + arms + "))))";
            }
            String owners = "SELECT ref.item_id FROM project_version_item ref JOIN " + ownerTable
                    + " p ON p.id = ref.item_id AND p.project_id = ref.project_id WHERE ref.project_id = :project "
                    + "AND ref.version_id = :projectVersionId AND ref.item_kind = " + kindLiteral;
            return "(" + direct + " OR (" + gate + " AND (h.owner_key IN (" + owners + ") OR (h.owner_key IS NULL AND EXISTS ("
                    + items + " AND (" + arms + "))))))";
        }

        /** The rows of an issue that are read by the key (the rows of the kind issue store no owner for the version filter). */
        private static final String ISSUE_ROWS = "h.entity IN ('ISSUE_CASE', 'ISSUE_TASK', 'ISSUE_RELATION', 'ISSUE_SPEC', "
                + "'DELIVERABLE')";
        /** The rows that store a spec as their owner: its links to tasks and its deliverables. */
        private static final String SPEC_ROWS = "(h.entity = 'SPEC_TASK' OR (h.entity = 'DELIVERABLE' "
                + "AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'spec:'))";
        /** The rows that store a task as their owner: its deliverables. */
        private static final String TASK_ROWS = "(h.entity = 'DELIVERABLE' AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'task:')";
        /** The rows that store a criterion as their owner: its links. */
        private static final String CRITERION_ROWS = "h.entity = 'CRITERION_LINK'";

        /** The history row belongs to an item of the row {@code ref} of project_version_item (any kind). */
        private static final String VERSION_OWNER = "("
                + versionOwner("'issue'", "'ISSUE'", VERSION_ISSUE_ARMS, null, null) + " OR "
                + versionOwner("'spec'", "'SPEC'", VERSION_SPEC_ARMS, SPEC_ROWS, "spec") + " OR "
                + versionOwner("'task'", "'TASK'", VERSION_TASK_ARMS, TASK_ROWS, "task") + " OR "
                + versionOwner("'criterion'", "'CRITERION'", VERSION_CRITERION_ARMS, CRITERION_ROWS,
                        "milestone_criterion") + ")";

        /** The history row belongs to an item of the version {@code :projectVersionId} of the project {@code :project}. */
        private static final String IN_VERSION = "("
                + inVersion("'issue'", "'ISSUE'", VERSION_ISSUE_ARMS, ISSUE_ROWS, null) + " OR "
                + inVersion("'spec'", "'SPEC'", VERSION_SPEC_ARMS, SPEC_ROWS, "spec") + " OR "
                + inVersion("'task'", "'TASK'", VERSION_TASK_ARMS, TASK_ROWS, "task") + " OR "
                + inVersion("'criterion'", "'CRITERION'", VERSION_CRITERION_ARMS, CRITERION_ROWS, "milestone_criterion")
                + ")";

        private static final String PROJECT_VERSIONS = "SELECT DISTINCT h.id, pv.name FROM history h "
                + "JOIN project_version_item ref ON " + VERSION_OWNER
                + " JOIN project_version pv ON pv.project_id = ref.project_id AND pv.id = ref.version_id"
                + " WHERE h.id IN (:ids) ORDER BY h.id, pv.name";
    }
}
