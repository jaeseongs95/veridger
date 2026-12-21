// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;

/**
 * Numbers every project whose milestones the schema upgrade left with a temporary sort order, one transaction for each project
 * ({@link MilestoneOrderNumbering#number}), so that a run that stops part way keeps the projects it numbered and the next run
 * numbers only the others. It holds no transaction itself: the stored answers of the batch writes are read once, before the
 * projects.
 */
@Component
public class MilestoneOrderBackfill {

    /** One numbered project: how many milestones it has, how many were placed by a record and how many by their name. */
    public record Numbered(String projectId, int milestones, int byRecord, int byName) {
    }

    private final MilestoneOrderNumbering numbering;

    public MilestoneOrderBackfill(MilestoneOrderNumbering numbering) {
        this.numbering = numbering;
    }

    /** Numbers every project that has a milestone without a sort order, one transaction each; returns them in order. */
    public List<Numbered> backfill() {
        List<Numbered> numbered = new ArrayList<>();
        backfill(numbered::add);
        return numbered;
    }

    /** Numbers every project without a sort order, handing each numbered project to {@code onNumbered} as it commits. */
    public void backfill(Consumer<Numbered> onNumbered) {
        Objects.requireNonNull(onNumbered, "onNumbered");
        List<String> projects = numbering.projectsToNumber();
        if (projects.isEmpty()) {
            return;
        }
        Map<String, Instant> created = numbering.createdByReceipts();
        for (String project : projects) {
            Numbered done = numbering.number(project, created);
            if (done != null) {
                onNumbered.accept(done);
            }
        }
    }
}
