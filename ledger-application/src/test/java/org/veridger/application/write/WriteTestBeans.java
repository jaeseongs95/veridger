// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.application.tests.RecordItems;

/** The entries of {@code TestBeans} for the classes of this package, which only the package can name. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class WriteTestBeans {

    /** The parts of the product that a class is connected with. */
    public static final Map<Class<?>, List<Class<?>>> PARTS = Map.ofEntries(
            Map.entry(LinkSubjects.class, List.of(RecordItems.class)),
            Map.entry(BatchLockPlanner.class, List.of(BatchMilestonePins.class)),
            Map.entry(ConsoleTestCaseOperation.class, List.of(CaseMilestones.class)),
            Map.entry(NewLinks.class, List.of(TestTags.class)),
            Map.entry(SaveOperation.class, List.of(WriteTools.class, NewItemIds.class)),
            Map.entry(ScopeLinkChange.class, List.of(CaseMilestones.class)),
            Map.entry(TestCaseSaveOperation.class, List.of(WriteTools.class, TestMilestones.class, TestTags.class,
                CaseMilestones.class)),
            Map.entry(TestIngestSteps.class, List.of(TestResultRows.class)),
            Map.entry(TestLinkOperation.class, List.of(WriteTools.class, NewLinks.class, LinkSubjects.class,
                ScopeLinkChange.class, TestMilestones.class)),
            Map.entry(TestResultsOperation.class, List.of(WriteTools.class, CaseMilestones.class, TestRuns.class,
                TestIngestRoom.class, TestResultRows.class)),
            Map.entry(TestSyncOperation.class, List.of(WriteTools.class, CaseMilestones.class, TestIngestRoom.class)));
}
