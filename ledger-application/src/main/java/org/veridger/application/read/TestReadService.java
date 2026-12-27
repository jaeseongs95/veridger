// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.tests.CoverageReads.MilestoneCoverage;
import org.veridger.application.tests.RecordChecks;
import org.veridger.application.tests.RecordEvidence;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CodeCoverage;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.rule.TestView;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TestRunId;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * Reads project-owned test cases, runs, gaps, and scopes for {@code ledger_tests}. Supported views:
 * {@code catalog}, {@code case}, {@code runs}, {@code run}, {@code gaps}, {@code scope}, and {@code tags}.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class TestReadService {

    /**
     * Query parameters for {@code ledger_tests}. {@code specId}, {@code tag} and {@code withoutTest} narrow the catalog: to the
     * cases that check a specification, to those that carry a tag, and to those that no test checks.
     */
    public record Query(@Nullable String project, @Nullable String milestoneId, @Nullable String milestone,
            @Nullable String view, @Nullable String id, @Nullable String kind, @Nullable String state,
            @Nullable String priority, @Nullable String specId, @Nullable String tag, @Nullable Boolean withoutTest,
            @Nullable String contains,
            @Nullable Boolean unmetOnly, @Nullable Integer maxRows, @Nullable String cursor, @Nullable Boolean unlinked) {

        /** A query without the filter of the cases that no record links. */
        public Query(@Nullable String project, @Nullable String milestoneId, @Nullable String milestone,
                @Nullable String view, @Nullable String id, @Nullable String kind, @Nullable String state,
                @Nullable String priority, @Nullable String specId, @Nullable String tag, @Nullable Boolean withoutTest,
                @Nullable String contains, @Nullable Boolean unmetOnly, @Nullable Integer maxRows, @Nullable String cursor) {
            this(project, milestoneId, milestone, view, id, kind, state, priority, specId, tag, withoutTest, contains, unmetOnly,
                    maxRows, cursor, null);
        }

        /** Convenience constructor without the filters of the catalog other than a text. */
        public Query(@Nullable String project, @Nullable String milestoneId, @Nullable String milestone,
                @Nullable String view, @Nullable String id, @Nullable String contains, @Nullable Boolean unmetOnly,
                @Nullable Integer maxRows, @Nullable String cursor) {
            this(project, milestoneId, milestone, view, id, null, null, null, null, null, null, contains, unmetOnly, maxRows,
                    cursor);
        }
    }

    /** The test that checks a case, as the last sync of its suite gave it. */
    public record TestRow(String name, String suite, @Nullable String framework, @Nullable String path, boolean disabled) {
    }

    /**
     * One project-owned test case with its full specification for QA, the test that checks it (none when no sync linked one), the
     * milestones it is linked to, and the records that are linked to it as checked by it ({@code checks}). {@code view=case} also
     * gives its newest published result ({@code lastResult}).
     */
    public record CaseRow(String id, String kind, String title, @Nullable String summary, String purpose,
            @Nullable String preconditions,
            @Nullable String inputs, @Nullable String steps, @Nullable String expectedResult,
            @Nullable String postconditions, @Nullable String environment, @Nullable String priority,
            List<String> tags, @Nullable String priorId, String state, long version, @Nullable TestRow test,
            List<String> milestoneIds, List<CheckRef> checks, String createdBy, Instant createdAt, String updatedBy,
            Instant updatedAt, List<CheckRef> indirect, RecordEvidence.@Nullable LastResult lastResult) {
    }

    /** A record that a test case checks: its kind as the name of {@code op=test_link} takes it, and its id. */
    public record CheckRef(String entity, String id) {
    }

    /** One test run in short. */
    public record RunRow(String id, long runNo, String runKey, @Nullable String environment, String source,
            String state, int pass, int fail, int error, int skip, int flaky, String createdBy, Instant createdAt,
            @Nullable Instant publishedAt, @Nullable CodeCoverage coverage) {
    }

    /** What the test of a case gave for one set of values or one environment. */
    public record PartRow(@Nullable String variant, @Nullable String name, String outcome, boolean flaky,
            @Nullable Long durationMs, @Nullable String message) {
    }

    /**
     * One result of a run. {@code partCount} is the number of its parts. {@code unmetParts} are the gravest of its parts that did
     * not pass, so that a failure tells the values and the environment it came from, and {@code moreUnmetParts} counts the kept
     * parts that did not pass and are not listed.
     */
    public record ResultRow(String caseId, @Nullable String kind, @Nullable String title, String outcome, boolean flaky,
            int attempts, @Nullable Long durationMs, @Nullable String message, int partCount, List<PartRow> unmetParts,
            int moreUnmetParts) {
    }

    /** A case of a milestone or scope with where it stands and whether no test checks it. */
    public record GapRow(String caseId, @Nullable String kind, @Nullable String title, boolean withoutTest,
            String standing) {
    }

    /**
     * One link of a record to the cases that check it. {@code itemNo} and {@code itemText} are the item that the case checks, as the
     * text of the record reads now; {@code recheck} tells that the item it names is no longer in the text, and {@code itemText} is
     * then the text as it read when the link was made; {@code carried} tells that the link was carried from another item.
     */
    public record LinkRow(int linkNo, String mode, String kind, String pattern, @Nullable Integer itemNo,
            @Nullable String itemText, boolean carried, boolean recheck, String linkedBy, Instant linkedAt) {
    }

    /** One item of a specification or a task, with the cases that links name as checking it and where it stands by them. */
    public record ItemRow(int no, String text, List<String> caseIds, RecordChecks.ItemStanding standing) {
    }

    /**
     * A record with its links to the cases that check it: an issue, a task, a specification, an observed case of an issue, a decision
     * record or a work rule; for an issue or a task the milestone that judges it, and for a specification or a task its items;
     * the newest published result of each case that the record names.
     */
    public record LinksRow(String entity, String id, @Nullable String milestoneId, List<LinkRow> links, List<ItemRow> items,
            List<RecordEvidence.LastResult> lastResults) {
    }

    /** One tag of the project; {@code version} is the version to pass to a change of it. */
    public record TagRow(String code, String name, String state, long version) {
    }

    /**
     * A test case linked to a purpose as it stands in the milestone asked for ({@code standing} null when it is not of it), whether
     * it tries a way around the purpose, and the commit and time of its latest result; {@code otherCommit} tells that this commit
     * is not the one of the latest run of the milestone.
     */
    public record PurposeCaseRow(String caseId, String title, String kind, boolean bypass, @Nullable String standing,
            @Nullable String commit, @Nullable Instant at, boolean otherCommit) {
    }

    /**
     * A purpose of the project: its text, its state, the change that an agent proposed for a confirmed one ({@code proposedText},
     * empty for its retirement), and its version. With a milestone, where a confirmed purpose stands there with its end-to-end cases
     * and the other cases linked to it, which are kept for reference and do not count.
     */
    public record PurposeRow(String id, String text, String state, @Nullable String proposedText, long version,
            @Nullable String standing, List<PurposeCaseRow> endToEnd, List<PurposeCaseRow> reference) {
    }

    /** Structured response for all {@code ledger_tests} views. */
    public record View(String view, String projectId, @Nullable String milestoneId, @Nullable TestTally tally,
            @Nullable CaseRow testCase, @Nullable RunRow run, @Nullable List<CaseRow> cases,
            @Nullable List<RunRow> runs, @Nullable List<ResultRow> results, @Nullable List<GapRow> gaps,
            boolean truncated, @Nullable String nextCursor, @Nullable LinksRow links,
            @Nullable List<TagRow> tags, @Nullable MilestoneCoverage coverage, @Nullable List<PurposeRow> purposes,
            RecordChecks.@Nullable Coverage records) {

        /** A view with the purposes of a project and without the coverage of its records. */
        public View(String view, String projectId, @Nullable String milestoneId, @Nullable TestTally tally,
                @Nullable CaseRow testCase, @Nullable RunRow run, @Nullable List<CaseRow> cases,
                @Nullable List<RunRow> runs, @Nullable List<ResultRow> results, @Nullable List<GapRow> gaps,
                boolean truncated, @Nullable String nextCursor, @Nullable LinksRow links, @Nullable List<TagRow> tags,
                @Nullable MilestoneCoverage coverage, @Nullable List<PurposeRow> purposes) {
            this(view, projectId, milestoneId, tally, testCase, run, cases, runs, results, gaps, truncated, nextCursor, links,
                    tags, coverage, purposes, null);
        }

        /** A view with the code coverage of a milestone and without purposes. */
        public View(String view, String projectId, @Nullable String milestoneId, @Nullable TestTally tally,
                @Nullable CaseRow testCase, @Nullable RunRow run, @Nullable List<CaseRow> cases,
                @Nullable List<RunRow> runs, @Nullable List<ResultRow> results, @Nullable List<GapRow> gaps,
                boolean truncated, @Nullable String nextCursor, @Nullable LinksRow links, @Nullable List<TagRow> tags,
                @Nullable MilestoneCoverage coverage) {
            this(view, projectId, milestoneId, tally, testCase, run, cases, runs, results, gaps, truncated, nextCursor, links,
                    tags, coverage, null);
        }

        /** A view without the code coverage of a milestone, which only the list of its runs has. */
        public View(String view, String projectId, @Nullable String milestoneId, @Nullable TestTally tally,
                @Nullable CaseRow testCase, @Nullable RunRow run, @Nullable List<CaseRow> cases,
                @Nullable List<RunRow> runs, @Nullable List<ResultRow> results, @Nullable List<GapRow> gaps,
                boolean truncated, @Nullable String nextCursor, @Nullable LinksRow links, @Nullable List<TagRow> tags) {
            this(view, projectId, milestoneId, tally, testCase, run, cases, runs, results, gaps, truncated, nextCursor, links,
                    tags, null, null);
        }
    }

    private final ProjectRepository projects;
    private final Cursors cursors;
    private final TestCaseReads cases;
    private final TestRunReads runs;
    private final TestStandingReads standings;
    private final TestCheckReads checks;

    /** Reads a view for a reader of the project of the query alone: the answer names no record of another project. */
    public View read(Query q) {
        return read(q, Set.of());
    }

    /**
     * Reads a view for a reader who may also read the projects of {@code readable}: a record that a case checks through a link
     * into another project is named only when the reader may read that project.
     */
    public View read(Query q, Set<String> readable) {
        String project = VisibleText.text("project_id", q.project(), false, true);
        if (project == null) {
            throw ValidationException.invalid("project_id", ValidationReason.REQUIRED);
        }
        if (!projects.existsById(ProjectId.of(project))) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", project));
        }
        String id = VisibleText.text("id", q.id(), false, true);
        TestView view = q.view() == null ? defaultView(id) : Tokens.parse("view", q.view(), TestView.values());
        int limit = cursors.maxRows(q.maxRows()).value();
        boolean unmetOnly = view == TestView.RUN && Boolean.TRUE.equals(q.unmetOnly());
        return switch (view) {
            case CATALOG -> cases.catalog(project, q, limit);
            case CASE -> cases.singleCase(project, id, readable);
            case RUNS -> runs.runList(project, q, limit);
            case RUN -> runs.run(project, id, unmetOnly, limit, q.cursor());
            case GAPS -> standings.gaps(project, q, limit);
            case LINKS -> standings.links(project, id, limit, q.cursor());
            case TAGS -> cases.tagList(project, limit, q.cursor());
            case PURPOSES -> checks.purposes(project, q);
            case COVERAGE -> checks.recordCoverage(project, q);
        };
    }

    private static TestView defaultView(@Nullable String id) {
        if (id == null) {
            return TestView.CATALOG;
        }
        return TestRunId.FORMAT.matcher(id).matches() ? TestView.RUN : TestView.CASE;
    }
}
