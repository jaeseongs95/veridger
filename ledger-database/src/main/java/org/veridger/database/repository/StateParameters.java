// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CheckOutcome;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.rule.VerificationVerdict;

/**
 * The states and kinds that the shared SQL fragments compare, as named parameters: a fragment names the parameter of a
 * constant with {@link #of} (its stored name), {@link #token} (the token of the kind of a milestone item) or {@link #flag} (a
 * project attribute). A repository whose statements hold such a fragment makes them all with the client of {@link #binding}, which
 * gives every statement every value, so no statement can name a parameter and leave out its value. The SQL text never holds the
 * stored name of a constant, so a constant that is removed fails to compile instead of leaving a condition that selects nothing.
 */
final class StateParameters {

    private static final List<Class<? extends Enum<?>>> TYPES = List.of(IssueStatus.class, SpecStatus.class,
            TaskState.class, CriterionState.class, MilestoneStatus.class, TestCaseState.class, TestWaiverState.class,
            TestOutcome.class, DeliverableTarget.class, HistoryEntity.class, HistoryOp.class, CheckOutcome.class,
            VerificationVerdict.class);

    /** The project attributes that the statements read as flags. */
    private static final List<String> FLAGS = List.of(ProjectAttrDef.TEST_CASES, ProjectAttrDef.TEST_GATE,
            ProjectAttrDef.TEST_CI_GATE);

    /** The parameter of the value that a project attribute read as a flag holds when it is on. */
    static final String ON = ":flag_value_on";

    /** Every value a fragment can name, by the name of its parameter. */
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
        for (HistoryEntity kind : HistoryEntity.values()) {
            values.put(tokenName(kind), kind.token());
        }
        FLAGS.forEach(attribute -> values.put(flagName(attribute), attribute));
        values.put(ON.substring(1), AttributeFormat.YES);
        return Map.copyOf(values);
    }

    private static String name(Enum<?> constant) {
        return "state_" + constant.getDeclaringClass().getSimpleName() + "_" + constant.name();
    }

    private static String tokenName(HistoryEntity kind) {
        return "token_" + kind.name();
    }

    private static String flagName(String attribute) {
        return "flag_" + attribute;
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

    /** The parameters of the tokens of {@code kinds}, which {@code milestone_item.item_kind} stores, separated by commas. */
    static String token(HistoryEntity... kinds) {
        return Arrays.stream(kinds).map(kind -> ":" + tokenName(kind)).collect(Collectors.joining(", "));
    }

    /**
     * The parameter of the name of the project attribute {@code attribute}, whose value is compared with {@link #ON}.
     *
     * @throws IllegalArgumentException when the attribute is none that this class binds (a programming error)
     */
    static String flag(String attribute) {
        if (!FLAGS.contains(attribute)) {
            throw new IllegalArgumentException("not a bound attribute: " + attribute);
        }
        return ":" + flagName(attribute);
    }

    /**
     * The client of a repository that uses the fragments: each statement it makes has the parameter of every state bound already.
     * A statement that names none of them is not changed by them; its own parameters are named ones.
     */
    static JdbcClient binding(JdbcClient jdbc) {
        return sql -> jdbc.sql(sql).params(VALUES);
    }
}
