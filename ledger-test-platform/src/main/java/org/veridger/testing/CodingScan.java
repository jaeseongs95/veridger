// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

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
 * Source scan for the catch and string rules of the development principles (3.3, 3.4). The catch rule reads the tree of the
 * parser. The string rule reads the text: comments are dropped and the content of every string literal is blanked ({@code ""})
 * before its patterns run, so a pattern never matches the text of a literal (this file included). One copy for every module; a
 * module names its own boundary files.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class CodingScan {

    /** Text block, string, char, block comment or line comment, in the order a Java lexer meets them. */
    public static final Pattern LEXEME = Pattern.compile(
            "\"\"\"(?s:.*?)\"\"\"|\"(?:[^\"\\\\\\n]++|\\\\.)*+\"|'(?:[^'\\\\\\n]++|\\\\.)*+'|/\\*(?s:.*?)\\*/|//[^\\n]*");
    private static final Set<String> BROAD = Set.of("Exception", "Throwable", "RuntimeException", "Error");
    private static final Pattern STRING_EQUALS_ARGUMENT = Pattern.compile(
            "[\\w)\\]](?<!\\bObjects)\\s*\\.\\s*equals(?:IgnoreCase)?\\s*\\(\\s*\"\"");
    private static final Pattern STRING_IDENTITY = Pattern.compile("[=!]=\\s*\"\"|\"\"\\s*[=!]=");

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
            for (Caught caught : CaughtFailures.in(source)) {
                if (caught.empty()) {
                    problems.add(file + ": empty catch block");
                }
                if (caught.passedOn()) {
                    continue;
                }
                for (String type : caught.types()) {
                    if (BROAD.contains(type) && !broadAllowedFiles.contains(file.getFileName().toString())) {
                        problems.add(file + ": catches " + type);
                    }
                    if ("SQLException".equals(type) && !sqlAllowed.test(file, caught)) {
                        problems.add(file + ": catches SQLException" + sqlAdvice);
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
        for (Path file : javaFiles(roots)) {
            String text = strip(file);
            report(problems, file, STRING_EQUALS_ARGUMENT.matcher(text), "variable.equals(literal): write \"literal\".equals(variable)");
            report(problems, file, STRING_IDENTITY.matcher(text), "string compared with == or !=");
        }
        return problems;
    }

    private static void report(List<String> problems, Path file, Matcher matcher, String what) {
        if (matcher.find()) {
            problems.add(file + ": " + what);
        }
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
