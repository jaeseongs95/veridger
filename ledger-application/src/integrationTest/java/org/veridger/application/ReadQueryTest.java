// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.apptest.Refusals.refusal;
import org.veridger.testing.TestOwners;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.Snapshot;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.read.AttentionService;
import org.veridger.application.read.AttentionService.AttentionQuery;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.CatalogService.CodesQuery;
import org.veridger.application.read.CatalogService.ProjectsQuery;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.GetService;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.HistoryService.HistoryQuery;
import org.veridger.application.read.HistoryService.HistoryView;
import org.veridger.application.read.ListService;
import org.veridger.application.read.ListService.CriteriaQuery;
import org.veridger.application.read.ListService.IssuesQuery;
import org.veridger.application.read.ListService.SpecsQuery;
import org.veridger.application.read.ListService.TasksQuery;
import org.veridger.application.read.Page;
import org.veridger.application.read.SearchService;
import org.veridger.application.read.SearchService.SearchQuery;
import org.veridger.application.read.StatsService;
import org.veridger.application.read.StatsService.StatsQuery;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.MergeFixture;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.CorrectCommand;
import org.veridger.application.write.CorrectService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.JsonDocument;

/** MCR-H01 to H15, MCR-S01 to S08, MCR-L01 to L05, MCR-ST01, ST02, MCR-P01, MCR-K01, MCR-010, MCR-012 and SVC-BEF-12. */
@VeridgerKind("INT")
@LedgerServiceTest
class ReadQueryTest {

    private HistoryService history(Scenario s) {
        return s.bean(HistoryService.class);
    }

    private static HistoryQuery history(@Nullable String project, @Nullable Boolean includeBefore) {
        return new HistoryQuery(null, null, null, null, null, project, null, null, null, null, includeBefore, 1000,
                null);
    }

    private List<HistoryView> rows(Scenario s) {
        return history(s).history(history(s.projectId(), null)).items();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8588")
    @Test
    @DisplayName("MCR-H01: a list of ids returns exactly those rows, ascending")
    void h01_ids(Scenario s) {
        IntStream.range(0, 10).forEach(i -> s.newIssue("i" + i));
        List<Long> all = rows(s).stream().map(HistoryView::id).toList();
        List<Long> pick = List.of(all.get(8), all.get(2), all.get(6));
        var page = history(s).history(new HistoryQuery(pick, null, null, null, null, null, null, null, null, null,
                null, null, null));
        assertThat(page.items()).extracting(HistoryView::id).containsExactly(all.get(2), all.get(6), all.get(8));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8589")
    @Test
    @DisplayName("MCR-H02: an id range is inclusive at both ends")
    void h02_range(Scenario s) {
        IntStream.range(0, 10).forEach(i -> s.newIssue("i" + i));
        List<Long> all = rows(s).stream().map(HistoryView::id).toList();
        var page = history(s).history(new HistoryQuery(null, all.get(3), all.get(7), null, null, null, null, null,
                null, null, null, null, null));
        assertThat(page.items()).extracting(HistoryView::id).containsExactlyElementsOf(all.subList(3, 8));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8590")
    @Test
    @DisplayName("E-30 / MCR-H03: the history of one issue: create, edit, deliverable resolution, verification, ascending")
    void h03_entityHistory(Scenario s) {
        SaveResult i = s.newIssue("i");
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("issue", i.id(), 1, Map.of("title", "two")));
        s.deliver(Scenario.AUTHOR, i.id(), Scenario.ref('a'));
        s.bean(ReviewService.class).review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER, s.move("issue", i.id(), 3, "VERIFIED",
                Scenario.EVIDENCE)));
        var page = history(s).history(new HistoryQuery(null, null, null, "issue", i.id(), null, null, null, null,
                null, null, null, null));
        assertThat(page.items()).extracting(HistoryView::op).containsExactly("CREATE", "EDIT", "TRANSITION",
                "TRANSITION");
        assertThat(page.items().get(2).fromState()).isEqualTo("OPEN");
        assertThat(page.items().get(2).toState()).isEqualTo("RESOLVED");
        assertThat(page.items().getLast().authorId()).isEqualTo(Scenario.REVIEWER);
        assertThat(page.items().getLast().login()).isEqualTo("ledger_reviewer");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8591")
    @Test
    @DisplayName("MCR-H04: the project filter; an unknown project is an empty list, not an error")
    void h04_project(Scenario s) {
        s.newIssue("i");
        String other = s.otherProject();
        assertThat(history(s).history(history(other, null)).items()).isEmpty();
        assertThat(history(s).history(history("nowhere", null)).items()).isEmpty();
        assertThat(rows(s)).isNotEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8592")
    @Test
    @DisplayName("MCR-H05: op and author are combined with AND")
    void h05_combined(Scenario s) {
        SaveResult i = s.newIssue("i");
        s.bean(SaveService.class).save(Scenario.ISSUE_ONLY, s.edit("issue", i.id(), 1, Map.of("title", "two")));
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("issue", i.id(), 2, Map.of("title", "three")));
        var page = history(s).history(new HistoryQuery(null, null, null, null, null, s.projectId(), "EDIT",
                Scenario.ISSUE_ONLY, null, null, null, null, null));
        assertThat(page.items()).hasSize(1).allSatisfy(h -> assertThat(h.authorId()).isEqualTo(Scenario.ISSUE_ONLY));
    }

    static Stream<Arguments> timeRanges() {
        return Stream.of(
                Arguments.of("2026-11-05T00:00:00Z", "2026-11-05T14:59:59Z", List.of("b", "c")),
                Arguments.of("2026-11-05T15:00:00Z", "2026-11-05T15:00:00Z", List.of("d")),
                Arguments.of("2026-11-04T23:59:59Z", "2026-11-04T23:59:59Z", List.of("a")),
                Arguments.of("2026-11-05T14:59:59Z", "2026-11-05T15:00:00Z", List.of("c", "d")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8593")
    @ParameterizedTest
    @MethodSource("timeRanges")
    @DisplayName("MCR-H06: a time range is inclusive and judged in UTC")
    void h06_timeRange(String from, String to, List<String> titles, Scenario s) {
        List<String> stamps = List.of("2026-11-04T23:59:59Z", "2026-11-05T00:00:00Z", "2026-11-05T14:59:59Z",
                "2026-11-05T15:00:00Z");
        List<String> ids = IntStream.range(0, 4).mapToObj(n -> {
            s.ctx().clock().set(Instant.parse(stamps.get(n)));
            return s.newIssue("" + (char) ('a' + n)).id();
        }).toList();
        var page = history(s).history(new HistoryQuery(null, null, null, null, null, s.projectId(), null, null, from,
                to, null, null, null));
        List<String> found = page.items().stream().map(HistoryView::entityId).toList();
        assertThat(found).containsExactlyElementsOf(titles.stream().map(t -> ids.get(t.charAt(0) - 'a')).toList());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8594")
    @Test
    @DisplayName("MCR-H08: changes are pairs, corrections show corrects_id, vendor comes from the author")
    void h08_shape(Scenario s) {
        SaveResult i = s.newIssue("i");
        SaveResult edited = s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("issue", i.id(), 1,
                Map.of("title", "two")));
        var correction = s.bean(CorrectService.class).correct(Scenario.AUTHOR, new CorrectCommand(Scenario.uuid(),
                edited.historyId(), Scenario.REASON));
        List<HistoryView> rows = rows(s);
        HistoryView edit = rows.stream().filter(h -> h.id() == edited.historyId()).findFirst().orElseThrow();
        HistoryView corrected = rows.stream().filter(h -> h.id() == correction.historyId()).findFirst().orElseThrow();
        assertThat(s.bean(LedgerJson.class).read(edit.changes(), ChangeSet.class).entries())
                .containsOnlyKeys("title");
        assertThat(edit.vendor()).isEqualTo("claude");
        assertThat(edit.operationKey()).isNotBlank();
        assertThat(edit.sourceRef()).isNull();
        assertThat(corrected.correctsId()).isEqualTo(edited.historyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8595")
    @Test
    @DisplayName("MCR-H09: the history row of a write has the operation key and author of the call")
    void h09_historyIsTheReceipt(Scenario s) {
        String operationKey = Scenario.uuid();
        SaveResult i = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(operationKey, "issue", null, 0L,
                Fields.of(s.issueFields("i")), Scenario.REASON));
        var page = history(s).history(new HistoryQuery(List.of(i.historyId()), null, null, null, null, null, null,
                null, null, null, null, null, null));
        assertThat(page.items()).hasSize(1);
        assertThat(page.items().getFirst().operationKey()).isEqualTo(operationKey);
        assertThat(page.items().getFirst().authorId()).isEqualTo(Scenario.AUTHOR);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8596")
    @Test
    @DisplayName("MCR-H10: imported rows are visible with their source reference and assurance")
    void h10_importedRows(Scenario s) {
        SaveResult i = s.newIssue("i");
        // SQL, not a service: a history row of the operation IMPORT is made by the legacy import only, no service writes one
        s.ctx().jdbc().sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, "
                + "changes, reason, operation_key, source_ref) VALUES (?, TIMESTAMP '2025-01-01 00:00:00', "
                + "'claude:old', 'ledger_author', 'IMPORTED_LOGIN', 'ISSUE', ?, 'IMPORT', '{}', "
                + "'imported by a migration', ?, 'import-7')")
                .param(s.ctx().jdbc().sql("SELECT MAX(id) FROM history").query(Long.class).single() + 1).param(i.id()).param(Scenario.uuid()).update();
        // SQL, not a service: the history counter moves past the id of the inserted row, as the import does it
        s.ctx().jdbc().sql("UPDATE id_counter SET issued_no = issued_no + 1 WHERE name = 'HISTORY'").update();
        // the history of one record has no period: the imported row is older than the last seven days
        assertThat(rows(s)).extracting(HistoryView::op).doesNotContain("IMPORT");
        HistoryView imported = history(s).history(new HistoryQuery(null, null, null, null, i.id(), null, null, null, null, null,
                null, null, null)).items().stream().filter(h -> "IMPORT".equals(h.op())).findFirst().orElseThrow();
        assertThat(imported.sourceRef()).isEqualTo("import-7");
        assertThat(imported.actorAssurance()).isEqualTo("IMPORTED_LOGIN");
        assertThat(imported.vendor()).isEqualTo("claude");
        assertThat(imported.beforeData()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8597")
    @Test
    @DisplayName("MCR-H11 / SVC-BEF-12: before_data comes only with include_before, and only where a row has it")
    void h11_includeBefore(Scenario s) {
        SaveResult i = s.newIssue("i");
        SaveResult t = s.newTask("t");
        SaveResult edited = s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("issue", i.id(), 1,
                Map.of("title", "two")));
        var transitioned = s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, s.move("issue", i.id(), 2,
                "DISPUTED", Scenario.EVIDENCE)));
        s.bean(LinkService.class).link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_task", i.id(), t.id(),
                Scenario.REASON, null));
        var unlinked = s.bean(LinkService.class).link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_task",
                i.id(), t.id(), Scenario.REASON, true));
        var kept = s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR, new RecordCaseCommand(Scenario.uuid(),
                i.id(), "seen", Scenario.REASON, null, null, null));
        assertThat(history(s).history(history(s.projectId(), null)).items()).allSatisfy(h -> assertThat(
                h.beforeData()).isNull());
        assertThat(history(s).history(history(s.projectId(), false)).items()).allSatisfy(h -> assertThat(
                h.beforeData()).isNull());
        List<HistoryView> with = history(s).history(history(s.projectId(), true)).items();
        LedgerJson json = s.bean(LedgerJson.class);
        assertThat(json.read(beforeOf(with, edited.historyId()), Snapshot.IssueRow.class))
                .isInstanceOf(Snapshot.IssueRow.class);
        assertThat(json.read(beforeOf(with, transitioned.historyId()), Snapshot.IssueRow.class))
                .isInstanceOf(Snapshot.IssueRow.class);
        assertThat(json.read(beforeOf(with, unlinked.historyId()), Snapshot.IssueTaskRow.class))
                .isInstanceOf(Snapshot.IssueTaskRow.class);
        assertThat(with.stream().filter(h -> h.id() == i.historyId() || h.id() == kept.historyId()))
                .allSatisfy(h -> assertThat(h.beforeData()).isNull());
    }

    private static JsonDocument beforeOf(List<HistoryView> rows, long id) {
        return Objects.requireNonNull(rows.stream().filter(h -> h.id() == id).findFirst().orElseThrow().beforeData(),
                "missing beforeData for history id " + id);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8598")
    @Test
    @DisplayName("MCR-H12: a full page of before_data rows is complete or truncated by max_rows, never silently cut")
    void h12_includeBeforeAtTheLimit(Scenario s) {
        SaveResult i = s.newIssue("i");
        IntStream.range(1, 31).forEach(n -> s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("issue", i.id(),
                n, Map.of("title", "t" + n))));
        var page = history(s).history(new HistoryQuery(null, null, null, "issue", i.id(), null, null, null, null,
                null, true, 20, null));
        assertThat(page.items()).hasSize(20);
        assertThat(page.truncated()).isTrue();
        assertThat(page.items().stream().skip(1)).allSatisfy(h -> assertThat(h.beforeData()).isNotNull());
        var all = history(s).history(new HistoryQuery(null, null, null, "issue", i.id(), null, null, null, null,
                null, true, 1000, null));
        assertThat(all.items()).hasSize(31);
        assertThat(all.truncated()).isFalse();
    }

    private Page<SearchService.Hit> search(Scenario s, List<String> keywords, @Nullable String match) {
        return s.bean(SearchService.class).search(new SearchQuery(s.projectId(), null, keywords, match, null, null,
                null, null, null));
    }

    private static List<String> keywords(int count) {
        return IntStream.range(0, count).mapToObj(i -> "k" + i).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8599")
    @Test
    @DisplayName("MCR-S08: 20 keywords are accepted, 21 are refused before any SQL runs")
    void s08_keywordCount(Scenario s) {
        assertThat(search(s, keywords(20), null).items()).isEmpty();

        s.ctx().spy().clear();
        LedgerException e = Expect.failure(() -> search(s, keywords(21), null), ValidationCode.VALIDATION_FAILED);

        assertThat(e.args()).containsExactly("keywords");
        assertThat(Expect.firstIssue(e).reason()).isEqualTo(ValidationReason.MUST_HOLD_ITEMS);
        assertThat(Expect.firstIssue(e).reasonArgs()).containsExactly("0", "20");
        assertThat(s.ctx().spy().statements()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8600")
    @Test
    @DisplayName("MCR-H15: 200 ids are accepted, 201 are refused before any SQL runs")
    void h15_idCount(Scenario s) {
        List<Long> accepted = LongStream.rangeClosed(1, 200).boxed().toList();
        assertThat(history(s).history(new HistoryQuery(accepted, null, null, null, null, null, null, null, null,
                null, null, 1000, null)).items()).hasSizeLessThanOrEqualTo(200);

        s.ctx().spy().clear();
        List<Long> tooMany = LongStream.rangeClosed(1, 201).boxed().toList();
        LedgerException e = Expect.failure(() -> history(s).history(new HistoryQuery(tooMany, null, null, null,
                null, null, null, null, null, null, null, 1000, null)), ValidationCode.VALIDATION_FAILED);

        assertThat(e.args()).containsExactly("ids");
        assertThat(Expect.firstIssue(e).reason()).isEqualTo(ValidationReason.MUST_HOLD_ITEMS);
        assertThat(Expect.firstIssue(e).reasonArgs()).containsExactly("0", "200");
        assertThat(s.ctx().spy().statements()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8601")
    @ParameterizedTest
    @ValueSource(strings = {"login", "LOGIN", "LoGiN"})
    @DisplayName("MCR-S01: the keyword is found in every text field of issues, specs, tasks and criteria, in any case")
    void s01_everyField(String keyword, Scenario s) {
        var title = s.issueFields("Login in the title");
        var symptom = s.issueFields("x1");
        symptom.put("symptom", "a Login problem");
        var cause = s.issueFields("x2");
        cause.put("root_cause", "the LOGIN form");
        var summary = s.specFields("x3");
        summary.put("summary", "Login specification");
        var purpose = s.taskFields("x4");
        purpose.put("purpose", "fix login");
        s.ensureMilestone("r");
        var criterion = s.criterionFields("r", "c");
        criterion.put("criterion_text", "Login works");
        List<String> ids = List.of(
                s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, title)).id(),
                s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, symptom)).id(),
                s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, cause)).id(),
                s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("spec", null, summary)).id(),
                s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("task", null, purpose)).id(),
                s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("criterion", s.criterionId("1"),
                        criterion)).id());
        s.newIssue("nothing about it");
        assertThat(search(s, List.of(keyword), null).items()).extracting(SearchService.Hit::id)
                .containsExactlyInAnyOrderElementsOf(ids);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8602")
    @Test
    @DisplayName("MCR-S02: ANY by default, ALL on request, a wrong spelling of match is refused")
    void s02_match(Scenario s) {
        s.newIssue("alpha beta");
        s.newIssue("alpha");
        s.newIssue("beta");
        s.newIssue("gamma");
        assertThat(search(s, List.of("alpha", "beta"), null).items()).hasSize(3);
        assertThat(search(s, List.of("alpha", "beta"), "ANY").items()).hasSize(3);
        assertThat(search(s, List.of("alpha", "beta"), "ALL").items()).extracting(SearchService.Hit::title)
                .containsExactly("alpha beta");
        assertThat(search(s, List.of("alpha"), "ALL").items()).hasSameSizeAs(search(s, List.of("alpha"),
                "ANY").items());
        ValidationException e = (ValidationException) Expect.failure(() -> search(s, List.of("alpha"), "any"),
                ValidationCode.VALIDATION_FAILED);
        assertThat(e).satisfies(refusal("match", ValidationReason.UNKNOWN_VALUE, "any"));
        assertThat(e.issues().getFirst().allowed()).containsExactly("ANY", "ALL");
        Expect.refused(() -> search(s, List.of("alpha"), "AND"), "match", ValidationReason.UNKNOWN_VALUE, "AND");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8603")
    @Test
    @DisplayName("MCR-S03: the creation range is inclusive and judged in UTC")
    void s03_createdRange(Scenario s) {
        List<String> stamps = List.of("2026-11-04T23:59:59Z", "2026-11-05T00:00:00Z", "2026-11-05T14:59:59Z",
                "2026-11-05T15:00:00Z");
        List<String> ids = IntStream.range(0, 4).mapToObj(i -> {
            s.ctx().clock().set(Instant.parse(stamps.get(i)));
            return s.newIssue("ranged " + i).id();
        }).toList();
        var page = s.bean(SearchService.class).search(new SearchQuery(s.projectId(), null, List.of("ranged"), null,
                null, "2026-11-05T00:00:00Z", "2026-11-05T14:59:59Z", null, null));
        assertThat(page.items()).extracting(SearchService.Hit::id).containsExactlyInAnyOrder(ids.get(1), ids.get(2));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8604")
    @Test
    @DisplayName("MCR-S04: kinds, project and excluded states narrow the result")
    void s04_filters(Scenario s) {
        SaveResult i = s.newIssue("common word");
        SaveResult merged = s.newIssue("common word two");
        s.newSpec("common word spec");
        s.newTask("common word task");
        MergeFixture.merge(s, merged.id(), 1, i.id());
        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "issue");
        var elsewhere = s.issueFields("common word elsewhere");
        elsewhere.put("project_id", other);
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, elsewhere));
        var onlyIssues = s.bean(SearchService.class).search(new SearchQuery(s.projectId(), List.of("issue"),
                List.of("common"), null, null, null, null, null, null));
        assertThat(onlyIssues.items()).hasSize(2);
        var withoutMerged = s.bean(SearchService.class).search(new SearchQuery(s.projectId(), null, List.of("common"),
                null, List.of("MERGED", "NOT_AN_ISSUE"), null, null, null, null));
        assertThat(withoutMerged.items()).extracting(SearchService.Hit::id).doesNotContain(merged.id());
        assertThat(withoutMerged.items()).hasSize(3);
        assertThat(s.bean(SearchService.class).search(new SearchQuery(null, null, List.of("common word elsewhere"),
                null, null, null, null, null, null)).items()).hasSize(1);
        ValidationException unknownKind = (ValidationException) Expect.failure(() -> s.bean(SearchService.class).search(
                new SearchQuery(s.projectId(), List.of("Issue"), List.of("common"), null, null, null, null, null, null)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(unknownKind.issues().getFirst().allowed()).containsExactly("issue", "spec", "task", "criterion", "adr");
        assertThat(unknownKind).satisfies(refusal("entities", ValidationReason.UNKNOWN_VALUE, "Issue"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8605")
    @Test
    @DisplayName("MCR-S05: newest first")
    void s05_newestFirst(Scenario s) {
        IntStream.range(0, 4).forEach(i -> {
            s.ctx().clock().set(Instant.parse("2026-11-05T10:00:00Z").plusSeconds(i * 10L));
            s.newIssue("ordered " + i);
        });
        assertThat(search(s, List.of("ordered"), null).items()).extracting(SearchService.Hit::title)
                .containsExactly("ordered 3", "ordered 2", "ordered 1", "ordered 0");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8606")
    @ParameterizedTest
    @ValueSource(strings = {"100%", "_x", "a\\b", "'; DROP TABLE project; --"})
    @DisplayName("MCR-S06: percent, underscore and backslash are text, injection text is data")
    void s06_literals(String keyword, Scenario s) {
        SaveResult hit = s.newIssue("has " + keyword + " inside");
        s.newIssue("1000 and axb");
        assertThat(search(s, List.of(keyword), null).items()).extracting(SearchService.Hit::id)
                .containsExactly(hit.id());
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM project WHERE id = ?").param(s.projectId()).query(Long.class).single()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8607")
    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    @DisplayName("MCR-S06: a blank keyword is refused")
    void s06_blank(String keyword, Scenario s) {
        LedgerException e = Expect.failure(() -> search(s, List.of(keyword), null), ValidationCode.VALIDATION_FAILED);
        assertThat(e.args()).containsExactly("keywords");
        assertThat(Expect.firstIssue(e).reason()).isEqualTo(ValidationReason.MUST_NOT_BE_BLANK);
        assertThat(Expect.firstIssue(e).reasonArgs()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8608")
    @Test
    @DisplayName("MCR-S06: a keyword of 1000 characters is refused")
    void s06_tooLong(Scenario s) {
        LedgerException e = Expect.failure(() -> search(s, List.of("k".repeat(1000)), null),
                ValidationCode.VALIDATION_FAILED);
        assertThat(e.args()).containsExactly("keywords");
        assertThat(Expect.firstIssue(e).reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(Expect.firstIssue(e).reasonArgs()).containsExactly("200");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8609")
    @Test
    @DisplayName("MCR-S07: ASCII ignores case, Korean text is matched as written")
    void s07_korean(Scenario s) {
        SaveResult i = s.newIssue("Login 로그인 오류");
        assertThat(search(s, List.of("login"), null).items()).extracting(SearchService.Hit::id).containsExactly(i.id());
        assertThat(search(s, List.of("로그인"), null).items()).hasSize(1);
        assertThat(search(s, List.of("로그"), null).items()).hasSize(1);
        assertThat(search(s, List.of("로그아웃"), null).items()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8610")
    @Test
    @DisplayName("MCR-L01: only the project's issues, and the project is required")
    void l01_projectRequired(Scenario s) {
        s.newIssue("mine");
        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "issue");
        var elsewhere = s.issueFields("theirs");
        elsewhere.put("project_id", other);
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, elsewhere));
        var mine = s.bean(ListService.class).issues(new IssuesQuery(s.projectId(), null, null, null, null, null,
                null, null));
        assertThat(mine.items()).extracting(ListService.IssueItem::title).containsExactly("mine");
        LedgerException missing = Expect.failure(() -> s.bean(ListService.class).issues(new IssuesQuery(null, null, null,
                null, null, null, null, null)), ValidationCode.VALIDATION_FAILED);
        assertThat(missing.args()).containsExactly("project");
        assertThat(Expect.firstIssue(missing).reason()).isEqualTo(ValidationReason.REQUIRED);
        assertThat(Expect.firstIssue(missing).reasonArgs()).isEmpty();
        LedgerException longOwner = Expect.failure(() -> s.bean(ListService.class).issues(new IssuesQuery(
                s.projectId(), null, null, null, "o".repeat(201), null, null, null)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(longOwner.args()).containsExactly("owner");
        assertThat(Expect.firstIssue(longOwner).reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(Expect.firstIssue(longOwner).reasonArgs()).containsExactly("200");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8611")
    @Test
    @DisplayName("MCR-L02: status, severity, category, attention and owner narrow with AND; owner is the assigned owner, not the author of a deliverable")
    void l02_filters(Scenario s) {
        SaveResult open = s.newIssue("open");
        SaveResult resolved = s.resolvedIssue("resolved");
        var p1 = s.issueFields("urgent");
        p1.put("severity", "P1");
        SaveResult urgent = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, p1));
        SaveResult unowned = s.newIssue("deliverable without an owner");
        s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "issue", unowned.id(), "code_change",
                        Scenario.ref('b'), Scenario.REASON, "repo/e2e", "Deliverable summary", null, null, null,
                        false)));
        // SQL, not a service: UNRATED is a severity of old rows only, no save accepts it (SVC-SAV-03)
        s.ctx().jdbc().sql("UPDATE issue SET severity = 'UNRATED' WHERE id = ?").param(open.id()).update();
        ListService lists = s.bean(ListService.class);
        assertThat(lists.issues(new IssuesQuery(s.projectId(), "RESOLVED", null, null, null, null, null, null))
                .items()).extracting(ListService.IssueItem::id).containsExactly(resolved.id());
        assertThat(lists.issues(new IssuesQuery(s.projectId(), null, "P1", null, null, null, null, null)).items())
                .extracting(ListService.IssueItem::id).containsExactly(urgent.id());
        assertThat(lists.issues(new IssuesQuery(s.projectId(), null, "UNRATED", null, null, null, null, null))
                .items()).extracting(ListService.IssueItem::id).containsExactly(open.id());
        assertThat(lists.issues(new IssuesQuery(s.projectId(), null, null, "ARC", Scenario.AUTHOR, null, null, null))
                .items()).extracting(ListService.IssueItem::id).containsExactly(resolved.id());
        assertThat(lists.issues(new IssuesQuery(s.projectId(), "OPEN", "P1", null, null, "OPEN_NO_OWNER", null,
                null)).items()).extracting(ListService.IssueItem::id).containsExactly(urgent.id());
        assertThat(lists.issues(new IssuesQuery(s.projectId(), null, null, null, null, "OPEN_WITH_DELIVERABLE", null,
                null)).items()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(unowned.id());
            assertThat(item.owner()).isNull();
        });
        ValidationException e = (ValidationException) Expect.failure(() -> lists.issues(new IssuesQuery(
                s.projectId(), "FIXED", null, null, null, null, null, null)), ValidationCode.VALIDATION_FAILED);
        assertThat(e).satisfies(refusal("status", ValidationReason.UNKNOWN_VALUE, "FIXED"));
        assertThat(e.issues().getFirst().allowed()).contains("OPEN", "RESOLVED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8612")
    @Test
    @DisplayName("MCR-L03: specs by status/parent/priority/owner, tasks by state and owner, criteria by state and milestone")
    void l03_specsTasksAndCriteria(Scenario s) {
        SaveResult parentSpec = s.newSpec("parent");
        var childSpec = s.specFields("child");
        childSpec.put("parent_id", parentSpec.id());
        childSpec.put("priority", "P1");
        childSpec.put("owner_actor_id", "codex:owner1");
        SaveResult savedChild = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("spec", null, childSpec));
        var sameWithoutParent = s.specFields("no parent");
        sameWithoutParent.put("priority", "P1");
        sameWithoutParent.put("owner_actor_id", "codex:owner1");
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("spec", null, sameWithoutParent));

        var owned = s.taskFields("owned");
        owned.put("owner_actor_id", "codex:owner1");
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("task", null, owned));
        SaveResult plain = s.newTask("plain");
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.move("task", plain.id(), 1, "ACTIVE", null));
        s.newCriterion("1", "r1", "c1");
        s.newCriterion("2", "r2", "c2");
        ListService lists = s.bean(ListService.class);
        assertThat(lists.specs(new SpecsQuery(s.projectId(), "PLANNED", parentSpec.id(), "P1", "codex:owner1", null, null,
                null)).items()).extracting(ListService.SpecItem::id).containsExactly(savedChild.id());
        assertThat(lists.tasks(new TasksQuery(s.projectId(), "ACTIVE", null, null, null, null)).items())
                .extracting(ListService.TaskItem::id).containsExactly(plain.id());
        assertThat(lists.tasks(new TasksQuery(s.projectId(), null, "codex:owner1", null, null, null)).items())
                .extracting(ListService.TaskItem::title).containsExactly("owned");
        assertThat(lists.criteria(new CriteriaQuery(s.projectId(), "UNKNOWN", "r2", null, null)).items())
                .extracting(ListService.CriterionItem::id).containsExactly(s.criterionId("2"));
        assertThat(lists.tasks(new TasksQuery(s.projectId(), null, null, null, null, null)).items()
                .getFirst().title()).as("newest first").isEqualTo("plain");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8613")
    @Test
    @DisplayName("MCR-L04: all six attention kinds appear when triggered and disappear when resolved")
    void l04_attentionKinds(Scenario s) {
        SaveResult withDeliverable = s.newIssue("with deliverable");
        s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "issue", withDeliverable.id(), "code_change",
                        Scenario.ref('a'), Scenario.REASON, "repo/e2e", "Deliverable summary", null, null, null,
                        false)));
        SaveResult noDeliverable = s.newIssue("no deliverable");
        // SQL, not a service: an issue enters RESOLVED only with its deliverable, so no service makes RESOLVED without one
        s.ctx().jdbc().sql("UPDATE issue SET status = 'RESOLVED' WHERE id = ?").param(noDeliverable.id()).update();
        SaveResult completedSpec = s.newSpec("completed spec");
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, s.move("spec", completedSpec.id(), 1, "COMPLETED",
                Scenario.EVIDENCE)));
        SaveResult unknownTask = s.newTask("unknown");
        // SQL, not a service: no transition leads to the task state UNKNOWN
        s.ctx().jdbc().sql("UPDATE task SET state = 'UNKNOWN' WHERE id = ?").param(unknownTask.id()).update();
        SaveResult done = s.newTask("done");
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, s.move("task", done.id(), 1, "COMPLETED",
                Scenario.EVIDENCE)));
        AttentionService attention = s.bean(AttentionService.class);
        SaveResult bare = s.newIssue("bare");
        List<String> found = attention.attention(new AttentionQuery(s.projectId(), null, 1000, null)).items().stream()
                .map(i -> i.kind() + ":" + i.id()).toList();
        assertThat(found).contains(
                "OPEN_WITH_DELIVERABLE:" + withDeliverable.id(),
                "RESOLVED_WITHOUT_DELIVERABLE:" + noDeliverable.id(),
                "SPEC_COMPLETED_NOT_VERIFIED:" + completedSpec.id(),
                "TASK_UNKNOWN:" + unknownTask.id(),
                "DONE_NOT_VERIFIED:" + done.id(),
                "OPEN_NO_OWNER:" + bare.id(),
                "OPEN_NO_OWNER:" + withDeliverable.id());
        s.bean(ReviewService.class).review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER, s.move("task", done.id(), 2, "VERIFIED",
                Scenario.EVIDENCE)));
        s.bean(ReviewService.class).review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER, s.move("spec", completedSpec.id(), 2, "VERIFIED",
                Scenario.EVIDENCE)));
        assertThat(attention.attention(new AttentionQuery(s.projectId(), "DONE_NOT_VERIFIED", 1000, null)).items())
                .isEmpty();
        assertThat(attention.attention(new AttentionQuery(s.projectId(), "SPEC_COMPLETED_NOT_VERIFIED", 1000, null))
                .items()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8614")
    @Test
    @DisplayName("MCR-L05: attention can be narrowed by project and kind")
    void l05_attentionFilters(Scenario s) {
        s.newIssue("one");
        s.newTask("two");
        AttentionService attention = s.bean(AttentionService.class);
        assertThat(attention.attention(new AttentionQuery(s.projectId(), "OPEN_NO_OWNER", null, null)).items())
                .hasSize(1);
        assertThat(attention.attention(new AttentionQuery(s.otherProject(), null, null, null)).items()).isEmpty();
        assertThat(attention.attention(new AttentionQuery(null, "TASK_UNKNOWN", null, null)).items())
                .allSatisfy(i -> assertThat(i.entity()).isEqualTo("task"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8615")
    @Test
    @DisplayName("MCR-ST01: every state is counted, zero when empty, and the totals equal the row counts")
    void st01_counts(Scenario s) {
        SaveResult open = s.newIssue("open");
        SaveResult source = s.newIssue("source");
        s.newIssue("rated later");
        // SQL, not a service: UNRATED is a severity of old rows only, no save accepts it (SVC-SAV-03)
        s.ctx().jdbc().sql("UPDATE issue SET severity = 'UNRATED' WHERE id = ?").param(open.id()).update();
        s.newSpec("sp1");
        s.newTask("t1");
        s.newCriterion("1", "r", "c");
        MergeFixture.merge(s, source.id(), 1, open.id());
        StatsService.Stats stats = s.bean(StatsService.class).stats(new StatsQuery(s.projectId(), null));
        assertThat(stats.issuesByStatus()).containsEntry("OPEN", 2L).containsEntry("MERGED", 1L)
                .containsEntry("VERIFIED", 0L).hasSize(6);
        assertThat(stats.issuesBySeverity()).containsEntry("UNRATED", 1L).containsEntry("P2", 2L)
                .containsEntry("P1", 0L);
        assertThat(stats.specsByStatus()).containsEntry("PLANNED", 1L).hasSize(7);
        assertThat(stats.tasksByState()).containsEntry("PLANNED", 1L).hasSize(7);
        assertThat(stats.criteriaByState()).containsEntry("UNKNOWN", 1L).hasSize(6);
        assertThat(stats.issues()).isEqualTo(s.issueCountInProject());
        assertThat(stats.specs()).isEqualTo(1);
        assertThat(stats.tasks()).isEqualTo(1);
        assertThat(stats.criteria()).isEqualTo(1);
        assertThat(s.bean(StatsService.class).stats(new StatsQuery(null, null)).issues())
                .isGreaterThanOrEqualTo(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8616")
    @Test
    @DisplayName("MCR-ST02: the day bucket is a UTC day, a local midnight changes nothing")
    void st02_utcDays(Scenario s) {
        List<String> stamps = List.of("2026-11-05T14:59:59Z", "2026-11-05T15:00:00Z", "2026-11-05T23:59:59Z",
                "2026-11-06T00:00:00Z");
        stamps.forEach(stamp -> {
            s.ctx().clock().set(Instant.parse(stamp));
            s.newIssue("at " + stamp);
        });
        var days = s.bean(StatsService.class).stats(new StatsQuery(s.projectId(), "day")).createdPerDay();
        assertThat(days).extracting(StatsService.DayCount::day).containsExactly(LocalDate.of(2026, 11, 5),
                LocalDate.of(2026, 11, 6));
        assertThat(days).extracting(StatsService.DayCount::issues).containsExactly(3L, 1L);
        Expect.refused(() -> s.bean(StatsService.class).stats(new StatsQuery(s.projectId(), "hour")), "bucket",
                ValidationReason.UNKNOWN_VALUE, "hour");
    }

    /**
     * Every row of a list, read page by page through the cursor, as a client reads it. The test schema is shared by all
     * service test classes and every test adds a project of its own, so a list of all projects is as long as the run
     * has made it; a test that looks only at the first page depends on how many tests ran before it.
     */
    private static <T> List<T> everyPage(int pageSize, Function<@Nullable String, Page<T>> read) {
        List<T> rows = new ArrayList<>();
        String cursor = null;
        do {
            Page<T> page = read.apply(cursor);
            assertThat(page.items()).hasSizeLessThanOrEqualTo(pageSize);
            rows.addAll(page.items());
            cursor = page.truncated() ? page.nextCursor() : null;
        } while (cursor != null);
        return rows;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8617")
    @Test
    @DisplayName("MCR-P01 / FUP-01: projects with id, code and title, ordered by code, found however many projects there are")
    void p01_projects(Scenario s) {
        CatalogService catalog = s.bean(CatalogService.class);
        long count = s.projectCount();
        int small = (int) Math.max(1, count / 3);
        for (int pageSize : new int[] {1000, small}) {
            List<CatalogService.ProjectView> all = everyPage(pageSize,
                    cursor -> catalog.projects(new ProjectsQuery(pageSize, cursor)));
            assertThat(all).as("page size %d", pageSize).hasSize((int) count)
                    .extracting(CatalogService.ProjectView::id).doesNotHaveDuplicates().contains(s.projectId());
            assertThat(all.stream().map(CatalogService.ProjectView::code).toList()).isSorted();
            CatalogService.ProjectView mine = all.stream()
                    .filter(p -> Objects.equals(p.id(), s.projectId())).findFirst().orElseThrow();
            assertThat(mine.code()).isEqualTo(s.code());
            assertThat(mine.title()).startsWith("Project");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8618")
    @Test
    @DisplayName("MCR-K01: codes of the five groups, retired ones only on request, a change is visible at once")
    void k01_codes(Scenario s) {
        String added = "UI_" + s.code();
        String retired = "OLD_" + s.code();
        CommonCodeService codes = s.bean(CommonCodeService.class);
        codes.set(new CodeCommand("ISSUE_CATEGORY", added, "화면", "UI", "설명", "description", 33, null), TestOwners.OWNER);
        codes.set(new CodeCommand("ISSUE_CATEGORY", retired, "옛", "Old", null, null, 34, "INACTIVE"), TestOwners.OWNER);
        CatalogService catalog = s.bean(CatalogService.class);
        var active = everyPage(1000, cursor -> catalog.codes(new CodesQuery("ISSUE_CATEGORY", null, 1000, cursor)));
        assertThat(active).extracting(CatalogService.CodeView::code).contains(added).doesNotContain(retired);
        var everything = everyPage(1000, cursor -> catalog.codes(new CodesQuery("ISSUE_CATEGORY", true, 1000, cursor)));
        assertThat(everything).extracting(CatalogService.CodeView::code).contains(added, retired);
        CatalogService.CodeView view = everything.stream().filter(c -> Objects.equals(c.code(), added)).findFirst()
                .orElseThrow();
        assertThat(view.nameKo()).isEqualTo("화면");
        assertThat(view.nameEn()).isEqualTo("UI");
        assertThat(view.descriptionKo()).isEqualTo("설명");
        assertThat(view.sortOrder()).isEqualTo(33);
        assertThat(view.state()).isEqualTo(CodeState.ACTIVE);
        assertThat(everything.stream().filter(c -> Objects.equals(c.code(), retired)).findFirst().orElseThrow().state())
                .isEqualTo(CodeState.INACTIVE);
        assertThat(view.direction()).isEqualTo(CodeDirection.CANONICAL);
        var kinds = catalog.codes(new CodesQuery("RELATION_KIND", true, 1000, null)).items();
        assertThat(kinds).filteredOn(c -> c.direction() == CodeDirection.GIVEN)
                .extracting(CatalogService.CodeView::code).contains("caused_by", "blocks")
                .doesNotContain("same_site", "same_family", "same_work_unit", "regression_of");
        assertThat(catalog.codes(new CodesQuery(null, true, 1000, null)).items()).extracting(
                CatalogService.CodeView::group).containsOnly("ISSUE_CATEGORY", "ISSUE_SEVERITY", "DELIVERABLE_KIND",
                        "RELATION_KIND", "PROJECT_KIND", "WORK_RULE_KIND", "RULES_ENFORCEMENT", "TEST_CASE_KIND");
        Expect.refused(() -> catalog.codes(new CodesQuery("X", null, null, null)), "group", ValidationReason.UNKNOWN_VALUE,
                "X");
        Expect.refused(() -> catalog.codes(new CodesQuery("\t", null, null, null)), "group",
                ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8619")
    @Test
    @DisplayName("DBN-003: get takes 200 ids and refuses 201 before any SQL runs")
    void dbn003_getIdCount(Scenario s) {
        List<String> accepted = IntStream.rangeClosed(1, GetService.MAX_IDS).mapToObj(i -> "NONE:I" + i).toList();
        assertThat(s.bean(GetService.class).get(accepted).notFound()).hasSize(GetService.MAX_IDS);

        s.ctx().spy().clear();
        List<String> tooMany = IntStream.rangeClosed(1, GetService.MAX_IDS + 1).mapToObj(i -> "NONE:I" + i).toList();
        LedgerException e = Expect.failure(() -> s.bean(GetService.class).get(tooMany), ValidationCode.VALIDATION_FAILED);

        assertThat(e.args()).containsExactly("ids");
        assertThat(Expect.firstIssue(e).reason()).isEqualTo(ValidationReason.MUST_HOLD_ITEMS);
        assertThat(Expect.firstIssue(e).reasonArgs()).containsExactly("1", "200");
        assertThat(s.ctx().spy().statements()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8620")
    @Test
    @DisplayName("E-31 / MCR-010: reading records, their details, the history and a search changes no record and writes no history")
    void mcr010_readsAreReadOnly(Scenario s) {
        String issueId = s.newIssue("i").id();
        String taskId = s.newTask("t").id();
        Issue issue = s.issue(issueId);
        Task task = s.task(taskId);
        long history = s.historyCount();

        s.bean(GetService.class).get(List.of(issueId, taskId));
        s.bean(DetailService.class).issue(issueId);
        s.bean(DetailService.class).task(taskId);
        rows(s);
        search(s, List.of("i"), null);

        assertThat(s.issue(issueId)).isEqualTo(issue);
        assertThat(s.task(taskId)).isEqualTo(task);
        assertThat(s.historyCount()).isEqualTo(history);
    }

    private static final Pattern INSTANT = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?(Z)?");

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8621")
    @Test
    @DisplayName("MCR-012: every instant of an output ends with Z")
    void mcr012_instantsEndWithZ(Scenario s) {
        SaveResult i = s.resolvedIssue("i");
        s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR, new RecordCaseCommand(Scenario.uuid(), i.id(), "seen",
                Scenario.REASON, null, null, "2026-11-05T09:00:00+01:00"));
        LedgerJson json = s.bean(LedgerJson.class);
        List<String> outputs = List.of(json.write(s.bean(DetailService.class).issue(i.id())).text(),
                json.write(rows(s)).text(), json.write(s.bean(ListService.class).issues(new IssuesQuery(
                        s.projectId(), null, null, null, null, null, null, null)).items()).text());
        assertThat(outputs).allSatisfy(text -> {
            var matcher = INSTANT.matcher(text);
            int found = 0;
            while (matcher.find()) {
                found++;
                assertThat(matcher.group(2)).as(matcher.group()).isEqualTo("Z");
            }
            assertThat(found).isPositive();
        });
    }
}
