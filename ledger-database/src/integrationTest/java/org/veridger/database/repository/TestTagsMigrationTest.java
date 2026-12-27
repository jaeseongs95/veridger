// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.nio.file.Path;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.Parallel;
import org.veridger.database.support.SchemaFiles;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelector;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.testplatform.database.TestSql;

/**
 * The upgrade over V64 on a database whose test cases have their tags in one text: each name becomes a tag with a code, the cases
 * and the scope selectors keep the tags they had, and each scope selects the same cases as before.
 */
@VeridgerKind("INT")
@ExtendWith(LedgerDatabaseExtension.class)
class TestTagsMigrationTest {

    private static final int BEFORE = 63;
    private static final String FILE = "V64__test_tags.sql";
    private static final Instant T0 = Instant.parse("2026-12-23T00:00:00Z");

    @TempDir
    Path temp;
    private DataSource owner;
    private JdbcClient jdbc;
    private SchemaMigrator migrator;

    @BeforeEach
    void aLedgerOfTwoProjectsBeforeTheFile(Databases databases) {
        owner = Databases.tablesOf(databases.newDatabaseAt(BEFORE));
        jdbc = TestSql.client(owner);
        // the files up to the one of the tags: a later file moves the selectors into another table
        migrator = SchemaFiles.migrator(owner, jdbc.sql("SELECT current_schema()").query(String.class).single(),
                SchemaFiles.shippedUpTo(temp.resolve("v64"), 64).toUri().toString(), T0);
        for (String project : List.of("a", "b")) {
            jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES (:id, :code, 'Project', 1, 'user:owner')")
                    .param("id", project).param("code", "P" + project.toUpperCase(Locale.ROOT)).update();
            jdbc.sql("INSERT INTO milestone (id, project_id, name, sort_order, status) VALUES (:id, :project, '1.0', 1, 'ACTIVE')")
                    .param("id", project + "|1.0").param("project", project).update();
        }
    }

    /** Inserts the case {@code <project>-<number>}, linked to the milestone of its project, with its tags in the text of before. */
    private void testCase(String project, int number, String kind, @Nullable String tags) {
        String id = project + "-" + number;
        jdbc.sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, test_ref_key, case_tags, "
                + "state, version, created_by, created_at, updated_by, updated_at) VALUES (:id, :project, :kind, :no, :no, "
                + "'a title', 'a purpose', :id, :tags, 'ACTIVE', 0, 'claude:a', :at, 'claude:a', :at)")
                .param("id", id).param("project", project).param("kind", kind).param("no", number)
                .param("tags", tags, Types.VARCHAR).param("at", UtcTime.toDb(T0)).update();
        jdbc.sql("INSERT INTO test_case_milestone (project_id, case_id, milestone_id, disabled_flag, linked_seq, linked_by, "
                + "linked_at) VALUES (:project, :id, :milestone, 0, 0, 'claude:a', :at)").param("project", project)
                .param("id", id).param("milestone", project + "|1.0").param("at", UtcTime.toDb(T0)).update();
    }

    private void selector(String project, String task, int number, String mode, String kind, String pattern) {
        jdbc.sql("INSERT INTO test_selector (project_id, owner_entity, owner_id, selector_no, milestone_id, sel_mode, pattern_kind, "
                + "pattern, created_by, created_at) VALUES (:project, 'TASK', :task, :no, :milestone, :mode, :kind, :pattern, "
                + "'claude:a', :at)").param("project", project).param("task", task).param("no", number)
                .param("milestone", project + "|1.0").param("mode", mode).param("kind", kind).param("pattern", pattern)
                .param("at", UtcTime.toDb(T0)).update();
    }

    private List<String> texts(String sql) {
        return jdbc.sql(sql).query((rs, _) -> rs.getString(1)).list();
    }

    private List<String> tags() {
        return texts("SELECT project_id || ' ' || tag_code || ' ' || name FROM test_tag ORDER BY project_id, tag_code");
    }

    /** The tags of each case as the text of before the upgrade tells them. */
    private Map<String, Set<String>> tagsInText() {
        Map<String, Set<String>> out = new TreeMap<>();
        jdbc.sql("SELECT id, case_tags FROM test_case WHERE case_tags IS NOT NULL").query(rs -> {
            out.put(rs.getString(1), new HashSet<>(Arrays.asList(rs.getString(2).split(","))));
        });
        return out;
    }

    /** The tags of each case after the upgrade, by {@code column} of the tag. */
    private Map<String, Set<String>> tagsInTable(String column) {
        Map<String, Set<String>> out = new TreeMap<>();
        jdbc.sql("SELECT t.case_id, g." + column + " FROM test_case_tag t JOIN test_tag g ON g.project_id = t.project_id "
                + "AND g.tag_code = t.tag_code").query(rs -> {
                    out.computeIfAbsent(rs.getString(1), _ -> new TreeSet<>()).add(rs.getString(2));
                });
        return out;
    }

    private record Kase(String id, String project, String kind) {
    }

    /** The cases of the milestone that the selectors of each owner pick, by owner. */
    private Map<String, Set<String>> scopes(Map<String, Set<String>> tagsOf) {
        List<Kase> cases = jdbc.sql("SELECT c.id, c.project_id, c.kind_code FROM test_case c JOIN test_case_milestone m "
                + "ON m.project_id = c.project_id AND m.case_id = c.id ORDER BY c.id")
                .query((rs, _) -> new Kase(rs.getString(1), rs.getString(2), rs.getString(3))).list();
        Function<Kase, TestSelector.Candidate> facts = c -> new TestSelector.Candidate(c.id(),
                tagsOf.getOrDefault(c.id(), Set.of()), c.kind());
        Map<String, List<TestSelector>> selectors = new TreeMap<>();
        jdbc.sql("SELECT project_id || ' ' || owner_id, sel_mode, pattern_kind, pattern FROM test_selector").query(rs -> {
            selectors.computeIfAbsent(rs.getString(1), _ -> new ArrayList<>()).add(new TestSelector(
                    TestSelectorMode.valueOf(rs.getString(2)), TestPatternKind.valueOf(rs.getString(3)), rs.getString(4)));
        });
        Map<String, Set<String>> out = new TreeMap<>();
        selectors.forEach((of, rules) -> out.put(of, TestSelector.select(rules,
                cases.stream().filter(c -> of.startsWith(c.project() + " ")).toList(), facts).stream().map(Kase::id)
                .collect(Collectors.toCollection(TreeSet::new))));
        return out;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10043")
    @Test
    @DisplayName("every scope selects the same cases before and after the upgrade, and every case keeps its tags by name, whatever the names are")
    void theScopesSelectTheSameCases() {
        testCase("a", 1, "UNIT", "smoke");
        testCase("a", 2, "UNIT", "Smoke,smoke");
        testCase("a", 3, "INT", "TAG_1,느린 시험");
        testCase("a", 4, "INT", null);
        testCase("a", 5, "E2E", "e2e-web,느린 시험");
        testCase("a", 6, "E2E", "tag_3,로그인");
        testCase("b", 1, "UNIT", "smoke");
        testCase("b", 2, "UNIT", "Smoke");
        selector("a", "t-lower", 1, "INCLUDE", "TAG", "smoke");
        selector("a", "t-upper", 1, "INCLUDE", "TAG", "Smoke");
        selector("a", "t-number", 1, "INCLUDE", "TAG", "TAG_1");
        selector("a", "t-korean", 1, "INCLUDE", "TAG", "느린 시험");
        selector("a", "t-minus", 1, "INCLUDE", "KIND", "UNIT");
        selector("a", "t-minus", 2, "INCLUDE", "CASE", "a-5");
        selector("a", "t-minus", 3, "EXCLUDE", "TAG", "Smoke");
        selector("a", "t-minus", 4, "INCLUDE", "TAG", "로그인");
        selector("a", "t-none", 1, "INCLUDE", "TAG", "no case has it");
        selector("b", "t-b", 1, "INCLUDE", "TAG", "smoke");
        Map<String, Set<String>> tagsBefore = tagsInText();
        Map<String, Set<String>> scopesBefore = scopes(tagsBefore);
        assertThat(scopesBefore).isEqualTo(Map.of("a t-lower", Set.of("a-1", "a-2"), "a t-upper", Set.of("a-2"),
                "a t-number", Set.of("a-3"), "a t-korean", Set.of("a-3", "a-5"), "a t-minus", Set.of("a-1", "a-5", "a-6"),
                "a t-none", Set.of(), "b t-b", Set.of("b-1")));

        assertThat(migrator.migrate()).startsWith(64);

        assertThat(tagsInTable("name")).isEqualTo(tagsBefore);
        assertThat(scopes(tagsInTable("tag_code"))).isEqualTo(scopesBefore);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10044")
    @Test
    @DisplayName("a code is the name in upper case with an underscore for every other character; names without the form of a code and names of the same code are numbered in the order of the names, past the numbers that are taken")
    void theCodesOfTheNames() {
        String longest = "a" + "b".repeat(31);
        testCase("a", 1, "UNIT", "e2e web,v1.2," + longest + "," + longest + "c");
        testCase("a", 2, "UNIT", "Smoke,smoke,2fa,tag_2,로그인");
        testCase("b", 1, "UNIT", "Smoke");
        selector("a", "t", 1, "EXCLUDE", "TAG", "only selected");

        migrator.migrate();

        assertThat(tags()).containsExactly("a " + longest.toUpperCase(Locale.ROOT) + " " + longest, "a E2E_WEB e2e web",
                "a ONLY_SELECTED only selected", "a TAG_1 2fa", "a TAG_2 tag_2", "a TAG_3 Smoke", "a TAG_4 " + longest + "c",
                "a TAG_5 smoke", "a TAG_6 로그인", "a V1_2 v1.2", "b SMOKE Smoke");
        assertThat(texts("SELECT DISTINCT state || ' ' || version || ' ' || created_by FROM test_tag"))
                .containsExactly("ACTIVE 0 user:owner");
        assertThat(texts("SELECT pattern FROM test_selector")).containsExactly("ONLY_SELECTED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10045")
    @Test
    @DisplayName("a ledger without a tag is upgraded, and the text of the tags is gone")
    void aLedgerWithoutTags() {
        testCase("a", 1, "UNIT", null);

        assertThat(migrator.migrate()).startsWith(64);

        assertThat(tags()).isEmpty();
        assertThat(texts("SELECT column_name FROM information_schema.columns WHERE table_schema = current_schema() "
                + "AND table_name = 'test_case' AND column_name = 'case_tags'")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10046")
    @Test
    @DisplayName("a tag that is longer than a name can be stops the upgrade before the file, in a case and in a selector, and one of 200 characters does not")
    void aTagLongerThanANameStopsTheUpgrade() {
        String longest = "가".repeat(200);
        testCase("a", 1, "UNIT", "smoke," + longest);
        testCase("a", 2, "UNIT", "smoke," + longest + "가,web");
        selector("a", "t", 1, "INCLUDE", "TAG", longest);
        selector("a", "t", 2, "INCLUDE", "TAG", longest + "가");
        List<String> texts = texts("SELECT case_tags FROM test_case ORDER BY id");
        String selectorRows = "SELECT owner_id || ' ' || selector_no || ' ' || pattern FROM test_selector ORDER BY 1";
        String historyRows = "SELECT version || ' ' || attempt || ' ' || outcome FROM schema_history ORDER BY version, attempt";
        List<String> selectors = texts(selectorRows);
        List<String> history = texts(historyRows);

        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class, migrator::migrate);

        assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_DATA_CONFLICT);
        assertThat(refused.args()).containsExactly("64", FILE, "test_case.long_tag=1, test_selector.long_tag=1", "2");
        assertThat(texts("SELECT case_tags FROM test_case ORDER BY id")).as("nothing is changed").isEqualTo(texts);
        assertThat(texts(selectorRows)).as("no selector is changed").isEqualTo(selectors);
        assertThat(texts(historyRows)).as("no attempt is recorded").isEqualTo(history);

        jdbc.sql("DELETE FROM test_selector WHERE selector_no = 2").update();
        jdbc.sql("UPDATE test_case SET case_tags = 'web' WHERE id = 'a-2'").update();
        assertThat(migrator.migrate()).startsWith(64);
        assertThat(tags()).containsExactly("a SMOKE smoke", "a TAG_1 " + longest, "a WEB web");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10047")
    @Test
    @DisplayName("a tag that another transaction has not committed when the upgrade starts is waited for and moved")
    void aTagWrittenWhileTheUpgradeStarts() throws Exception {
        TransactionTemplate writer = new TransactionTemplate(new DataSourceTransactionManager(owner));
        Future<List<Integer>> upgrade = writer.execute(_ -> {
            testCase("a", 1, "UNIT", "late");
            return Parallel.startBehind(jdbc, migrator::migrate);
        });

        assertThat(upgrade.get(60, TimeUnit.SECONDS)).startsWith(64);
        assertThat(tagsInTable("tag_code")).isEqualTo(Map.of("a-1", Set.of("LATE")));
    }
}
