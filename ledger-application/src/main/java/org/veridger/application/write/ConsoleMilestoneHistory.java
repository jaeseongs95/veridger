// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.UUID;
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
 * The history of a milestone link that the owner adds or removes at the admin console (the milestone workspace and the milestone
 * panel of a record). The row has the form of a link or an unlink by {@code ledger_batch(op=milestone)}: the record as its entity,
 * {@code milestone} as the changed field and the project of the milestone. It is written by the owner through the admin channel, as
 * the other writes of the owner at the console that are not state changes ({@link SaveService#createForMilestone}); the console form
 * has no reason and no operation key, so the row carries {@link #REASON} and a key of its own. It is written in the transaction of the
 * caller.
 */
@Component
public class ConsoleMilestoneHistory {

    /** The reason of every row: the console form asks for none. */
    public static final String REASON = "Milestone link changed by the owner at the admin console";

    private final HistoryWriter history;

    ConsoleMilestoneHistory(HistoryWriter history) {
        this.history = history;
    }

    /** Records that the item was linked to ({@code linked}) or unlinked from the milestone of {@code milestoneName}. */
    public long record(String project, HistoryEntity kind, String itemId, String milestoneName, boolean linked) {
        WriteContext context = new WriteContext(new GateSession(AuthorId.OWNER, Channel.ADMIN), Reason.of(REASON),
                OperationKey.parse(UUID.randomUUID().toString()));
        ChangeSet changes = linked ? ChangeSet.empty().with("milestone", null, milestoneName)
                : ChangeSet.empty().with("milestone", milestoneName, null);
        return history.append(context, HistoryWriter.Entry.of(kind, itemId, linked ? HistoryOp.LINK : HistoryOp.UNLINK,
                changes).withProject(project));
    }
}
