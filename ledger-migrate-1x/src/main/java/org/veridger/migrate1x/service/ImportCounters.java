// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.service;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.database.repository.Counter;
import org.veridger.domain.value.EntityId;
import org.veridger.domain.value.IssueId;
import org.veridger.migrate1x.database.LegacyRow;
import org.veridger.migrate1x.database.LegacyTable;

/**
 * The highest numbers the legacy ledger has used, which the new ledger continues from: per project code the number of the
 * last issue ({@code <CODE>-D-NNNN} or {@code <CODE>-I-NNNN}) and of the last task ({@code <CODE>-T-NNNN}; a task with
 * another id counts for nothing), and the highest id of each surrogate key sequence (history, deliverable, case, grant).
 * The next number issued is one above, so it collides with nothing: the counter is the one source of the numbers the server
 * issues, and a number it issues that a record holds is refused as an integrity failure, never stepped over. So an id
 * counts for the project its code names, whatever project holds the row (the ids are unique across the projects), and a
 * task id counts by its key (its upper case, the column that makes it unique), as the server judges the form of an id.
 */
final class ImportCounters {

    /**
     * The most digits of the number of a task id that counts: 18 digits always fit a {@code long}, as for the ids the
     * server issues. A task id with a longer number is a free id like any other and counts for nothing.
     */
    private static final int MAX_DIGITS = 18;

    /** The form of a task id that counts, matched on its key: the project code, {@code -T-}, 4 to 18 digits. */
    private static final Pattern TASK_ID = Pattern.compile("([A-Z][A-Z0-9_]{0,31})-T-([0-9]{4," + MAX_DIGITS + "})");

    private final Map<String, String> codeByProject = new HashMap<>();
    /** The highest numbers by the project code of the id. */
    private final Map<String, Long> issueNumbers = new HashMap<>();
    private final Map<String, Long> taskNumbers = new HashMap<>();
    private final Map<Counter, Long> surrogate = new EnumMap<>(Counter.class);

    /** Takes in one legacy row: the tables whose rows fix a counter say what they used, the others change nothing. */
    void collect(LegacyTable table, LegacyRow row) {
        switch (table) {
            case PROJECT -> project(row.text("id"), row.text("code"));
            case TASK -> task(row.text("id"));
            case DEFECT -> issue(row.text("id"));
            case DEFECT_FIX -> surrogate(Counter.DELIVERABLE, row.number("id"));
            case DEFECT_CASE -> surrogate(Counter.ISSUE_CASE, row.number("id"));
            case SESSION_GRANT -> surrogate(Counter.SESSION_GRANT, row.number("id"));
            case HISTORY -> surrogate(Counter.HISTORY, row.number("id"));
            case COMMON_CODE, DEFECT_TASK, DEFECT_RELATION, RELEASE_CONDITION, CONDITION_LINK -> {
                // no counter depends on these tables
            }
        }
    }

    private void project(@Nullable String projectId, @Nullable String code) {
        if (projectId != null && code != null) {
            codeByProject.put(projectId, code);
        }
    }

    private void issue(@Nullable String issueId) {
        IssueId.parse(issueId).ifPresent(id -> issueNumbers.merge(id.projectCode().value(), id.number(), Math::max));
    }

    private void task(@Nullable String taskId) {
        if (taskId != null) {
            Matcher matcher = TASK_ID.matcher(EntityId.key(taskId));
            if (matcher.matches()) {
                taskNumbers.merge(matcher.group(1), Long.parseLong(matcher.group(2)), Math::max);
            }
        }
    }

    private void surrogate(Counter counter, @Nullable Long id) {
        if (id != null) {
            surrogate.merge(counter, id, Math::max);
        }
    }

    long issueNumber(@Nullable String projectId) {
        return byCode(issueNumbers, projectId);
    }

    long taskNumber(@Nullable String projectId) {
        return byCode(taskNumbers, projectId);
    }

    private long byCode(Map<String, Long> numbers, @Nullable String projectId) {
        String code = codeByProject.get(projectId);
        return code == null ? 0L : numbers.getOrDefault(code, 0L);
    }

    long highest(Counter counter) {
        return surrogate.getOrDefault(counter, 0L);
    }
}
