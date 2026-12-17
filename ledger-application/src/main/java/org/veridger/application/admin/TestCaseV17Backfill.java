// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.TestCaseV17Renumbering.BackfillProject;

/**
 * Idempotent Stage 2 migration coordinator executed after {@code V56__test_case_catalog_v17.sql} by
 * {@code ledger-cli migrate}: renumbers pre-v17 6-digit test case ids ({@code <PROJECT_CODE>-TC-000001}) to
 * {@code <PROJECT_CODE>-TC-<KIND_CODE>-<NNNN>} one project transaction at a time ({@link TestCaseV17Renumbering}).
 * Fresh v17 databases and already-migrated databases complete in a single read query with zero writes.
 */
@Component
public class TestCaseV17Backfill {

    /** One renumbered project: its id, code, and how many pre-v17 test cases were renumbered. */
    public record Renumbered(String projectId, String projectCode, int cases) {
    }

    private final TestCaseV17Renumbering renumbering;

    public TestCaseV17Backfill(TestCaseV17Renumbering renumbering) {
        this.renumbering = renumbering;
    }

    /** Renumbers every project still holding pre-v17 test case ids, one transaction each. */
    public List<Renumbered> backfill() {
        return backfill(done -> {
        });
    }

    /**
     * Renumbers every project still holding pre-v17 test case ids, one transaction each, invoking {@code onProjectDone}
     * immediately after each project's transaction commits so progress is never lost if a later project fails.
     */
    public List<Renumbered> backfill(java.util.function.Consumer<Renumbered> onProjectDone) {
        java.util.Objects.requireNonNull(onProjectDone, "onProjectDone");
        List<BackfillProject> projects = renumbering.projectsNeedingBackfill();
        if (projects.isEmpty()) {
            return List.of();
        }
        List<Renumbered> out = new ArrayList<>(projects.size());
        for (BackfillProject project : projects) {
            Renumbered done = renumbering.renumberProject(project);
            if (done != null) {
                out.add(done);
                onProjectDone.accept(done);
            }
        }
        return out;
    }
}
