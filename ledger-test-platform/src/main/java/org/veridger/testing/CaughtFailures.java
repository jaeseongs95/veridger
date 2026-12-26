// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import com.sun.source.tree.AnnotatedTypeTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.BreakTree;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.ContinueTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.EmptyStatementTree;
import com.sun.source.tree.EnhancedForLoopTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.LabeledStatementTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.SwitchTree;
import com.sun.source.tree.SynchronizedTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TryTree;
import com.sun.source.tree.UnionTypeTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.tree.YieldTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.TreeScanner;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The {@code catch} blocks of a file, each with the types that it catches and what becomes of the failure.
 *
 * <p>A block passes a failure on when every way through it does: it throws what it caught again, or keeps it in a failure that the
 * same method throws afterwards. A condition with one branch that does neither, a {@code return} before it, or an
 * {@code addSuppressed} to a failure that goes nowhere hides it.
 */
@RequiredArgsConstructor
final class CaughtFailures extends TreePathScanner<@Nullable Void, @Nullable Void> {

    /**
     * One {@code catch}.
     *
     * @param types    the simple names of the types that it catches
     * @param empty    whether its block does nothing
     * @param passedOn whether every way through the block passes the failure on as it is
     * @param told     whether every way does that or throws another failure that is made with this one (its cause)
     */
    record Caught(List<String> types, boolean empty, boolean passedOn, boolean told) {
    }

    /** What a statement does with the failure on every way through it. */
    private enum Way {
        /** It is thrown again, or a failure that goes on holds it. */
        KEPT,
        /** The next statement still has to keep it. */
        OPEN,
        /** At least one way leaves the block without it. */
        LOST
    }

    private final JavaTrees.Source source;
    private final List<Caught> found = new ArrayList<>();

    static List<Caught> in(JavaTrees.Source source) {
        CaughtFailures scanner = new CaughtFailures(source);
        scanner.scan(source.tree(), null);
        return scanner.found;
    }

    @Override
    public @Nullable Void visitCatch(CatchTree caught, @Nullable Void unused) {
        BlockTree block = caught.getBlock();
        boolean empty = block.getStatements().stream().allMatch(EmptyStatementTree.class::isInstance);
        String name = caught.getParameter().getName().toString();
        Tree type = caught.getParameter().getType();
        List<? extends Tree> types = type instanceof UnionTypeTree union ? union.getTypeAlternatives() : List.of(type);
        Tree executable = executableAround();
        found.add(new Caught(types.stream().map(CaughtFailures::simpleName).toList(), empty,
                new Ways(name, executable, false).of(block) == Way.KEPT, new Ways(name, executable, true).of(block) == Way.KEPT));
        return super.visitCatch(caught, unused);
    }

    /** The name of a type without its package and its annotations. */
    private static String simpleName(Tree type) {
        return switch (type) {
            case AnnotatedTypeTree annotated -> simpleName(annotated.getUnderlyingType());
            case MemberSelectTree qualified -> qualified.getIdentifier().toString();
            default -> type.toString();
        };
    }

    /** The method, lambda or class body that the visited place runs in. */
    private Tree executableAround() {
        TreePath around = getCurrentPath();
        while (!(around.getLeaf() instanceof MethodTree || around.getLeaf() instanceof LambdaExpressionTree
                || around.getLeaf() instanceof ClassTree)) {
            around = around.getParentPath();
        }
        return around.getLeaf();
    }

    /** The ways through the block of one {@code catch}. */
    @RequiredArgsConstructor
    private final class Ways {

        private final String caught;
        private final Tree executable;
        /** Whether another failure that is made with the caught one keeps it. */
        private final boolean causeKeeps;

        private Way of(@Nullable StatementTree statement) {
            return switch (statement) {
                case null -> Way.OPEN;
                case ThrowTree thrown -> throwsIt(thrown.getExpression()) ? Way.KEPT : Way.LOST;
                case ExpressionStatementTree expression -> keeps(expression.getExpression()) ? Way.KEPT : Way.OPEN;
                case BlockTree block -> inOrder(block.getStatements());
                case IfTree branches -> either(Stream.of(of(branches.getThenStatement()), of(branches.getElseStatement())));
                case SynchronizedTree locked -> of(locked.getBlock());
                case LabeledStatementTree labeled -> of(labeled.getStatement());
                case TryTree guarded -> ofTry(guarded);
                case ReturnTree _, BreakTree _, ContinueTree _, YieldTree _ -> Way.LOST;
                case ForLoopTree _, EnhancedForLoopTree _, WhileLoopTree _, DoWhileLoopTree _, SwitchTree _ ->
                        leaves(statement) ? Way.LOST : Way.OPEN;
                default -> Way.OPEN;
            };
        }

        private Way inOrder(List<? extends StatementTree> statements) {
            return statements.stream().map(this::of).filter(way -> way != Way.OPEN).findFirst().orElse(Way.OPEN);
        }

        private static Way either(Stream<Way> branches) {
            List<Way> ways = branches.distinct().toList();
            return ways.contains(Way.LOST) ? Way.LOST : ways.contains(Way.OPEN) ? Way.OPEN : Way.KEPT;
        }

        /** The block that runs last decides, and else the body or the {@code catch} that took over from it. */
        private Way ofTry(TryTree guarded) {
            Way last = of(guarded.getFinallyBlock());
            return last != Way.OPEN ? last : either(Stream.concat(Stream.of(of(guarded.getBlock())),
                    guarded.getCatches().stream().map(inner -> of(inner.getBlock()))));
        }

        /** Whether a loop or a switch, which may run no part of itself, has a way in it that leaves more than itself. */
        private static boolean leaves(StatementTree statement) {
            boolean[] leaves = {false};
            new TreeScanner<@Nullable Void, @Nullable Void>() {
                @Override
                public @Nullable Void visitReturn(ReturnTree node, @Nullable Void unused) {
                    leaves[0] = true;
                    return null;
                }

                @Override
                public @Nullable Void visitThrow(ThrowTree node, @Nullable Void unused) {
                    leaves[0] = true;
                    return null;
                }

                @Override
                public @Nullable Void visitBreak(BreakTree node, @Nullable Void unused) {
                    leaves[0] |= node.getLabel() != null;
                    return null;
                }

                @Override
                public @Nullable Void visitContinue(ContinueTree node, @Nullable Void unused) {
                    leaves[0] |= node.getLabel() != null || statement instanceof SwitchTree;
                    return null;
                }

                @Override
                public @Nullable Void visitLambdaExpression(LambdaExpressionTree node, @Nullable Void unused) {
                    return null;
                }

                @Override
                public @Nullable Void visitClass(ClassTree node, @Nullable Void unused) {
                    return null;
                }
            }.scan(statement, null);
            return leaves[0];
        }

        /** {@code failure.addSuppressed(caught)} or {@code failure = caught}, when {@code failure} goes on. */
        private boolean keeps(ExpressionTree expression) {
            return switch (expression) {
                case MethodInvocationTree call when call.getMethodSelect() instanceof MemberSelectTree method
                        && method.getIdentifier().contentEquals("addSuppressed") && isCaught(call.getArguments().getFirst()) ->
                        goesOn(method.getExpression(), expression);
                case AssignmentTree kept when isCaught(kept.getExpression()) -> goesOn(kept.getVariable(), expression);
                default -> false;
            };
        }

        private boolean throwsIt(ExpressionTree thrown) {
            List<? extends ExpressionTree> madeWith = switch (thrown) {
                case NewClassTree made -> made.getArguments();
                case MethodInvocationTree call -> call.getArguments();
                default -> List.of();
            };
            return isCaught(thrown) || causeKeeps && madeWith.stream().anyMatch(this::isCaught);
        }

        private boolean isCaught(ExpressionTree expression) {
            return expression instanceof IdentifierTree name && name.getName().contentEquals(caught);
        }

        /** Whether the method throws the failure of this name after the place. */
        private boolean goesOn(ExpressionTree failure, Tree place) {
            long after = source.positions().getEndPosition(source.tree(), place);
            boolean[] goesOn = {false};
            new TreeScanner<@Nullable Void, @Nullable Void>() {
                @Override
                public @Nullable Void visitThrow(ThrowTree node, @Nullable Void unused) {
                    goesOn[0] |= Objects.equals(node.getExpression().toString(), failure.toString())
                            && source.positions().getStartPosition(source.tree(), node) > after;
                    return super.visitThrow(node, unused);
                }
            }.scan(executable, null);
            return goesOn[0];
        }
    }
}
