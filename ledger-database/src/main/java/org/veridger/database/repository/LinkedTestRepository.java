// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.time.UtcTime;

/**
 * The test method that checks each case ({@code test_case_test}): one method at most for a case, while one method may check several
 * cases. The links of a suite are replaced as a whole by its sync, and those of the other suites stay. Like every repository it
 * joins the transaction of its caller and opens none; the callers hold the row of the project.
 */
@Repository
@Validated
public class LinkedTestRepository {

    /** The method that checks a case, as the sync of its suite gave it. */
    public record LinkedTest(String caseId, @NotEmpty String suite, @NotEmpty String testName, @Nullable String framework,
            @Nullable String sourcePath, boolean disabled) {
    }

    /** A case that a suite gives one method while another method is linked to it already. */
    public record Conflict(LinkedTest wanted, LinkedTest held) {
    }

    private static final List<String> COLUMNS = List.of("project_id", "case_id", "suite", "test_name", "framework",
            "source_path", "disabled_flag", "synced_by", "synced_at");

    /** The primary key of {@code test_case_test}, its only unique key. */
    private static final List<String> KEY = List.of("project_id", "case_id");

    private final JdbcClient jdbc;
    private final NamedParameterJdbcOperations batchJdbc;
    private final SqlBuilder sqlBuilder;

    public LinkedTestRepository(JdbcClient jdbc, NamedParameterJdbcOperations batchJdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.batchJdbc = batchJdbc;
        this.sqlBuilder = sqlBuilder;
    }

    /** The tests of the cases of a project, by case; a case that no test checks has no entry. */
    public Map<String, LinkedTest> ofCases(String project, Collection<String> caseIds) {
        Map<String, LinkedTest> out = new LinkedHashMap<>();
        for (List<String> chunk : InLists.chunks(caseIds)) {
            jdbc.sql("SELECT case_id, suite, test_name, framework, source_path, disabled_flag FROM test_case_test "
                    + "WHERE project_id = :project AND case_id IN (:ids) ORDER BY case_id")
                    .param("project", project).param("ids", chunk).query((rs, _) -> row(rs)).list()
                    .forEach(test -> out.put(test.caseId(), test));
        }
        return out;
    }

    /** The tests that the last sync of a suite linked, in the order of their cases. */
    public List<LinkedTest> ofSuite(String project, String suite) {
        return jdbc.sql("SELECT case_id, suite, test_name, framework, source_path, disabled_flag FROM test_case_test "
                + "WHERE project_id = :project AND suite = :suite ORDER BY case_id")
                .param("project", project).param("suite", suite).query((rs, _) -> row(rs)).list();
    }

    /**
     * The cases among {@code wanted} that another suite has given another method. The same method in another suite is no conflict:
     * the test moved to this suite. Neither is another method of the same suite, which the sync replaces.
     */
    public List<Conflict> conflicts(String project, String suite, Collection<@Valid LinkedTest> wanted) {
        Map<String, LinkedTest> held = ofCases(project, wanted.stream().map(LinkedTest::caseId).toList());
        List<Conflict> out = new ArrayList<>();
        for (LinkedTest test : wanted) {
            LinkedTest other = held.get(test.caseId());
            if (other != null && !Objects.equals(other.suite(), suite) && !Objects.equals(other.testName(), test.testName())) {
                out.add(new Conflict(test, other));
            }
        }
        return out;
    }

    /**
     * Replaces the links of {@code suite} with {@code tests}, each of which names that suite, and takes over the links of the same
     * methods from other suites. A link that another transaction writes at the same time is waited for, so one case never gets two
     * methods.
     *
     * @return the cases that kept another method; when there is one, the caller refuses the sync and rolls back
     */
    public List<Conflict> replaceSuite(String project, String suite, Collection<@Valid LinkedTest> tests, String syncedBy,
            Instant syncedAt) {
        jdbc.sql("DELETE FROM test_case_test WHERE project_id = :project AND suite = :suite")
                .param("project", project).param("suite", suite).update();
        if (tests.isEmpty()) {
            return List.of();
        }
        // in the order of the cases, so that two syncs wait for each other and never both ways
        List<LinkedTest> ordered = tests.stream().sorted(Comparator.comparing(LinkedTest::caseId)).toList();
        String insert = sqlBuilder.generateInsertUnlessKey("test_case_test", COLUMNS, KEY).sql();
        int[] inserted = batchJdbc.batchUpdate(insert, ordered.stream()
                .map(test -> values(project, test, syncedBy, syncedAt)).toArray(MapSqlParameterSource[]::new));
        List<Conflict> conflicts = new ArrayList<>();
        for (int n = 0; n < inserted.length; n++) {
            LinkedTest test = ordered.get(n);
            // a driver that joins the rows of a batch into one statement does not tell the count of each row
            if (inserted[n] != 1 && !takeOver(project, test, syncedBy, syncedAt)) {
                LinkedTest held = ofCases(project, List.of(test.caseId())).get(test.caseId());
                if (held == null) {
                    throw new IllegalStateException("the test of a case changed under its project lock: " + test.caseId());
                }
                if (!Objects.equals(held.testName(), test.testName())) {
                    conflicts.add(new Conflict(test, held));
                }
            }
        }
        return conflicts;
    }

    /** Moves the link of a case to the suite of {@code test} when the same method is linked; whether it was. */
    private boolean takeOver(String project, LinkedTest test, String syncedBy, Instant syncedAt) {
        return batchJdbc.update("UPDATE test_case_test SET suite = :suite, framework = :framework, source_path = :source_path, "
                + "disabled_flag = :disabled_flag, synced_by = :synced_by, synced_at = :synced_at "
                + "WHERE project_id = :project_id AND case_id = :case_id AND test_name = :test_name AND suite <> :suite",
                values(project, test, syncedBy, syncedAt)) == 1;
    }

    private static MapSqlParameterSource values(String project, LinkedTest test, String syncedBy, Instant syncedAt) {
        return new MapSqlParameterSource("project_id", project).addValue("case_id", test.caseId())
                .addValue("suite", test.suite()).addValue("test_name", test.testName())
                .addValue("framework", test.framework(), Types.VARCHAR)
                .addValue("source_path", test.sourcePath(), Types.VARCHAR)
                .addValue("disabled_flag", test.disabled() ? 1 : 0).addValue("synced_by", syncedBy)
                .addValue("synced_at", UtcTime.toDb(syncedAt));
    }

    private static LinkedTest row(ResultSet rs) throws SQLException {
        return new LinkedTest(rs.getString("case_id"), rs.getString("suite"), rs.getString("test_name"),
                rs.getString("framework"), rs.getString("source_path"), rs.getInt("disabled_flag") == 1);
    }
}
