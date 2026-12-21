// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.veridger.database.repository.AttentionQueryRepository;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueQueryRepository;
import org.veridger.database.repository.IssueQueryRepository.Filter;
import org.veridger.database.repository.IssueQueryRepository.Order;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.IssueSummary;
import org.veridger.database.support.LedgerDataJdbcTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.MaxRows;

/**
 * REPO-062 (attention, one text): the attention list, the filters of the entity lists and the counts are made from the one
 * {@code AttentionSql}, so a kind means the same thing in all of them. The sources say it, and the rows of the database show it.
 */
@LedgerDataJdbcTest
class AttentionSingleSourceTest {

    private static final Path REPOSITORIES = Path.of("src", "main", "java", "org", "veridger", "database",
            "repository");

    /**
     * Pieces of the meaning of the six kinds: they are written in {@code AttentionSql} and nowhere else. The states are
     * bound parameters, so the pieces are the Java text that names them.
     */
    private static final List<String> MEANINGS = List.of("text(IssueStatus.RESOLVED, IssueStatus.VERIFIED)",
            "FROM deliverable x", "text(TaskState.UNKNOWN)", "text(IssueStatus.OPEN) + \" AND owner_actor_id IS NULL",
            "text(SpecStatus.COMPLETED)");

    @Autowired
    private ApplicationContext context;

    @Autowired
    private IssueQueryRepository queries;

    @Autowired
    private IssueRepository issues;

    @Autowired
    private DeliverableRepository deliverables;

    @Autowired
    private IdAllocator ids;

    @Autowired
    private AttentionQueryRepository attention;

    private Seed seed;

    @BeforeEach
    void setUp() {
        seed = new Seed(context);
    }

    private static String source(String file) throws IOException {
        return Files.readString(REPOSITORIES.resolve(file));
    }

    @Test
    @DisplayName("REPO-062: the attention list and its counts, the issue list, the spec list and the task list read the meaning of a kind from AttentionSql, and none of the repositories writes it a second time")
    void repo062_theKindsAreWrittenOnce() throws IOException {
        assertThat(source("AttentionQueryRepository.java")).contains("AttentionSql.branch(", "AttentionSql.countLimited(");
        assertThat(source("IssueQueryRepository.java")).contains("AttentionSql.condition(AttentionKind.OPEN_WITH_DELIVERABLE, HistoryEntity.ISSUE)");
        assertThat(source("SpecQueryRepository.java")).contains("AttentionSql.condition(AttentionKind.SPEC_COMPLETED_NOT_VERIFIED, HistoryEntity.SPEC)");
        assertThat(source("TaskQueryRepository.java")).contains("AttentionSql.condition(AttentionKind.TASK_UNKNOWN, HistoryEntity.TASK)");

        List<String> writtenTwice = new ArrayList<>();
        try (Stream<Path> files = Files.list(REPOSITORIES)) {
            for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".java")).toList()) {
                if ("AttentionSql.java".equals(file.getFileName().toString())) {
                    continue;
                }
                String text = Files.readString(file);
                for (String meaning : MEANINGS) {
                    if (text.contains(meaning)) {
                        writtenTwice.add(file.getFileName() + ": " + meaning);
                    }
                }
            }
        }
        assertThat(writtenTwice).isEmpty();
        // every kind has its condition there
        String text = source("AttentionSql.java");
        for (String meaning : MEANINGS) {
            assertThat(text).contains(meaning);
        }
        assertThat(text).contains("text(TaskState.COMPLETED)");
    }

    @Test
    @DisplayName("REPO-062: for each issue kind the filter of the issue list, the items of the attention list and the count are the same rows")
    void repo062_listFilterAndCountAgree() {
        Project project = seed.project();
        Issue openWithDeliverable = seed.issue(project, 1, "open with deliverable", LedgerTestContext.START);
        Issue openNoOwner = seed.issue(project, 2, "open no owner", LedgerTestContext.START);
        Issue resolvedNoDeliverable = LedgerTestContext.as(Seed.ALICE, () -> issues.save(
                seed.issue(project, 3, "resolved", LedgerTestContext.START)
                        .transitioned(IssueStatus.RESOLVED, null, LedgerTestContext.START)));
        deliverables.insert(Deliverable.record(ids.next(Counter.DELIVERABLE), DeliverableTarget.ISSUE,
                openWithDeliverable.id().value(), CodeValue.of("CODE_PATCH"), "d".repeat(40), null, "a deliverable",
                null, null, null, null, Seed.ALICE, LedgerTestContext.START));
        var counts = attention.counts(project.id(), 10);

        for (AttentionKind kind : List.of(AttentionKind.OPEN_WITH_DELIVERABLE,
                AttentionKind.RESOLVED_WITHOUT_DELIVERABLE, AttentionKind.OPEN_NO_OWNER)) {
            List<String> listed = attention.page(project.id(), kind, MaxRows.DEFAULT, null).rows().stream()
                    .map(AttentionQueryRepository.Item::id).toList();
            List<String> filtered = queries.page(project.id(), new Filter(null, null, null, null, null, null, kind),
                    MaxRows.DEFAULT, Order.OLDEST_FIRST, null).rows().stream().map(IssueSummary::id)
                    .map(IssueId::value).toList();
            assertThat(filtered).as("the issue list filtered by %s", kind).containsExactlyInAnyOrderElementsOf(listed);
            assertThat(counts.get(kind).count()).as("the count of %s", kind).isEqualTo(listed.size());
            assertThat(counts.get(kind).atLeast()).isFalse();
        }
        assertThat(attention.page(project.id(), AttentionKind.OPEN_WITH_DELIVERABLE, MaxRows.DEFAULT, null).rows())
                .extracting(AttentionQueryRepository.Item::id).containsExactly(openWithDeliverable.id().value());
        assertThat(attention.page(project.id(), AttentionKind.OPEN_NO_OWNER, MaxRows.DEFAULT, null).rows())
                .extracting(AttentionQueryRepository.Item::id)
                .containsExactlyInAnyOrder(openWithDeliverable.id().value(), openNoOwner.id().value());
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_WITHOUT_DELIVERABLE, MaxRows.DEFAULT, null)
                .rows()).extracting(AttentionQueryRepository.Item::id).containsExactly(resolvedNoDeliverable.id().value());
    }
}
