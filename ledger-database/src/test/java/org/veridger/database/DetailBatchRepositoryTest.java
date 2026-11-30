// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.support.LedgerDataJdbcTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.RecordingDataSource;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueCase;
import org.veridger.domain.model.Project;
import org.veridger.domain.value.IssueId;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/**
 * T-0015 and T-0024: the reads of several ids at once of the repositories that the details use: a list of ids of one
 * kind is one statement (more than one only for each chunk of 500), and each id is answered by its own rows.
 */
@LedgerDataJdbcTest
class DetailBatchRepositoryTest {

    private static final Instant START = LedgerTestContext.START;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private RecordingDataSource spy;

    @Autowired
    private IssueRepository issues;

    @Autowired
    private IssueCaseRepository cases;

    @Autowired
    private IdAllocator ids;

    private Seed seed;

    @BeforeEach
    void setUp() {
        seed = new Seed(context);
    }

    private IssueCase observe(IssueId issue, String observation) {
        return cases.insert(IssueCase.observe(ids.next(Counter.ISSUE_CASE), issue, observation, null, null, null,
                Seed.ALICE, START));
    }

    @Test
    @DisplayName("T0024-R1: the issues of a list of ids and the cases of a list of issues are read by one statement each, and are exactly the rows of the ids in the list")
    void aListOfIdsReadsExactlyThoseRows() {
        Project project = seed.project();
        Issue i1 = seed.issue(project, 1, "one", START);
        Issue i2 = seed.issue(project, 2, "two", START);
        Issue i3 = seed.issue(project, 3, "three", START);
        IssueCase c1 = observe(i2.id(), "on two");
        IssueCase c2 = observe(i1.id(), "on one");
        IssueCase c3 = observe(i2.id(), "again on two");
        observe(i3.id(), "on three");
        spy.clear();

        assertThat(issues.findByIdIn(List.of(i1.id(), i3.id()))).extracting(Issue::id)
                .containsExactlyInAnyOrder(i1.id(), i3.id());
        assertThat(spy.statements()).hasSize(1);
        assertThat(issues.findByIdIn(List.of(i2.id(), IssueId.of(project.code(), 99)))).extracting(Issue::id)
                .containsExactly(i2.id());

        spy.clear();
        assertThat(cases.findByIssueIdInOrderById(List.of(i1.id(), i2.id()))).extracting(IssueCase::id)
                .containsExactly(c1.id(), c2.id(), c3.id());
        assertThat(spy.statements()).hasSize(1);
        assertThat(cases.findByIssueIdInOrderById(List.of(i1.id()))).extracting(IssueCase::issueId)
                .containsOnly(i1.id());
    }
}
