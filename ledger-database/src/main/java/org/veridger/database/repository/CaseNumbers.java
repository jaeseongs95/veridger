// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.Map;
import org.veridger.domain.value.TestCaseId;

/**
 * The pages of test cases in the order of their numbers: the kind, and then the number within the kind. The queries name the
 * table of the cases {@code c}; its index on the project, the kind and the number gives the order.
 */
final class CaseNumbers {

    static final String AFTER = "c.kind_code >= :afterKind AND (c.kind_code > :afterKind OR c.kind_seq > :afterNumber) ";
    static final String ORDER = "ORDER BY c.kind_code, c.kind_seq";

    private CaseNumbers() {
    }

    /** The parameters of {@link #AFTER} for the page after a case, or for the first page when it is empty. */
    static Map<String, Object> startingAfter(String caseId) {
        if (caseId.isEmpty()) {
            return Map.of("afterKind", "", "afterNumber", 0L);
        }
        TestCaseId last = TestCaseId.of(caseId);
        return Map.of("afterKind", last.kindCode(), "afterNumber", last.number());
    }
}
