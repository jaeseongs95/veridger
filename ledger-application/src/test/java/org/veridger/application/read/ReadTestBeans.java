// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.application.tests.RecordItems;

/** The entries of {@code TestBeans} for the classes of this package, which only the package can name. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ReadTestBeans {

    /** The parts of the product that a class is connected with. */
    public static final Map<Class<?>, List<Class<?>>> PARTS = Map.ofEntries(
            Map.entry(LinkReads.class, List.of(RecordItems.class)),
            Map.entry(DetailService.class, List.of(LinkedRecords.class, IssueObservations.class)),
            Map.entry(TestStandingReads.class, List.of(LinkReads.class, CaseRows.class)));
}
