// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.UUID;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.GateSession;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.Reason;

/**
 * The history of a milestone, or of a milestone link, that the owner changes at the admin console (the milestone workspace and the milestone
 * panel of a record). The row has the form of a link or an unlink by {@code ledger_batch(op=milestone)}: the record as its entity,
 * {@code milestone} as the changed field and the project of the milestone. It is written by the owner through the admin channel, as
 * the other writes of the owner at the console that are not state changes ({@link SaveService#createForMilestone}); the console form
 * has no reason and no operation key, so the row carries {@link #REASON} and a key of its own. It is written in the transaction of the
 * caller.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class ConsoleMilestoneHistory {

    /** The reason of every row: the console form asks for none. */
    public static final String REASON = "Milestone link changed by the owner at the admin console";

    /** The reason of a row of a milestone that the owner made or changed at the console. */
    public static final String MILESTONE_REASON = "Milestone changed by the owner at the admin console";

    private final HistoryWriter history;

    /** Records that the item was linked to ({@code linked}) or unlinked from the milestone. */
    public void record(String project, HistoryEntity kind, String itemId, String milestoneId, String milestoneName,
            boolean linked) {
        WriteContext context = context(REASON);
        ChangeSet changes = linked ? ChangeSet.empty().with("milestone", null, milestoneName)
                : ChangeSet.empty().with("milestone", milestoneName, null);
        HistoryWriter.Entry entry = HistoryWriter.Entry.of(kind, itemId, linked ? HistoryOp.LINK : HistoryOp.UNLINK, changes)
                .withProject(project);
        history.append(context, linked ? entry.linking(project, kind, itemId, milestoneId)
                : entry.unlinking(project, kind, itemId, milestoneId));
    }

    /**
     * Records a change of the milestone itself by the owner at the console (its creation or a change of its name or
     * description), as a row of the milestone with {@link #MILESTONE_REASON}.
     */
    public void recordMilestone(String project, String milestoneId, HistoryOp op, ChangeSet changes) {
        history.append(context(MILESTONE_REASON), HistoryWriter.Entry.of(HistoryEntity.MILESTONE, milestoneId, op,
                changes).withProject(project));
    }

    /** Holds the numbers of the history before a milestone is renamed or moved ({@link HistoryWriter#holdNumbers}). */
    public void holdNumbers() {
        history.holdNumbers();
    }

    private static WriteContext context(String reason) {
        return new WriteContext(new GateSession(AuthorId.OWNER, Channel.ADMIN), Reason.of(reason),
                OperationKey.parse(UUID.randomUUID().toString()));
    }
}
