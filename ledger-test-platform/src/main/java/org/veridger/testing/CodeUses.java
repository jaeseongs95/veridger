// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.PackageTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreeScanner;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * What the code of Java sources names, as the parser of the compiler reads it: a comment, the text of a literal and an import are
 * none, and a line break or a comment inside a name makes no difference. A rule is a pattern over whole names:
 * <ul>
 *   <li>a member, called, read or referred to: {@code Thread.sleep}, also for {@code Thread::sleep}; a call before it stands as
 *       {@code environment()} and any other expression as {@code ?};</li>
 *   <li>a method that is called without its class: {@code pause}, and with a static import {@code java.lang.Thread.sleep};</li>
 *   <li>an instance that is made: {@code new Thread}, also for {@code Thread::new};</li>
 *   <li>an annotation: {@code @Isolated}.</li>
 * </ul>
 */
@RequiredArgsConstructor
public final class CodeUses extends TreeScanner<@Nullable Void, @Nullable Void> {

    /** One name in the code of a file. */
    public record Use(long line, String name) {

        @Override
        public String toString() {
            return line + ": " + name;
        }
    }

    /** How many files one compiler parses: it takes a while to start, and it holds the trees of all its files at once. */
    private static final int PARSED_TOGETHER = 200;

    private final JavaTrees.Source source;
    private final Pattern wanted;
    /** The members that a static import names, by their simple name, and the classes of which one imports every member. */
    private final Map<String, String> importedMembers;
    private final List<String> importedClasses;
    private final List<Use> found = new ArrayList<>();

    /**
     * The names in each of the files that the pattern matches, for the files that have any, in the order of the files and their
     * lines.
     */
    public static Map<Path, List<Use>> in(List<Path> files, Pattern wanted) {
        Map<Path, List<Use>> uses = new LinkedHashMap<>();
        for (int from = 0; from < files.size(); from += PARSED_TOGETHER) {
            for (JavaTrees.Source source : JavaTrees.parse(files.subList(from, Math.min(from + PARSED_TOGETHER, files.size())))) {
                List<Use> found = in(source, wanted);
                if (!found.isEmpty()) {
                    uses.put(source.file(), found);
                }
            }
        }
        return uses;
    }

    private static List<Use> in(JavaTrees.Source source, Pattern wanted) {
        List<String> imported = source.tree().getImports().stream().filter(ImportTree::isStatic)
                .map(one -> one.getQualifiedIdentifier().toString()).toList();
        CodeUses scanner = new CodeUses(source, wanted, imported.stream().filter(name -> !name.endsWith(".*"))
                .collect(Collectors.toMap(name -> name.substring(name.lastIndexOf('.') + 1), Function.identity(), (one, _) -> one)),
                imported.stream().filter(name -> name.endsWith(".*")).map(name -> name.substring(0, name.length() - 1)).toList());
        scanner.scan(source.tree(), null);
        return scanner.found;
    }

    @Override
    public @Nullable Void visitImport(ImportTree node, @Nullable Void unused) {
        return null;
    }

    @Override
    public @Nullable Void visitPackage(PackageTree node, @Nullable Void unused) {
        return scan(node.getAnnotations(), null);
    }

    @Override
    public @Nullable Void visitMemberSelect(MemberSelectTree node, @Nullable Void unused) {
        add(node, names(node));
        return super.visitMemberSelect(node, unused);
    }

    @Override
    public @Nullable Void visitMemberReference(MemberReferenceTree node, @Nullable Void unused) {
        add(node, node.getMode() == MemberReferenceTree.ReferenceMode.NEW
                ? Stream.of("new " + typeName(node.getQualifierExpression()))
                : names(node.getQualifierExpression()).map(owner -> owner + "." + node.getName()));
        return super.visitMemberReference(node, unused);
    }

    @Override
    public @Nullable Void visitMethodInvocation(MethodInvocationTree node, @Nullable Void unused) {
        if (node.getMethodSelect() instanceof IdentifierTree method) {
            add(node, names(method));
        }
        return super.visitMethodInvocation(node, unused);
    }

    @Override
    public @Nullable Void visitNewClass(NewClassTree node, @Nullable Void unused) {
        add(node, Stream.of("new " + typeName(node.getIdentifier())));
        return super.visitNewClass(node, unused);
    }

    @Override
    public @Nullable Void visitAnnotation(AnnotationTree node, @Nullable Void unused) {
        add(node, Stream.of("@" + node.getAnnotationType()));
        return super.visitAnnotation(node, unused);
    }

    private void add(Tree place, Stream<String> names) {
        names.filter(name -> wanted.matcher(name).matches()).findFirst()
                .ifPresent(name -> found.add(new Use(source.line(place), name)));
    }

    /** The name of an expression; one that a static import may stand behind has a name for each class that it may be from. */
    private Stream<String> names(Tree expression) {
        return switch (expression) {
            case IdentifierTree identifier -> imported(identifier.getName().toString());
            case MemberSelectTree member -> names(member.getExpression()).map(owner -> owner + "." + member.getIdentifier());
            case MethodInvocationTree call -> names(call.getMethodSelect()).map(method -> method + "()");
            case ParenthesizedTree inner -> names(inner.getExpression());
            case ParameterizedTypeTree generic -> names(generic.getType());
            case ExpressionTree _ -> Stream.of("?");
            default -> Stream.of(expression.toString());
        };
    }

    private Stream<String> imported(String name) {
        String member = importedMembers.get(name);
        return member != null ? Stream.of(member) : Stream.concat(Stream.of(name), importedClasses.stream().map(type -> type + name));
    }

    private static String typeName(Tree type) {
        return type instanceof ParameterizedTypeTree generic ? generic.getType().toString() : type.toString();
    }
}
