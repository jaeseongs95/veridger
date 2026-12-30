// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.DetailScreens;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.MilestoneWorkspaceScreens;
import org.veridger.application.admin.MilestoneWorkspaceScreens.WorkspaceRequest;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.PageModel;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ConsoleMilestoneHistory;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.AuthorId;

/**
 * A milestone link that the owner adds or removes at the admin console (the milestone workspace and the milestone panel of a record)
 * is recorded in the history of the record like a link or an unlink by {@code ledger_batch(op=milestone)}: the same changes and the
 * project of the milestone, written by the owner through the admin channel. A request that changes no link records nothing.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class ConsoleMilestoneHistoryTest {

    private static final FailurePage<PageModel> NO_PAGE = _ -> {
    };

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8159")
    @Test
    @DisplayName("a link and an unlink in the milestone workspace record LINK and UNLINK history rows in the form of op=milestone")
    void workspaceLinkAndUnlinkAreRecorded(Scenario s) {
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_create", "milestone_update");
        s.bean(MilestoneService.class).add(s.projectId(), "M-W", null);
        String milestoneId = workspaceMilestoneId(s);
        String task = s.newTask("console-task").id();
        String reference = s.newTask("reference-task").id();
        batchWorkspace(s, List.of(reference), null);
        batchWorkspace(s, null, List.of(reference));
        MilestoneWorkspaceScreens screens = s.bean(MilestoneWorkspaceScreens.class);
        WorkspaceRequest shown = new WorkspaceRequest(s.projectId(), milestoneId, "task", null, null, null, null, null, 25);

        // remove=false links, remove=true unlinks; repeating either call changes nothing
        screens.changeItemLink(shown, task, false, NO_PAGE);
        screens.changeItemLink(shown, task, false, NO_PAGE);
        screens.changeItemLink(shown, task, true, NO_PAGE);
        screens.changeItemLink(shown, task, true, NO_PAGE);

        List<HistoryEntry> rows = linkRows(s, HistoryEntity.TASK, task);
        assertThat(rows).as("one row per link that changed; a link that was there and an unlink of none record nothing")
                .extracting(HistoryEntry::op).containsExactly(HistoryOp.LINK, HistoryOp.UNLINK);
        List<HistoryEntry> referenceRows = linkRows(s, HistoryEntity.TASK, reference);
        assertThat(rows).extracting(HistoryEntry::changes).as("the changes of a link and an unlink by op=milestone")
                .containsExactlyElementsOf(referenceRows.stream().map(HistoryEntry::changes).toList());
        assertRecordedByTheOwner(rows, s.projectId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8160")
    @Test
    @DisplayName("attaching and detaching a milestone in the panel of a record record LINK and UNLINK history rows in the form of op=milestone")
    void recordPanelLinkAndUnlinkAreRecorded(Scenario s) {
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_create", "milestone_update");
        s.bean(MilestoneService.class).add(s.projectId(), "M-P", null);
        String issue = s.newIssue("console-issue").id();
        DetailScreens screens = s.bean(DetailScreens.class);

        screens.changeIssueMilestone(issue, "M-P", false, NO_PAGE);
        screens.changeIssueMilestone(issue, "M-P", true, NO_PAGE);

        List<HistoryEntry> rows = linkRows(s, HistoryEntity.ISSUE, issue);
        assertThat(rows).extracting(HistoryEntry::op).containsExactly(HistoryOp.LINK, HistoryOp.UNLINK);
        assertThat(rows).extracting(row -> s.changes(Objects.requireNonNull(row.id())).entries().get("milestone"))
                .extracting(change -> change.before() + "->" + change.after()).containsExactly("null->M-P", "M-P->null");
        assertRecordedByTheOwner(rows, s.projectId());
    }

    private static void assertRecordedByTheOwner(List<HistoryEntry> rows, String project) {
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.projectId()).isEqualTo(project);
            assertThat(row.authorId().value()).isEqualTo(AuthorId.OWNER.value());
            assertThat(row.login()).isEqualTo(Channel.ADMIN.login());
            assertThat(row.reason()).isEqualTo(ConsoleMilestoneHistory.REASON);
            assertThat(row.ownerKey()).isNull();
        });
        assertThat(rows).extracting(HistoryEntry::operationKey).doesNotHaveDuplicates();
    }

    private static void batchWorkspace(Scenario s, @Nullable List<String> link, @Nullable List<String> unlink) {
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.Milestone(s.projectId(),
                "M-W", Scenario.REASON, false, null,
                link == null ? null : new BatchOpInput.MilestoneItems(null, null, link),
                unlink == null ? null : new BatchOpInput.MilestoneItems(null, null, unlink))));
    }

    private static List<HistoryEntry> linkRows(Scenario s, HistoryEntity entity, String id) {
        return s.history(entity, id).stream().filter(row -> row.op() == HistoryOp.LINK || row.op() == HistoryOp.UNLINK)
                .toList();
    }

    private static String workspaceMilestoneId(Scenario s) {
        return s.bean(MilestoneService.class).list(s.projectId(), true).stream().filter(m -> "M-W".equals(m.name()))
                .findFirst().orElseThrow().id();
    }
}
