// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/** What the owner can allow a session on a project, each by itself. */
enum Permission {
    READ, ISSUE_CREATE, ISSUE_UPDATE, SPEC_CREATE, SPEC_UPDATE, TASK_CREATE, TASK_UPDATE, CRITERION_CREATE, CRITERION_UPDATE,
    DELIVERABLE_CREATE, DELIVERABLE_UPDATE, VERIFICATION_RECORD, MILESTONE_CREATE, MILESTONE_UPDATE, ADR_CREATE, ADR_UPDATE, VERIFY,
    TEST_SYNC, TEST_UPLOAD, TEST_SCOPE, TEST_REVIEW, RULE_PROPOSE, RULE_PUBLISH;

    static final List<String> ALL = Stream.of(values()).map(Permission::token).toList();

    /** The name that the forms and the tools know it by. */
    String token() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Every permission but this one. */
    List<String> others() {
        return ALL.stream().filter(token -> !token.equals(token())).toList();
    }
}
