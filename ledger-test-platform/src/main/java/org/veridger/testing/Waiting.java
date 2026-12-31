// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.EnhancedForLoopTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.util.TreeScanner;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;

/** The sleeps of one source file that repeat or can be repeated, for {@link PrincipleRules#handMadeWaits}. */
final class Waiting extends TreeScanner<@Nullable Void, @Nullable Void> {

    private static final String TIME_UNIT = "java.util.concurrent.TimeUnit.";

    private final JavaTrees.Source source;
    private final List<PrincipleRules.Finding> found;
    /** The names of the methods of this file that a loop calls, on this object or without a receiver. */
    private final Set<String> calledInALoop = new HashSet<>();
    /** The sleeps in straight code, each with the method that holds it: allowed unless a loop calls that method. */
    private final List<Sleep> single = new ArrayList<>();

    /** The names under which this file imports a constant of {@code TimeUnit} statically. */
    private final Set<String> timeUnits = new HashSet<>();

    private int loops;
    private int lambdas;
    private String method = "";

    private record Sleep(String method, Tree at) {
    }

    Waiting(JavaTrees.Source source, List<PrincipleRules.Finding> found) {
        this.source = source;
        this.found = found;
    }

    void check() {
        source.tree().getImports().stream().filter(ImportTree::isStatic)
                .map(statement -> statement.getQualifiedIdentifier().toString())
                .filter(name -> name.startsWith(TIME_UNIT))
                .map(name -> name.substring(TIME_UNIT.length()))
                .forEach(name -> Arrays.stream(TimeUnit.values()).map(TimeUnit::name)
                        .filter(unit -> "*".equals(name) || java.util.Objects.equals(unit, name)).forEach(timeUnits::add));
        scan(source.tree(), null);
        single.stream().filter(sleep -> calledInALoop.contains(sleep.method()))
                .forEach(sleep -> report(sleep.at(), "a sleep in a method that a loop calls"));
    }

    private void report(Tree at, String what) {
        String file = source.file().getFileName().toString();
        found.add(new PrincipleRules.Finding(file, source.file() + ":" + source.line(at) + ": " + what));
    }

    @Override
    public @Nullable Void visitMethod(MethodTree node, @Nullable Void unused) {
        String outer = method;
        int outerLoops = loops;
        int outerLambdas = lambdas;
        method = node.getName().toString();
        loops = 0;
        lambdas = 0;
        super.visitMethod(node, unused);
        method = outer;
        loops = outerLoops;
        lambdas = outerLambdas;
        return null;
    }

    @Override
    public @Nullable Void visitForLoop(ForLoopTree node, @Nullable Void unused) {
        loops++;
        super.visitForLoop(node, unused);
        loops--;
        return null;
    }

    @Override
    public @Nullable Void visitEnhancedForLoop(EnhancedForLoopTree node, @Nullable Void unused) {
        loops++;
        super.visitEnhancedForLoop(node, unused);
        loops--;
        return null;
    }

    @Override
    public @Nullable Void visitWhileLoop(WhileLoopTree node, @Nullable Void unused) {
        loops++;
        super.visitWhileLoop(node, unused);
        loops--;
        return null;
    }

    @Override
    public @Nullable Void visitDoWhileLoop(DoWhileLoopTree node, @Nullable Void unused) {
        loops++;
        super.visitDoWhileLoop(node, unused);
        loops--;
        return null;
    }

    @Override
    public @Nullable Void visitLambdaExpression(LambdaExpressionTree node, @Nullable Void unused) {
        lambdas++;
        super.visitLambdaExpression(node, unused);
        lambdas--;
        return null;
    }

    @Override
    public @Nullable Void visitMethodInvocation(MethodInvocationTree node, @Nullable Void unused) {
        ExpressionTree select = node.getMethodSelect();
        if (isSleep(select)) {
            if (loops > 0) {
                report(node, "a sleep in a loop");
            } else if (lambdas > 0) {
                report(node, "a sleep in a function that is handed on");
            } else {
                single.add(new Sleep(method, node));
            }
        } else if (loops > 0) {
            if (select instanceof IdentifierTree name) {
                calledInALoop.add(name.getName().toString());
            } else if (select instanceof MemberSelectTree member && "this".equals(member.getExpression().toString())) {
                calledInALoop.add(member.getIdentifier().toString());
            }
        }
        return super.visitMethodInvocation(node, unused);
    }

    @Override
    public @Nullable Void visitMemberReference(MemberReferenceTree node, @Nullable Void unused) {
        if ("sleep".equals(node.getName().toString()) && isThreadOrTimeUnit(node.getQualifierExpression())) {
            report(node, "a reference to a sleep that is handed on");
        }
        return super.visitMemberReference(node, unused);
    }

    private boolean isSleep(ExpressionTree select) {
        if (select instanceof MemberSelectTree member) {
            return "sleep".equals(member.getIdentifier().toString()) && isThreadOrTimeUnit(member.getExpression());
        }
        return select instanceof IdentifierTree name && "sleep".equals(name.getName().toString());
    }

    private boolean isThreadOrTimeUnit(ExpressionTree qualifier) {
        String text = qualifier.toString();
        return "Thread".equals(text) || "java.lang.Thread".equals(text) || text.contains("TimeUnit.")
                || timeUnits.contains(text);
    }
}
