// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.AttentionQueryRepository.Item;
import org.veridger.database.repository.AttentionQueryRepository.Position;
import org.veridger.database.repository.TestCaseRepository.CaseCandidate;
import org.veridger.database.repository.TestRunRepository.Result;
import org.veridger.database.repository.TestScopeRepository.Owner;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.StoredResults;
import org.veridger.database.support.Seed;
import org.veridger.database.support.TestCaseRows;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueTaskLink;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.MilestoneCaseView;
import org.veridger.domain.rule.MilestoneItemView;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.OperationKey;

/** Lists follow the numbers of the ids: a number has four digits at least and grows longer after 9999. */
@VeridgerKind("INT")
@DatabaseTest
class NumberOrderTest {

    private static final Instant T0 = LedgerTestContext.START;

    private LedgerTestContext ctx;
    private Seed seed;
    private Project project;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
        project = seed.project();
    }

    /** The ids of all pages of one row each, the next page asked after the last row of the page before. */
    private static List<String> paged(Function<String, List<String>> page) {
        List<String> out = new ArrayList<>();
        List<String> found = page.apply("");
        while (!found.isEmpty()) {
            out.add(found.getFirst());
            found = page.apply(found.getFirst());
        }
        return out;
    }

    private long historyRow() {
        long id = ctx.tx(() -> ctx.bean(IdAllocator.class).next(Counter.HISTORY));
        ctx.tx(() -> ctx.bean(HistoryRepository.class).insert(new HistoryEntry(id, T0, Seed.ALICE, Channel.AUTHOR.login(),
                ActorAssurance.DECLARED, HistoryEntity.TASK, project.code().value() + "-T-0001", HistoryOp.EDIT, null, null,
                JsonDocument.EMPTY_OBJECT, null, "the case is not needed", null, null, null,
                new OperationKey(UUID.randomUUID().toString()), null, null, null, project.id().value())));
        return id;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10336")
    @Test
    @DisplayName("the lists of cases and their pages follow the numbers of the cases, also past 9999")
    void casesFollowTheirNumbers() {
        TestCaseRows rows = new TestCaseRows(ctx.jdbc(), project, T0);
        String id = project.id().value();
        String milestone = rows.milestone("1.0", 1);
        List<String> cases = rows.numbered(2000, 9999, 10000, 10001);
        List<String> mixed = List.of(cases.get(2), cases.get(0), cases.get(3), cases.get(1));
        Owner task = new Owner(HistoryEntity.TASK.token(), project.code().value() + "-T-0001");
        String runId = project.code().value() + "-TR-0001";
        TestCaseRepository catalog = ctx.bean(TestCaseRepository.class);
        TestRunRepository runs = ctx.bean(TestRunRepository.class);
        TestScopeRepository scopes = ctx.bean(TestScopeRepository.class);
        TestScopeDropRepository drops = ctx.bean(TestScopeDropRepository.class);
        long history = historyRow();
        ctx.txVoid(() -> {
            catalog.linkCases(mixed.stream().map(each -> new TestCaseRepository.MilestoneLink(id, each, milestone, false, 0,
                    Seed.ALICE.value(), T0)).toList());
            runs.insertRun(new TestRunRepository.Run(runId, id, milestone, 1, "rk-1", "a".repeat(64), "linux", TestRunSource.LOCAL,
                    null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0, Seed.ALICE.value(), T0, null, 0));
            StoredResults.insert(ctx, runId, mixed.stream().map(each -> new Result(each, 1, TestOutcome.PASS, false, 1, 1L, null)).toList());
            scopes.replaceMembers(task, id, milestone, mixed);
        });

        assertThat(paged(after -> runs.resultPage(runId, after, false, 1).stream().map(Result::caseId).toList()))
                .as("results of a run").containsExactlyElementsOf(cases);
        assertThat(paged(after -> catalog.milestoneCasePage(id, milestone, MilestoneCaseView.ALL, null, after, 1, false).stream()
                .map(CaseCandidate::caseId).toList())).as("cases of a milestone").containsExactlyElementsOf(cases);
        assertThat(scopes.members(task)).as("scope of a task").containsExactlyElementsOf(cases);

        ctx.txVoid(() -> {
            scopes.replaceMembers(task, id, milestone, List.of());
            drops.replace(task, id, milestone, mixed, history);
        });
        assertThat(paged(after -> drops.casePage(milestone, null, after, 1))).as("dropped cases").containsExactlyElementsOf(cases);
        assertThat(drops.ofOwner(task, id)).extracting(TestScopeDropRepository.Drop::caseId).containsExactlyElementsOf(cases);
        assertThat(drops.ofMilestone(milestone, mixed)).extracting(TestScopeDropRepository.Drop::caseId)
                .containsExactlyElementsOf(cases);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10337")
    @Test
    @DisplayName("the attention list with its pages and the lists of linked items follow the numbers, also past 9999")
    void itemsFollowTheirNumbers() {
        List<Issue> issues = List.of(seed.issue(project, 2000, "a", T0), seed.issue(project, 9999, "b", T0),
                seed.issue(project, 10000, "c", T0), seed.issue(project, 10001, "d", T0));
        List<String> ids = issues.stream().map(issue -> issue.id().value()).toList();
        Task task = seed.task(project, 1, "work");
        LinkRepository links = ctx.bean(LinkRepository.class);
        ctx.txVoid(() -> issues.reversed().forEach(issue -> links.add(new IssueTaskLink(issue.id(), task.id(), Seed.ALICE))));

        assertThat(links.issuesOfTask(task.id())).containsExactlyElementsOf(ids);
        assertThat(links.issuesOfTasks(List.of(task.id().value())).get(task.id().value())).containsExactlyElementsOf(ids);

        AttentionQueryRepository attention = ctx.bean(AttentionQueryRepository.class);
        assertThat(paged(after -> attentionAfter(attention, AttentionKind.OPEN_NO_OWNER, after))).as("one kind")
                .containsExactlyElementsOf(ids);
        assertThat(paged(after -> attentionAfter(attention, null, after))).as("every kind").containsExactlyElementsOf(ids);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d5-1")
    @Test
    @DisplayName("the items and link candidates of a milestone and the targets of a verification follow the numbers, also past 9999")
    void milestoneItemsAndVerificationTargetsFollowTheirNumbers() {
        List<String> ids = Stream.of(2000, 9999, 10000, 10001)
                .map(number -> seed.issue(project, number, "issue " + number, T0).id().value()).toList();
        String task = seed.task(project, 1, "work").id().value();
        String pid = project.id().value();
        String milestone = pid + "|1.0";
        String empty = pid + "|2.0";
        MilestoneRepository milestones = ctx.bean(MilestoneRepository.class);
        ctx.txVoid(() -> {
            milestones.insert(pid, milestone, "1.0", null);
            milestones.insert(pid, empty, "2.0", null);
            ids.reversed().forEach(id -> milestones.linkItem(pid, HistoryEntity.ISSUE, id, milestone));
        });

        List<String> pages = new ArrayList<>();
        for (int skipped = 0; skipped < ids.size(); skipped++) {
            milestones.itemPage(pid, milestone, HistoryEntity.ISSUE, MilestoneItemView.ALL, null, skipped, 1).items()
                    .forEach(item -> pages.add(item.id()));
        }
        assertThat(pages).as("items of a milestone, page by page").containsExactlyElementsOf(ids);
        assertThat(milestones.linkCandidates(pid, empty, HistoryEntity.ISSUE, "", 2))
                .extracting(MilestoneRepository.LinkCandidate::id).as("the newest, when not all fit")
                .containsExactly(ids.get(3), ids.get(2));
        assertThat(milestones.linkCandidates(pid, milestone, HistoryEntity.ISSUE, "", 10))
                .extracting(MilestoneRepository.LinkCandidate::id).as("linked ones, newest first")
                .containsExactlyElementsOf(ids.reversed());

        VerificationRepository verifications = ctx.bean(VerificationRepository.class);
        String record = project.code().value() + "-VER-0001";
        List<VerificationRepository.Target> targets = new ArrayList<>(ids.stream()
                .map(id -> new VerificationRepository.Target(DeliverableTarget.ISSUE, id)).toList());
        targets.add(new VerificationRepository.Target(DeliverableTarget.TASK, task));
        ctx.txVoid(() -> verifications.insert(new VerificationRepository.Stored(record, pid, 1, VerificationVerdict.PASS,
                "ran the suite", "linux", T0, T0, Seed.ALICE.value()), targets.reversed(), List.of(), List.of()));

        assertThat(verifications.targets(record)).containsExactlyElementsOf(targets);
        assertThat(verifications.targetsOf(List.of(record)).get(record)).containsExactlyElementsOf(targets);
    }

    private List<String> attentionAfter(AttentionQueryRepository attention, @Nullable AttentionKind asked, String after) {
        return attention.page(project.id(), asked, MaxRows.of(1),
                after.isEmpty() ? null : new Position(AttentionKind.OPEN_NO_OWNER, after)).rows().stream().map(Item::id).toList();
    }
}
