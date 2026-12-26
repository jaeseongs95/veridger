// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.BreakTree;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.ContinueTree;
import com.sun.source.tree.DefaultCaseLabelTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.EnhancedForLoopTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.LabeledStatementTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.SwitchTree;
import com.sun.source.tree.SynchronizedTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TryTree;
import com.sun.source.tree.TypeCastTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.tree.YieldTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreeScanner;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Follows a caught failure along every way through its {@code catch} and through what runs after it, in the order in which the
 * statements run. Such a way ends well when it throws a failure that holds the caught one: the caught one itself, one that was made
 * the same by an assignment, or one that got it by {@code addSuppressed}. A way that ends otherwise, that gives the name of the
 * failure another value first or that leaves the scope of the name loses it.
 *
 * <p>The names decide, for the tree of the parser knows no types. What cannot be told from them, such as the outcome of a condition,
 * goes both ways. A call that fails by itself is not followed, except into the {@code catch} blocks that stand around it.
 */
@RequiredArgsConstructor
final class FailureFlow {

    private static final String RETURN = "return";
    private static final String BREAK = "break ";
    private static final String CONTINUE = "continue ";

    /** Whether a failure that is made with the caught one holds it too. */
    private final boolean causeHolds;

    /** What runs from a place on: whether every way from there throws the failure, which the variables of these names hold. */
    @FunctionalInterface
    private interface Rest {
        boolean keeps(Set<String> holders);
    }

    /**
     * Where a statement can go.
     *
     * @param next   what runs after it
     * @param thrown what takes the failure that it throws
     * @param jumps  what runs after a {@code return}, and after a {@code break} or a {@code continue}, each with its label
     */
    private record Exits(Rest next, Rest thrown, Map<String, Rest> jumps) {

        Exits withNext(Rest other) {
            return new Exits(other, thrown, jumps);
        }

        Exits withJump(String jump, Rest target) {
            Map<String, Rest> more = new HashMap<>(jumps);
            more.put(jump, target);
            return new Exits(next, thrown, more);
        }

        boolean jump(String jump, Set<String> holders) {
            Rest target = jumps.get(jump);
            return target != null && target.keeps(holders);
        }
    }

    /** Whether every way through the {@code catch} at the path passes its failure on. */
    static boolean keeps(TreePath path, boolean causeHolds) {
        CatchTree caught = (CatchTree) path.getLeaf();
        FailureFlow flow = new FailureFlow(causeHolds);
        return flow.run(caught.getBlock(), Set.of(nameOf(caught)), flow.exitsOf(new TreePath(path, caught.getBlock())));
    }

    private static String nameOf(CatchTree caught) {
        return caught.getParameter().getName().toString();
    }

    /** Where the statement at the path goes in the method, the lambda or the class body around it. */
    private Exits exitsOf(TreePath path) {
        TreePath around = path.getParentPath();
        return switch (around.getLeaf()) {
            case MethodTree _, LambdaExpressionTree _, ClassTree _ ->
                    new Exits(_ -> false, _ -> true, Map.of(RETURN, _ -> false));
            // what a block of this statement throws is judged at the catch that takes it, which is a catch like this one
            case TryTree guarded -> throughFinally(guarded, path.getLeaf(), exitsOf(around));
            default -> inside(around.getLeaf(), path.getLeaf(), exitsOf(around));
        };
    }

    /** Where a part of a statement goes, when the statement itself goes to {@code out}. */
    private Exits inside(Tree statement, Tree part, Exits out) {
        return switch (statement) {
            case BlockTree block -> out.withNext(after(part, block.getStatements(), out));
            case CaseTree one when one.getStatements() != null -> out.withNext(after(part, one.getStatements(), out));
            case CatchTree caught -> out.withNext(holders -> out.next().keeps(without(holders, nameOf(caught))));
            case SwitchTree choice -> {
                Exits leaving = out.withJump(BREAK, out.next());
                CaseTree one = (CaseTree) part;
                yield one.getStatements() == null ? leaving : leaving.withNext(followingCase(choice, one, leaving));
            }
            case LabeledStatementTree labeled -> out.withJump(BREAK + labeled.getLabel(), out.next());
            case WhileLoopTree loop -> body(loop.getStatement(), List.of(loop.getCondition()), out);
            case DoWhileLoopTree loop -> body(loop.getStatement(), List.of(loop.getCondition()), out);
            case ForLoopTree loop -> body(loop.getStatement(),
                    loop.getCondition() == null ? List.of() : List.of(loop.getCondition()), out);
            case EnhancedForLoopTree loop -> body(loop.getStatement(), List.of(loop.getExpression()), out);
            case IfTree _, SynchronizedTree _, CaseTree _ -> out;
            // an expression that holds statements, such as a switch with a value
            default -> out.withNext(_ -> false);
        };
    }

    /** What runs after one of the statements of a block, which end the scope of the names that they declare. */
    private Rest after(Tree part, List<? extends StatementTree> statements, Exits out) {
        List<String> declared = statements.stream().filter(VariableTree.class::isInstance)
                .map(variable -> ((VariableTree) variable).getName().toString()).toList();
        Rest rest = holders -> out.next().keeps(without(holders, declared.toArray(String[]::new)));
        for (StatementTree statement : statements.reversed()) {
            if (statement == part) {
                return rest;
            }
            rest = before(statement, out.withNext(rest));
        }
        return rest;
    }

    /** The statement and what runs after it. The ways that meet in front of it with the same holders are followed once. */
    private Rest before(StatementTree statement, Exits out) {
        Map<Set<String>, Boolean> known = new HashMap<>();
        return holders -> {
            Boolean answer = known.get(holders);
            if (answer == null) {
                answer = run(statement, holders, out);
                known.put(holders, answer);
            }
            return answer;
        };
    }

    /** Where the body of a loop goes: to its next round, and out of it unless its condition is always true. */
    private Exits body(StatementTree body, List<? extends ExpressionTree> condition, Exits out) {
        boolean ends = condition.stream().anyMatch(expression -> !isLiteral(expression, Boolean.TRUE));
        Set<Set<String>> begun = new HashSet<>();
        Rest round = new Rest() {
            @Override
            public boolean keeps(Set<String> holders) {
                Set<String> then = withoutAssigned(holders, condition);
                if (then.isEmpty()) {
                    return false;
                }
                // a round that begins as an earlier one did adds no other way
                return !begun.add(then)
                        || (!ends || out.next().keeps(then)) && run(body, then, looping(out, this));
            }
        };
        return looping(out, round);
    }

    private static Exits looping(Exits out, Rest round) {
        return out.withNext(round).withJump(BREAK, out.next()).withJump(CONTINUE, round);
    }

    /** The statements of the case behind {@code one}, into which it falls through. */
    private Rest followingCase(SwitchTree choice, CaseTree one, Exits leaving) {
        int behind = choice.getCases().indexOf(one) + 1;
        if (behind == choice.getCases().size()) {
            return leaving.next();
        }
        CaseTree following = choice.getCases().get(behind);
        return holders -> runCase(choice, following, holders, leaving);
    }

    /** Where the block or a {@code catch} of a {@code try} goes: through its {@code finally}, whichever way it takes. */
    private Exits throughFinally(TryTree guarded, Tree part, Exits out) {
        BlockTree last = guarded.getFinallyBlock();
        if (last == null || part == last) {
            return out;
        }
        Map<String, Rest> jumps = new HashMap<>();
        out.jumps().forEach((jump, target) -> jumps.put(jump, before(last, out.withNext(target))));
        return new Exits(before(last, out), before(last, out.withNext(out.thrown())), jumps);
    }

    private boolean run(@Nullable StatementTree statement, Set<String> holders, Exits out) {
        if (holders.isEmpty()) {
            return false;
        }
        return switch (statement) {
            case null -> out.next().keeps(holders);
            case ThrowTree thrown -> holds(thrown.getExpression(), holders) && out.thrown().keeps(holders);
            case ReturnTree _ -> out.jump(RETURN, holders);
            case YieldTree _ -> false;
            case BreakTree leaves -> out.jump(BREAK + (leaves.getLabel() == null ? "" : leaves.getLabel()), holders);
            case ContinueTree goes -> out.jump(CONTINUE + (goes.getLabel() == null ? "" : goes.getLabel()), holders);
            case ExpressionStatementTree does -> out.next().keeps(afterwards(does.getExpression(), holders));
            case VariableTree declared -> out.next().keeps(given(declared.getName().toString(), declared.getInitializer(), holders));
            case BlockTree block -> after(null, block.getStatements(), out).keeps(holders);
            case IfTree branches -> runIf(branches, withoutAssigned(holders, List.of(branches.getCondition())), out);
            case SynchronizedTree locked -> run(locked.getBlock(), holders, out);
            case LabeledStatementTree labeled -> run(labeled.getStatement(), holders, inside(labeled, labeled.getStatement(), out));
            case DoWhileLoopTree loop -> run(loop.getStatement(), holders, inside(loop, loop.getStatement(), out));
            case WhileLoopTree loop -> inside(loop, loop.getStatement(), out).next().keeps(holders);
            case ForLoopTree loop -> inside(loop, loop.getStatement(), out).next().keeps(holders);
            case EnhancedForLoopTree loop -> inside(loop, loop.getStatement(), out).next().keeps(holders);
            case SwitchTree choice -> runSwitch(choice, holders, out);
            case TryTree guarded -> runTry(guarded, holders, out);
            default -> out.next().keeps(holders);
        };
    }

    /** Both branches, unless the condition asks whether a holder is null: it is not. */
    private boolean runIf(IfTree branches, Set<String> holders, Exits out) {
        if (unwrapped(branches.getCondition()) instanceof BinaryTree asked
                && (asked.getKind() == Tree.Kind.EQUAL_TO || asked.getKind() == Tree.Kind.NOT_EQUAL_TO)
                && (isLiteral(asked.getRightOperand(), null) && holders.contains(asked.getLeftOperand().toString())
                || isLiteral(asked.getLeftOperand(), null) && holders.contains(asked.getRightOperand().toString()))) {
            return run(asked.getKind() == Tree.Kind.NOT_EQUAL_TO ? branches.getThenStatement() : branches.getElseStatement(), holders,
                    out);
        }
        return run(branches.getThenStatement(), holders, out) && run(branches.getElseStatement(), holders, out);
    }

    private boolean runSwitch(SwitchTree choice, Set<String> holders, Exits out) {
        boolean always = choice.getCases().stream()
                .anyMatch(one -> one.getLabels().stream().anyMatch(DefaultCaseLabelTree.class::isInstance));
        return (always || out.next().keeps(holders))
                && choice.getCases().stream().allMatch(one -> runCase(choice, one, holders, inside(choice, one, out)));
    }

    private boolean runCase(SwitchTree choice, CaseTree one, Set<String> holders, Exits leaving) {
        if (one.getStatements() != null) {
            return after(null, one.getStatements(), leaving.withNext(followingCase(choice, one, leaving))).keeps(holders);
        }
        return switch (one.getBody()) {
            case StatementTree statement -> run(statement, holders, leaving);
            case ExpressionTree expression -> leaving.next().keeps(afterwards(expression, holders));
            default -> false;
        };
    }

    /**
     * The block, and each {@code catch} in place of its end: any of them may take what the block throws, and also the failure of a
     * call in the block, before which the block may have given a holder another value.
     */
    private boolean runTry(TryTree guarded, Set<String> holders, Exits out) {
        Exits leaving = throughFinally(guarded, guarded.getBlock(), out);
        Rest caught = thrown -> guarded.getCatches().stream().allMatch(inner ->
                run(inner.getBlock(), with(thrown, nameOf(inner)), inside(inner, inner.getBlock(), leaving)));
        Exits ofBlock = guarded.getCatches().isEmpty() ? leaving : new Exits(leaving.next(),
                thrown -> leaving.thrown().keeps(thrown) && caught.keeps(thrown), leaving.jumps());
        Set<String> untouched = withoutAssigned(holders, List.of(guarded.getBlock()));
        return run(guarded.getBlock(), holders, ofBlock) && guarded.getCatches().stream().allMatch(inner ->
                run(inner.getBlock(), untouched, inside(inner, inner.getBlock(), leaving)));
    }

    /** The holders after an expression that stands alone. */
    private Set<String> afterwards(ExpressionTree expression, Set<String> holders) {
        return switch (expression) {
            case AssignmentTree kept -> given(kept.getVariable().toString(), kept.getExpression(), holders);
            case MethodInvocationTree call when call.getMethodSelect() instanceof MemberSelectTree method
                    && method.getIdentifier().contentEquals("addSuppressed") && call.getArguments().size() == 1
                    && isVariable(method.getExpression()) && holds(call.getArguments().getFirst(), holders) ->
                    with(holders, method.getExpression().toString());
            default -> withoutAssigned(holders, List.of(expression));
        };
    }

    /** The holders after a variable got a value. */
    private Set<String> given(String variable, @Nullable ExpressionTree value, Set<String> holders) {
        if (value == null) {
            return without(holders, variable);
        }
        Set<String> then = withoutAssigned(holders, List.of(value));
        return holds(value, then) ? with(then, variable) : without(then, variable);
    }

    /** Whether the failure that the expression gives holds the caught one; the cause is the last argument, as in Java's own. */
    private boolean holds(ExpressionTree expression, Set<String> holders) {
        ExpressionTree failure = unwrapped(expression);
        List<? extends ExpressionTree> madeWith = switch (failure) {
            case NewClassTree made -> made.getArguments();
            case MethodInvocationTree call -> call.getArguments();
            default -> List.of();
        };
        return isVariable(failure) && holders.contains(failure.toString())
                || causeHolds && !madeWith.isEmpty() && holds(madeWith.getLast(), holders);
    }

    private static boolean isVariable(ExpressionTree expression) {
        return expression instanceof IdentifierTree || expression instanceof MemberSelectTree;
    }

    private static boolean isLiteral(ExpressionTree expression, @Nullable Object value) {
        return unwrapped(expression) instanceof LiteralTree literal && Objects.equals(literal.getValue(), value);
    }

    private static ExpressionTree unwrapped(ExpressionTree expression) {
        return switch (expression) {
            case ParenthesizedTree inner -> unwrapped(inner.getExpression());
            case TypeCastTree cast -> unwrapped(cast.getExpression());
            default -> expression;
        };
    }

    private static Set<String> with(Set<String> names, String name) {
        Set<String> more = new HashSet<>(names);
        more.add(name);
        return more;
    }

    private static Set<String> without(Set<String> names, String... gone) {
        Set<String> fewer = new HashSet<>(names);
        Stream.of(gone).forEach(fewer::remove);
        return fewer;
    }

    /** The names without those that the code assigns. */
    private static Set<String> withoutAssigned(Set<String> names, List<? extends Tree> code) {
        Set<String> fewer = new HashSet<>(names);
        new TreeScanner<@Nullable Void, @Nullable Void>() {
            @Override
            public @Nullable Void visitAssignment(AssignmentTree node, @Nullable Void unused) {
                fewer.remove(node.getVariable().toString());
                return super.visitAssignment(node, unused);
            }
        }.scan(code, null);
        return fewer;
    }
}
