// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.source.tree.CatchTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Every place that throws an error of the ledger gives its text at least the arguments that the text shows. A text with a
 * placeholder that got no argument reaches the reader as <code>{2}</code>. An argument that no text shows is allowed: it is in the
 * message of the exception, which the log holds.
 *
 * <p>The sources are parsed and not compiled, so the check reads what is written: the arguments listed in {@code List.of(..)} of an
 * exception or a {@code ValidationIssue}, and the ones after the reason of {@code ValidationException.invalid(..)}, without a cause
 * (the parameter of a {@code catch} around the call) or a list of allowed values written there. A place that passes a list made
 * elsewhere is not counted.
 */
@VeridgerKind("UNIT")
class ErrorTextArgumentsTest {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\d+)");
    /** The enums whose constants have a text under {@code error.<NAME>}. */
    private static final Set<String> CODES = Set.of("TrustCode", "LookupCode", "ValidationCode", "ConflictCode",
            "TransitionCode", "AdminCode", "InfrastructureCode");
    /** Its second argument is the sentence of the issue behind it, which the renderer of the text adds. */
    private static final String VALIDATION_FAILED = "VALIDATION_FAILED";
    /** The enum whose constants have a text under {@code reason.<NAME>}. */
    private static final Set<String> REASON = Set.of("ValidationReason");
    private static final Set<String> LIST_FACTORIES = Set.of("of", "toList", "copyOf");

    private static final ResourceBundle ERRORS = bundle("messages/ledger-errors", Locale.ROOT);
    private static final ResourceBundle REASONS = bundle("messages/ledger-reasons", Locale.ROOT);

    private static ResourceBundle bundle(String name, Locale locale) {
        return ResourceBundle.getBundle(name, locale, ResourceBundle.Control.getNoFallbackControl(
                ResourceBundle.Control.FORMAT_PROPERTIES));
    }

    /** How many arguments a text shows: one more than its highest placeholder. */
    private static int shown(String text) {
        int count = 0;
        Matcher placeholder = PLACEHOLDER.matcher(text);
        while (placeholder.find()) {
            count = Math.max(count, Integer.parseInt(placeholder.group(1)) + 1);
        }
        return count;
    }

    /** What a scan found: how many places it counted, and those that give their text too few arguments. */
    private record Found(int places, List<String> tooFew) {
    }

    private static Found scan(List<? extends JavaFileObject> sources) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        JavacTask task = (JavacTask) compiler.getTask(null, null, null, List.of(), null, sources);
        Trees trees = Trees.instance(task);
        List<String> tooFew = new ArrayList<>();
        int places = 0;
        for (CompilationUnitTree unit : task.parse()) {
            Counter counter = new Counter(trees, unit, tooFew);
            counter.scan(unit, null);
            places += counter.places;
        }
        return new Found(places, tooFew);
    }

    private static final class Counter extends TreePathScanner<@Nullable Void, @Nullable Void> {

        private final Trees trees;
        private final CompilationUnitTree unit;
        private final List<String> tooFew;
        private int places;

        Counter(Trees trees, CompilationUnitTree unit, List<String> tooFew) {
            this.trees = trees;
            this.unit = unit;
            this.tooFew = tooFew;
        }

        @Override
        public @Nullable Void visitNewClass(NewClassTree made, @Nullable Void unused) {
            List<? extends ExpressionTree> arguments = made.getArguments();
            String type = lastName(made.getIdentifier());
            if ("ValidationIssue".equals(type) && arguments.size() >= 3) {
                constantOf(arguments.get(1), REASON).ifPresent(reason ->
                        countList(made, reason, shown(REASONS.getString("reason." + reason)), arguments.get(2)));
            } else if (arguments.size() >= 2) {
                constantOf(arguments.get(0), CODES).filter(code -> !VALIDATION_FAILED.equals(code)).ifPresent(code ->
                        countList(made, code, shown(ERRORS.getString("error." + code)), arguments.get(1)));
            }
            return super.visitNewClass(made, unused);
        }

        @Override
        public @Nullable Void visitMethodInvocation(MethodInvocationTree call, @Nullable Void unused) {
            List<? extends ExpressionTree> arguments = call.getArguments();
            if ("invalid".equals(lastName(call.getMethodSelect())) && arguments.size() >= 2) {
                constantOf(arguments.get(1), REASON).ifPresent(reason -> {
                    boolean noText = arguments.size() > 2 && (isCaught(arguments.get(2)) || isList(arguments.get(2)));
                    count(call, reason, shown(REASONS.getString("reason." + reason)), arguments.size() - (noText ? 3 : 2));
                });
            }
            return super.visitMethodInvocation(call, unused);
        }

        private void countList(Tree place, String constant, int shown, ExpressionTree list) {
            if (list instanceof MethodInvocationTree call && call.getMethodSelect().toString().endsWith("List.of")) {
                count(place, constant, shown, call.getArguments().size());
            }
        }

        private void count(Tree place, String constant, int shown, int given) {
            places++;
            if (given < shown) {
                long line = unit.getLineMap().getLineNumber(trees.getSourcePositions().getStartPosition(unit, place));
                tooFew.add(unit.getSourceFile().getName().replace('\\', '/') + ":" + line + " " + constant + " shows " + shown
                        + " argument(s) and gets " + given);
            }
        }

        /** Whether the expression is the parameter of a {@code catch} around the place that is visited. */
        private boolean isCaught(ExpressionTree argument) {
            if (!(argument instanceof IdentifierTree name)) {
                return false;
            }
            for (TreePath around = getCurrentPath(); around != null; around = around.getParentPath()) {
                if (around.getLeaf() instanceof CatchTree caught && caught.getParameter().getName().contentEquals(name.getName())) {
                    return true;
                }
            }
            return false;
        }

        private static boolean isList(ExpressionTree argument) {
            return argument instanceof MethodInvocationTree call && LIST_FACTORIES.contains(lastName(call.getMethodSelect()));
        }

        private static Optional<String> constantOf(ExpressionTree argument, Set<String> enums) {
            return argument instanceof MemberSelectTree constant && enums.contains(lastName(constant.getExpression()))
                    ? Optional.of(constant.getIdentifier().toString()) : Optional.empty();
        }

        private static String lastName(Tree name) {
            String text = name.toString();
            return text.substring(text.lastIndexOf('.') + 1);
        }
    }

    private static final String WRITTEN = """
            class Written {
                void run(String raw) {
                    new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("project"));
                    new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, java.util.List.of("project", "p1"), cause);
                    new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, madeElsewhere);
                    new ValidationIssue("a", ValidationReason.MUST_MATCH, List.of());
                    ValidationException.invalid("a", ValidationReason.MUST_MATCH);
                    ValidationException.invalid("a", ValidationReason.MUST_MATCH, raw);
                    ValidationException.invalid("a", ValidationReason.UNKNOWN_VALUE, List.of("x"));
                    try {
                        parse(raw);
                    } catch (RuntimeException e) {
                        ValidationException.invalid("a", ValidationReason.MUST_MATCH, e);
                        ValidationException.invalid("a", ValidationReason.MUST_MATCH, e, "a form");
                    }
                }
            }
            """;

    /** A source that a test writes itself. */
    private static final class WrittenSource extends SimpleJavaFileObject {

        WrittenSource() {
            super(URI.create("string:///Written.java"), Kind.SOURCE);
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return WRITTEN;
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7017")
    @Test
    @DisplayName("every place that throws an error of the ledger gives its text the arguments that the text shows")
    void everyTextGetsItsArguments() throws IOException {
        Path root = BuildScriptRulesTest.repoRoot();
        List<Path> sources = new ArrayList<>();
        for (String module : SqlRulesTest.parseIncludedModules(Files.readString(root.resolve("settings.gradle.kts")))) {
            Path main = root.resolve(module).resolve("src/main/java");
            if (Files.isDirectory(main)) {
                try (Stream<Path> files = Files.walk(main)) {
                    files.filter(file -> file.toString().endsWith(".java")).forEach(sources::add);
                }
            }
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        try (var files = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            List<JavaFileObject> parsed = new ArrayList<>();
            files.getJavaFileObjectsFromPaths(sources).forEach(parsed::add);

            Found found = scan(parsed);

            assertThat(found.tooFew()).isEmpty();
            assertThat(found.places()).as("the places of a repository that throws hundreds of them").isGreaterThan(1000);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7018")
    @Test
    @DisplayName("a text that gets too few arguments is found in an exception, an issue and a refusal of a field, and a cause or a list of allowed values is no argument")
    void tooFewArgumentsAreFound() throws IOException {
        Found found = scan(List.of(new WrittenSource()));

        assertThat(found.places()).isEqualTo(8);
        assertThat(found.tooFew()).extracting(place -> place.substring(place.indexOf(':'))).containsExactly(
                ":3 CONCURRENT_MODIFICATION shows 2 argument(s) and gets 1", ":6 MUST_MATCH shows 1 argument(s) and gets 0",
                ":7 MUST_MATCH shows 1 argument(s) and gets 0", ":9 UNKNOWN_VALUE shows 1 argument(s) and gets 0",
                ":13 MUST_MATCH shows 1 argument(s) and gets 0");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7019")
    @Test
    @DisplayName("an English text and its Korean one show the same number of arguments")
    void bothLanguagesShowTheSameArguments() {
        for (String name : List.of("messages/ledger-errors", "messages/ledger-reasons")) {
            ResourceBundle english = bundle(name, Locale.ROOT);
            ResourceBundle korean = bundle(name, Locale.KOREAN);
            Set<String> differ = new HashSet<>();
            for (String key : english.keySet()) {
                if (!Objects.equals(shown(english.getString(key)), shown(korean.getString(key)))) {
                    differ.add(key);
                }
            }
            assertThat(differ).as(name).isEmpty();
        }
    }
}
