// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Arrays;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.Token;

/**
 * The states of the kinds of record that have them. They are fixed enumerations of the product, not common codes: nothing
 * stores them in the code tables and nobody edits them. Every list here is made from the enumeration itself.
 */
public enum StateGroup implements Token {
    ISSUE_STATUS,
    SPEC_STATUS,
    TASK_STATE,
    ADR_STATUS,
    MILESTONE_STATUS,
    TEST_CASE_STATE;

    /**
     * One state. {@code closed} tells that the record takes no further work; {@code next} are the states its transition
     * rule allows from here, or null where the domain has no such rule.
     */
    public record State(String code, boolean closed, @Nullable List<String> next) {
    }

    @Override
    public String token() {
        return name();
    }

    /** The states of this group, in the order of their constants. */
    public List<State> states() {
        return switch (this) {
            case ISSUE_STATUS -> states(IssueStatus.values(), IssueStatus.CLOSED::contains, IssueStatus::allows);
            case SPEC_STATUS -> states(SpecStatus.values(), SpecStatus.CLOSED::contains, SpecStatus::allows);
            case TASK_STATE -> states(TaskState.values(), TaskState.CLOSED::contains, TaskState::allows);
            case ADR_STATUS -> states(AdrStatus.values(), status -> status.next().isEmpty(), AdrStatus::allows);
            case MILESTONE_STATUS -> states(MilestoneStatus.values(), status -> !status.acceptsWork(), null);
            case TEST_CASE_STATE -> states(TestCaseState.values(), state -> state == TestCaseState.RETIRED, null);
        };
    }

    private static <E extends Enum<E>> List<State> states(E[] values, Predicate<E> closed,
            @Nullable BiPredicate<E, E> allows) {
        return Arrays.stream(values).map(from -> new State(from.name(), closed.test(from), allows == null ? null
                : Arrays.stream(values).filter(to -> allows.test(from, to)).map(Enum::name).toList())).toList();
    }
}
