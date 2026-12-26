// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import com.sun.source.tree.AnnotatedTypeTree;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.EmptyStatementTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.UnionTypeTree;
import com.sun.source.util.TreePathScanner;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/** The {@code catch} blocks of a file, each with the types that it catches and what becomes of the failure ({@link FailureFlow}). */
@RequiredArgsConstructor
final class CaughtFailures extends TreePathScanner<@Nullable Void, @Nullable Void> {

    /**
     * One {@code catch}.
     *
     * @param line     its line in the file
     * @param types    the simple names of the types that it catches
     * @param empty    whether its block does nothing
     * @param passedOn whether every way through the block ends by throwing the failure, itself or suppressed in another one
     * @param told     whether every way does that or throws another failure that is made with this one (its cause)
     */
    record Caught(long line, List<String> types, boolean empty, boolean passedOn, boolean told) {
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
        boolean empty = caught.getBlock().getStatements().stream().allMatch(EmptyStatementTree.class::isInstance);
        Tree type = caught.getParameter().getType();
        List<? extends Tree> types = type instanceof UnionTypeTree union ? union.getTypeAlternatives() : List.of(type);
        found.add(new Caught(source.line(caught), types.stream().map(CaughtFailures::simpleName).toList(), empty,
                FailureFlow.keeps(getCurrentPath(), false), FailureFlow.keeps(getCurrentPath(), true)));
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
}
