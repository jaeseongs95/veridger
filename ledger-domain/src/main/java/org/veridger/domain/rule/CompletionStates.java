// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The names of the states that tell that the work of a record was reported as done, in one place for every reader of them. They are
 * apart from {@link LifecycleState}, whose initialization the state enums depend on.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class CompletionStates {

    /** The states that a completion moves a record to: an issue is resolved, a specification or a task completed. */
    public static final List<String> COMPLETIONS = List.of(IssueStatus.RESOLVED.name(), TaskState.COMPLETED.name());

    /** The states of a completion and of its verdict, which a record leaves when its work is taken up again. */
    public static final List<String> REPORTED =
            List.of(IssueStatus.RESOLVED.name(), TaskState.COMPLETED.name(), IssueStatus.VERIFIED.name());
}
