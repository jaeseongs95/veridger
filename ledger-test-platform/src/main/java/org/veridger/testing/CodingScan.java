// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreeScanner;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.testing.CaughtFailures.Caught;

/**
 * Source scan for the catch and string rules of the development principles (3.3, 3.4). Both read the tree of the parser, in which
 * the text of a literal and a comment are no code. One copy for every module; a module names its own boundary files.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class CodingScan {

    /** Text block, string, char, block comment or line comment, in the order a Java lexer meets them. */
    public static final Pattern LEXEME = Pattern.compile(
            "\"\"\"(?s:[^\"\\\\]++|\\\\.|\"(?!\"\"))*+\"\"\""
                    + "|\"(?:[^\"\\\\\\n]++|\\\\.)*+\"|'(?:[^'\\\\\\n]++|\\\\.)*+'|/\\*(?s:.*?)\\*/|//[^\\n]*");
    private static final Set<String> BROAD = Set.of("Exception", "Throwable", "RuntimeException", "Error");
    private static final Set<String> TEXT_COMPARISONS = Set.of("equals", "equalsIgnoreCase");

    /**
     * ARC-036: no empty catch, no catch of SQLException (outside a directory named {@code sqlAllowedDirectory}, the
     * driver boundary) and no catch of Exception, Throwable, RuntimeException or Error outside the named boundary files.
     * A block that throws what it caught again on every way through it, or keeps it in the failure that the method throws, hides
     * nothing: it may catch any of these ({@link CaughtFailures}).
     */
    public static List<String> catchProblems(Set<String> broadAllowedFiles, @Nullable String sqlAllowedDirectory, Path... roots) {
        return catchProblems(broadAllowedFiles, (file, _) -> inDirectory(file, sqlAllowedDirectory),
                " (catch the Spring DataAccessException hierarchy)", roots);
    }

    /**
     * ARC-036 for the code of tests, which prepares and reads a test database over JDBC itself. The same rule, but SQLException may
     * be caught anywhere to say in another failure what the statement was for: with the caught one as its cause nothing is hidden.
     */
    public static List<String> catchProblemsOfTests(Set<String> broadAllowedFiles, Path... roots) {
        return catchProblems(broadAllowedFiles, (_, caught) -> caught.told(), " and does not throw a failure with it on every way",
                roots);
    }

    private static List<String> catchProblems(Set<String> broadAllowedFiles, BiPredicate<Path, Caught> sqlAllowed, String sqlAdvice,
            Path... roots) {
        List<String> problems = new ArrayList<>();
        for (JavaTrees.Source source : JavaTrees.parse(javaFiles(roots))) {
            Path file = source.file();
            boolean broadAllowed = broadAllowedFiles.contains(file.getFileName().toString());
            for (Caught caught : CaughtFailures.in(source)) {
                String place = file + ":" + caught.line();
                if (caught.empty()) {
                    problems.add(place + ": empty catch block");
                }
                if (caught.passedOn()) {
                    continue;
                }
                for (String type : caught.types()) {
                    if (BROAD.contains(type) && !broadAllowed) {
                        problems.add(place + ": catches " + type);
                    }
                    if ("SQLException".equals(type) && !sqlAllowed.test(file, caught)) {
                        problems.add(place + ": catches SQLException" + sqlAdvice);
                    }
                }
            }
        }
        return problems;
    }

    /**
     * ARC-037: no {@code variable.equals("literal")}, which fails on null, and no {@code ==} against a string literal, which
     * compares the objects and not the text.
     */
    public static List<String> stringProblems(Path... roots) {
        List<String> problems = new ArrayList<>();
        for (JavaTrees.Source source : JavaTrees.parse(javaFiles(roots))) {
            new TreeScanner<@Nullable Void, @Nullable Void>() {
                @Override
                public @Nullable Void visitMethodInvocation(MethodInvocationTree call, @Nullable Void unused) {
                    if (call.getMethodSelect() instanceof MemberSelectTree method && call.getArguments().size() == 1
                            && TEXT_COMPARISONS.contains(method.getIdentifier().toString())
                            && isText(call.getArguments().getFirst()) && !isText(method.getExpression())) {
                        report(call, "variable.equals(literal): write \"literal\".equals(variable)");
                    }
                    return super.visitMethodInvocation(call, unused);
                }

                @Override
                public @Nullable Void visitBinary(BinaryTree compared, @Nullable Void unused) {
                    if ((compared.getKind() == Tree.Kind.EQUAL_TO || compared.getKind() == Tree.Kind.NOT_EQUAL_TO)
                            && (isText(compared.getLeftOperand()) || isText(compared.getRightOperand()))) {
                        report(compared, "string compared with == or !=");
                    }
                    return super.visitBinary(compared, unused);
                }

                private void report(Tree place, String what) {
                    problems.add(source.file() + ":" + source.line(place) + ": " + what);
                }
            }.scan(source.tree(), null);
        }
        return problems;
    }

    /** Whether the expression is a string literal, or a sum with one in it. */
    private static boolean isText(ExpressionTree expression) {
        return switch (expression) {
            case LiteralTree literal -> literal.getValue() instanceof String;
            case ParenthesizedTree inner -> isText(inner.getExpression());
            case BinaryTree sum when sum.getKind() == Tree.Kind.PLUS ->
                    isText(sum.getLeftOperand()) || isText(sum.getRightOperand());
            default -> false;
        };
    }

    private static boolean inDirectory(Path file, @Nullable String directory) {
        return directory != null && file.getParent() != null && file.getParent().endsWith(directory);
    }

    /** The text of a source with its comments dropped and the content of every string and character literal blanked. */
    public static String strip(Path file) {
        String source;
        try {
            source = Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Matcher matcher = LEXEME.matcher(source);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String lexeme = matcher.group();
            boolean comment = lexeme.startsWith("/*") || lexeme.startsWith("//");
            matcher.appendReplacement(out, comment ? " " : Matcher.quoteReplacement(lexeme.startsWith("'") ? "'c'" : "\"\""));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static List<Path> javaFiles(Path... roots) {
        List<Path> files = new ArrayList<>();
        for (Path root : roots) {
            try (Stream<Path> walk = Files.walk(root)) {
                walk.filter(Files::isRegularFile).filter(p -> p.getFileName().toString().endsWith(".java")).sorted()
                        .forEach(files::add);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return files;
    }
}
