// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestWaiverState;

/**
 * The states and kinds that the shared SQL fragments compare, as named parameters: a fragment names the parameter of a
 * constant with {@link #of}, and every statement that holds such a fragment binds them all with {@link #bind}. The SQL text
 * never holds the stored name of a constant, so a constant that is removed fails to compile instead of leaving a
 * condition that selects nothing.
 */
final class StateParameters {

    private static final List<Class<? extends Enum<?>>> TYPES = List.of(IssueStatus.class, SpecStatus.class,
            TaskState.class, CriterionState.class, MilestoneStatus.class, TestCaseState.class, TestWaiverState.class,
            TestOutcome.class, DeliverableTarget.class, HistoryEntity.class);

    /** The stored name of every constant of {@link #TYPES}, by the name of its parameter. */
    private static final Map<String, String> VALUES = values();

    private StateParameters() {
    }

    private static Map<String, String> values() {
        Map<String, String> values = new LinkedHashMap<>();
        for (Class<? extends Enum<?>> type : TYPES) {
            for (Enum<?> constant : type.getEnumConstants()) {
                values.put(name(constant), constant.name());
            }
        }
        return Map.copyOf(values);
    }

    private static String name(Enum<?> constant) {
        return "state_" + constant.getDeclaringClass().getSimpleName() + "_" + constant.name();
    }

    /**
     * The parameters of {@code constants}, separated by commas, for a comparison or an {@code IN} list.
     *
     * @throws IllegalArgumentException when a constant is not of a type this class binds (a programming error)
     */
    static String of(Enum<?>... constants) {
        return Arrays.stream(constants).map(constant -> {
            String name = name(constant);
            if (!VALUES.containsKey(name)) {
                throw new IllegalArgumentException("not a bound state: " + constant.getDeclaringClass().getName());
            }
            return ":" + name;
        }).collect(Collectors.joining(", "));
    }

    /** {@code spec} with the parameter of every state bound; a statement that names none of them is not changed by them. */
    static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec spec) {
        return spec.params(VALUES);
    }
}
