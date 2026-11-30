// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * I0129: nothing in the repository switches an analysis off. A finding is repaired at its cause, never hidden: no
 * {@code @SuppressWarnings}, no inline marker that tells SonarQube or another tool to look away, no SonarQube exclusion or
 * ignore setting, no compiler switch that turns a lint category off.
 *
 * <p>{@code @SuppressWarnings} is kept in the source only (retention SOURCE), so the byte code cannot show it: the rules read
 * the text of the files. The one exception is the restricted-method category of javac ({@code [restricted]}: a wrong function
 * signature, structure layout or memory lifetime can crash the JVM), which the JDK gives no way to acknowledge except the
 * annotation (javac 25 has no {@code --enable-native-access} option, and no {@code -Xlint} switch is allowed, not even
 * {@code -Xlint:-restricted}, because it switches the check off for a whole compilation). The acknowledgement is allowed only where
 * a native function is linked: the three classes below are listed by path (so a fourth one fails), the annotation of each is on its
 * nested class {@code Functions} and on nothing else, and the restricted methods are called nowhere but in the body of that class.
 */
class SuppressionRulesTest {

    /** The annotation that acknowledges the restricted methods; it is allowed in the three sources that link a native function. */
    private static final String RESTRICTED_ANNOTATION = "@SuppressWarnings(\"restricted\")";

    /** The sources that link a native function with the foreign function API: the annotation of each (on its {@code Functions}). */
    private static final Map<String, String> RESTRICTED_ANNOTATIONS = Map.of(
            "ledger-files/src/main/java/org/veridger/files/WindowsAccountNames.java", RESTRICTED_ANNOTATION,
            "ledger-hook-client/src/main/java/org/veridger/hookclient/WindowsIsolatedProcess.java", RESTRICTED_ANNOTATION,
            "ledger-cli/src/test/java/org/veridger/cli/support/WindowsEffectiveRights.java", RESTRICTED_ANNOTATION);

    /** What the annotation of each of those sources is put on. */
    private static final String RESTRICTED_TARGET = "nested class Functions";

    private static final Set<String> SKIPPED_DIRECTORIES = Set.of(".git", ".gradle", ".idea", ".kotlin", ".venv", "build",
            "node_modules", "out");
    private static final Set<String> TEXT_EXTENSIONS = Set.of("java", "kt", "kts", "gradle", "properties", "yml", "yaml", "py",
            "js", "html", "sh", "cmd", "ps1", "sql", "xml", "toml");

    /** Markers that tell a tool to look away, in any text file (comments included). */
    private static final List<String> INLINE_MARKERS = List.of("NOSONAR", "noinspection", "@SuppressFBWarnings",
            "CHECKSTYLE:OFF", "spotless:off", "# noqa", "# nosec", "# pylint: disable", "# type: ignore");

    /** SonarQube settings that keep code out of, or findings away from, the analysis. */
    private static final List<String> SONAR_SWITCHES = List.of("sonar.exclusions", "sonar.global.exclusions",
            "sonar.coverage.exclusions", "sonar.cpd.exclusions", "sonar.test.exclusions", "sonar.issue.ignore",
            "sonar.issue.enforce", "sonar.skip");

    private static final List<String> LINT_SWITCHES = List.of("-Xlint:-", "-Xlint:none", "-nowarn");

    /** Block comments, line comments and literals, which hold text but are not code (text blocks first). */
    private static final Pattern NOT_CODE = Pattern.compile(
            "\"\"\"[\\s\\S]*?\"\"\"|/\\*[\\s\\S]*?\\*/|//[^\\n]*|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])+'");
    private static final Pattern SUPPRESSING_ANNOTATION = Pattern.compile("@Suppress\\w*");
    private static final Pattern TYPE_DECLARATION = Pattern.compile(
            "\\s*((?:(?:private|protected|public|static|final|abstract|sealed)\\s+)*)(class|interface|enum|record)\\s+(\\w+)");
    private static final Pattern FUNCTIONS_CLASS = Pattern.compile("\\bclass\\s+Functions\\b[^{;]*\\{");

    /** The restricted methods of the foreign function API and the library loading of the JDK (JEP 454, "Restricted methods"). */
    private static final Pattern RESTRICTED_CALL = Pattern.compile("\\blibraryLookup\\s*\\(|\\.\\s*downcallHandle\\s*\\("
            + "|\\.\\s*upcallStub\\s*\\(|\\.\\s*reinterpret\\s*\\(|\\bSystem\\s*\\.\\s*load(?:Library)?\\s*\\("
            + "|\\bRuntime\\s*\\.\\s*getRuntime\\s*\\(\\s*\\)\\s*\\.\\s*load(?:Library)?\\s*\\(");

    private static String relative(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    private static List<Path> textFiles() {
        Path root = BuildScriptRulesTest.repoRoot();
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(path -> {
                for (Path part : root.relativize(path)) {
                    if (SKIPPED_DIRECTORIES.contains(part.toString())) {
                        return false;
                    }
                }
                return Files.isRegularFile(path) && !path.getFileName().toString().equals("SuppressionRulesTest.java");
            }).filter(path -> {
                String name = path.getFileName().toString();
                int dot = name.lastIndexOf('.');
                return dot >= 0 && TEXT_EXTENSIONS.contains(name.substring(dot + 1));
            }).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(file + " cannot be read", e);
        }
    }

    /** The text with comments and literals blanked, so that only code is left to be read. */
    static String code(String source) {
        return NOT_CODE.matcher(source).replaceAll(match -> " ".repeat(match.group().length()));
    }

    /** The suppressing annotations ({@code @SuppressWarnings}, {@code @SuppressFBWarnings}, {@code @Suppress}) in the code. */
    static List<String> suppressingAnnotations(String source) {
        List<String> found = new ArrayList<>();
        Matcher matcher = SUPPRESSING_ANNOTATION.matcher(code(source));
        while (matcher.find()) {
            found.add(matcher.group());
        }
        return found;
    }

    /**
     * What the single {@code @SuppressWarnings("restricted")} of the source is put on: {@code "nested class Functions"}, the name of
     * another type ({@code "class Name"}), {@code "member"} for a field, a method or a statement, or {@code ""} when the source has
     * none, another suppressing annotation, or more than one.
     */
    static String restrictedTarget(String source) {
        Matcher annotation = SUPPRESSING_ANNOTATION.matcher(code(source));
        int count = 0;
        int at = -1;
        while (annotation.find()) {
            count++;
            at = annotation.start();
        }
        if (count != 1 || !source.startsWith(RESTRICTED_ANNOTATION, at)) {
            return "";
        }
        Matcher declaration = TYPE_DECLARATION.matcher(code(source));
        declaration.region(at + RESTRICTED_ANNOTATION.length(), source.length());
        if (!declaration.lookingAt()) {
            return "member";
        }
        String nested = declaration.group(1).contains("static") ? "nested " : "";
        return nested + declaration.group(2) + " " + declaration.group(3);
    }

    /**
     * The restricted methods that the code calls ({@code libraryLookup}, {@code downcallHandle}, {@code upcallStub},
     * {@code reinterpret}, {@code System.load}, {@code System.loadLibrary}, {@code Runtime.getRuntime().load}), outside the body of
     * the nested class {@code Functions} when {@code allowedInFunctions} is set, anywhere when it is not.
     */
    static List<String> restrictedCalls(String source, boolean allowedInFunctions) {
        String code = code(source);
        int from = -1;
        int to = -1;
        Matcher functions = FUNCTIONS_CLASS.matcher(code);
        if (allowedInFunctions && functions.find()) {
            from = functions.end() - 1;
            to = closingBrace(code, from);
        }
        List<String> found = new ArrayList<>();
        Matcher call = RESTRICTED_CALL.matcher(code);
        while (call.find()) {
            if (call.start() < from || call.start() > to) {
                found.add(call.group().strip());
            }
        }
        return found;
    }

    /** The index of the brace that closes the one at {@code open} (the code has no brace in a comment or a literal). */
    private static int closingBrace(String code, int open) {
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            if (code.charAt(i) == '{') {
                depth++;
            } else if (code.charAt(i) == '}' && --depth == 0) {
                return i;
            }
        }
        return code.length() - 1;
    }

    @Test
    @DisplayName("I0129-01: no source has @SuppressWarnings or another suppressing annotation; only the three restricted-method annotations that javac 25 gives no other way to acknowledge are left")
    void noSuppressingAnnotation() {
        Path root = BuildScriptRulesTest.repoRoot();
        List<String> problems = new ArrayList<>();
        for (Path file : textFiles()) {
            String name = file.getFileName().toString();
            if (!name.endsWith(".java") && !name.endsWith(".kt") && !name.endsWith(".kts")) {
                continue;
            }
            String text = read(file);
            List<String> annotations = suppressingAnnotations(text);
            String path = relative(root, file);
            String allowed = RESTRICTED_ANNOTATIONS.get(path);
            if (allowed != null && annotations.size() == 1 && text.contains(allowed)) {
                continue;
            }
            annotations.forEach(annotation -> problems.add(path + ": " + annotation));
        }
        assertThat(problems).as("a suppressing annotation hides a finding; repair the cause").isEmpty();
        assertThat(RESTRICTED_ANNOTATIONS.keySet()).as("the listed sources still exist")
                .allSatisfy(path -> assertThat(root.resolve(path)).isRegularFile());
    }

    @Test
    @DisplayName("I0129-02: no file carries an inline marker that tells SonarQube or another tool to look away (NOSONAR, noinspection and the markers of other tools)")
    void noInlineMarker() {
        Path root = BuildScriptRulesTest.repoRoot();
        List<String> problems = new ArrayList<>();
        for (Path file : textFiles()) {
            String text = read(file);
            for (String marker : INLINE_MARKERS) {
                if (text.contains(marker)) {
                    problems.add(relative(root, file) + ": " + marker);
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    @Test
    @DisplayName("I0129-03: no SonarQube exclusion, ignore or skip setting in a build script, a property file, a workflow or a script, and no sonar-project.properties")
    void noSonarExclusion() {
        Path root = BuildScriptRulesTest.repoRoot();
        List<String> problems = new ArrayList<>();
        for (Path file : textFiles()) {
            String text = read(file);
            for (String setting : SONAR_SWITCHES) {
                if (text.contains(setting)) {
                    problems.add(relative(root, file) + ": " + setting);
                }
            }
        }
        assertThat(problems).isEmpty();
        assertThat(root.resolve("sonar-project.properties")).doesNotExist();
    }

    @Test
    @DisplayName("I0129-04: no build script turns a javac lint category off or silences the compiler, not even -Xlint:-restricted for a module that calls the operating system with the foreign function API")
    void noCompilerLintSwitchedOff() {
        Path root = BuildScriptRulesTest.repoRoot();
        List<String> problems = new ArrayList<>();
        for (Path file : textFiles()) {
            String name = file.getFileName().toString();
            if (!name.endsWith(".kts") && !name.endsWith(".gradle") && !name.endsWith(".properties")) {
                continue;
            }
            String text = read(file);
            for (String lint : LINT_SWITCHES) {
                if (text.contains(lint)) {
                    problems.add(relative(root, file) + ": " + lint);
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    @Test
    @DisplayName("I0129-05: the scan reads code and not comments or literals, so it finds an annotation and misses a word in a comment or a string")
    void scanTellsCodeFromText() {
        String source = """
                // @SuppressWarnings("a") in a comment
                /* @SuppressFBWarnings in a block */
                class A {
                    String s = "@SuppressWarnings(\\"b\\")";
                    char c = '@';
                    String t = \"\"\"
                            @SuppressWarnings
                            \"\"\";
                    @SuppressWarnings("unchecked")
                    void m() {
                    }
                    @SuppressFBWarnings(value = "X")
                    void n() {
                    }
                }
                """;

        assertThat(suppressingAnnotations(source)).containsExactly("@SuppressWarnings", "@SuppressFBWarnings");
        assertThat(code("String url = \"http://x\"; // @Suppress")).doesNotContain("Suppress");
        assertThat(suppressingAnnotations("class B { @Override void m() {} }")).isEmpty();
    }

    @Test
    @DisplayName("I0129-14: the restricted-method annotation of each of the three classes is on its nested class Functions, not on the outer class, a method or a field, so a restricted call added elsewhere in the class still warns")
    void restrictedAnnotationIsOnFunctionsOnly() {
        Path root = BuildScriptRulesTest.repoRoot();

        assertThat(RESTRICTED_ANNOTATIONS).hasSize(3);
        for (String path : RESTRICTED_ANNOTATIONS.keySet()) {
            assertThat(restrictedTarget(read(root.resolve(path)))).as(path).isEqualTo(RESTRICTED_TARGET);
        }
    }

    @Test
    @DisplayName("I0129-15: the scan of the annotation target tells the nested class Functions from the outer class, a method, a field, a second annotation and a comment")
    void restrictedTargetScanTellsTheTargets() {
        assertThat(restrictedTarget("class A {\n" + RESTRICTED_ANNOTATION + "\nprivate static final class Functions {}\n}"))
                .isEqualTo("nested class Functions");
        assertThat(restrictedTarget(RESTRICTED_ANNOTATION + "\nfinal class WindowsAccountNames {}"))
                .isEqualTo("class WindowsAccountNames");
        assertThat(restrictedTarget("class A {\n" + RESTRICTED_ANNOTATION + "\nvoid m() {}\n}")).isEqualTo("member");
        assertThat(restrictedTarget("class A {\n" + RESTRICTED_ANNOTATION + "\nstatic int f = 1;\n}")).isEqualTo("member");
        assertThat(restrictedTarget("class A {\n" + RESTRICTED_ANNOTATION + "\nstatic class Functions {}\n"
                + "@SuppressWarnings(\"unchecked\") void m() {}\n}")).isEmpty();
        assertThat(restrictedTarget("class A {\n@SuppressWarnings(\"unchecked\")\nstatic class Functions {}\n}")).isEmpty();
        assertThat(restrictedTarget("class A {\n// " + RESTRICTED_ANNOTATION + " static class Functions {}\n}")).isEmpty();
    }

    @Test
    @DisplayName("I0129-16: no source of the repository calls a restricted method (libraryLookup, downcallHandle, upcallStub, reinterpret, System.load, System.loadLibrary, Runtime.getRuntime().load) outside the body of the nested class Functions of the three listed classes")
    void restrictedMethodsAreCalledInFunctionsOnly() {
        Path root = BuildScriptRulesTest.repoRoot();
        List<String> problems = new ArrayList<>();
        for (Path file : textFiles()) {
            String name = file.getFileName().toString();
            if (!name.endsWith(".java") && !name.endsWith(".kt") && !name.endsWith(".kts")) {
                continue;
            }
            String path = relative(root, file);
            restrictedCalls(read(file), RESTRICTED_ANNOTATIONS.containsKey(path)).forEach(call -> problems.add(path + ": " + call));
        }
        assertThat(problems).as("a restricted method outside Functions is a native call that nothing has acknowledged").isEmpty();
        assertThat(RESTRICTED_ANNOTATIONS.keySet()).as("each of the three links its functions inside Functions")
                .allSatisfy(path -> assertThat(restrictedCalls(read(root.resolve(path)), false)).as(path).isNotEmpty());
    }

    @Test
    @DisplayName("I0129-17: the scan of the restricted calls finds each method outside Functions, and misses a word in a comment or a string and a call inside Functions")
    void restrictedCallScanFindsTheCalls() {
        String source = """
                // SymbolLookup.libraryLookup("x", arena) in a comment
                class A {
                    String s = "linker.downcallHandle(a, b)";
                    void m() {
                        SymbolLookup.libraryLookup("kernel32", Arena.global());
                        linker.downcallHandle(address, descriptor);
                        linker.upcallStub(handle, descriptor, arena);
                        segment.reinterpret(8);
                        System.load("a");
                        System.loadLibrary("b");
                        Runtime.getRuntime().load("c");
                        Runtime.getRuntime().loadLibrary("d");
                    }
                    private static final class Functions {
                        static {
                            SymbolLookup.libraryLookup("kernel32", Arena.global());
                            linker.downcallHandle(address, descriptor);
                        }
                    }
                    void after() {
                        segment.reinterpret(16);
                    }
                }
                """;

        assertThat(restrictedCalls(source, true)).containsExactly("libraryLookup(", ".downcallHandle(", ".upcallStub(",
                ".reinterpret(", "System.load(", "System.loadLibrary(", "Runtime.getRuntime().load(",
                "Runtime.getRuntime().loadLibrary(", ".reinterpret(");
        assertThat(restrictedCalls(source, false)).hasSize(11);
        assertThat(restrictedCalls("class B { void m() { Path.of(\"a\").toString(); } }", true)).isEmpty();
    }
}
