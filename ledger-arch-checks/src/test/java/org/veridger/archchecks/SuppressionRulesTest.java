// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.CodingScan;

/**
 * Nothing in the repository switches an analysis off. A finding is repaired at its cause, never hidden: no
 * {@code @SuppressWarnings}, no inline marker that tells SonarQube or another tool to look away, no SonarQube exclusion or
 * ignore setting, no compiler switch that turns a lint category off.
 *
 * <p>{@code @SuppressWarnings} is kept in the source only (retention SOURCE), so the byte code cannot show it: the rules read
 * the text of the files. Zero suppressing annotations are allowed anywhere in the repository, including
 * {@code @SuppressWarnings("restricted")} on any outer class, nested class, method, or field.
 */
@VeridgerKind("UNIT")
class SuppressionRulesTest {

    private static final Set<String> SKIPPED_DIRECTORIES = Set.of(".git", ".gradle", ".idea", ".kotlin", ".venv",
            "__pycache__", "build", "node_modules", "out");
    private static final Set<String> TEXT_EXTENSIONS = Set.of("java", "kt", "kts", "gradle", "properties", "yml", "yaml", "py",
            "js", "mjs", "cjs", "ts", "mts", "cts", "tsx", "css", "md", "html", "sh", "bash", "cmd", "bat", "ps1", "psm1", "sql",
            "xml", "toml", "json", "groovy", "env", "c", "h", "cc", "cpp", "hpp", "cs", "dockerfile", "svg",
            "txt", "jsx", "ini", "cfg", "conf", "config", "scss", "template", "example");
    /** Files that are known by their name or their folder: container builds and the Git hooks, which have no extension. */
    private static final Pattern NAMED_TEXT_FILE = Pattern.compile("(?:.*/)?(?:Dockerfile|Containerfile)(?:\\.[^/]+)?|\\.githooks/.+");

    /**
     * Markers that tell a tool to look away, in any text file (comments included). A space in one stands for any number of blanks,
     * none included, as the tools read them.
     */
    private static final Map<String, Pattern> INLINE_MARKERS = patterns(List.of("NOSONAR", "noinspection", "@SuppressFBWarnings",
            "CHECKSTYLE:OFF", "spotless:off", "# noqa", "# nosec", "# pylint: disable", "# type: ignore",
            "# pragma: no cover", "# pyright: ignore", "eslint-disable", "istanbul ignore", "c8 ignore", "v8 ignore",
            "@ts-ignore", "@ts-expect-error", "@ts-nocheck", "node:coverage", "// nolint", "#[allow", "#![allow", "NOLINT",
            "shellcheck disable", "hadolint ignore", "hadolint global ignore", "check=skip", "#pragma warning disable",
            "#pragma warning(disable", "#pragma GCC diagnostic ignored", "#pragma clang diagnostic ignored", "SuppressMessage",
            "yamllint disable", "zizmor: ignore", "stylelint-disable", "markdownlint-disable"));

    /** SonarQube settings that keep code out of, or findings away from, the analysis. */
    private static final List<String> SONAR_SWITCHES = List.of("sonar.exclusions", "sonar.global.exclusions",
            "sonar.coverage.exclusions", "sonar.cpd.exclusions", "sonar.test.exclusions", "sonar.issue.ignore",
            "sonar.issue.enforce", "sonar.skip");

    private static final List<String> LINT_SWITCHES = List.of("-Xlint:-", "-Xlint:none", "-nowarn");

    /** Block comments, line comments and literals of Kotlin, which hold text but are not code; its raw strings have no escapes. */
    private static final Pattern NOT_CODE_OF_KOTLIN = Pattern.compile(
            "\"\"\"[\\s\\S]*?\"\"\"|/\\*[\\s\\S]*?\\*/|//[^\\n]*|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])+'");
    private static final Pattern SUPPRESSING_ANNOTATION = Pattern.compile(
            "@\\s*(?:[A-Za-z_$][\\w$]*\\s*\\.\\s*)*Suppress\\w*");
    /** A code span of a Markdown line: the document names what is in it, so no tool takes it as a marker. */
    private static final Pattern CODE_SPAN = Pattern.compile("`[^`\\n]+`");
    private static final String SELF_RELATIVE_PATH =
            "ledger-arch-checks/src/test/java/org/veridger/archchecks/SuppressionRulesTest.java";

    /** The restricted methods of the foreign function API and the library loading of the JDK (JEP 454, "Restricted methods"). */
    private static final Pattern RESTRICTED_CALL = Pattern.compile("\\blibraryLookup\\s*\\(|\\.\\s*downcallHandle\\s*\\("
            + "|\\.\\s*upcallStub\\s*\\(|\\.\\s*reinterpret\\s*\\(|\\bSystem\\s*\\.\\s*load(?:Library)?\\s*\\("
            + "|\\bRuntime\\s*\\.\\s*getRuntime\\s*\\(\\s*\\)\\s*\\.\\s*load(?:Library)?\\s*\\(");

    private static String relative(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    static boolean isSelfPath(String relativePath) {
        return SELF_RELATIVE_PATH.equals(relativePath);
    }

    /**
     * Whether the rules read the file of this path (relative to the root, with {@code /}). The start script of the Gradle wrapper
     * ({@code gradlew}) is not among them: the {@code wrapper} task of Gradle writes it, the repository does not.
     */
    static boolean isRuleText(String relativePath) {
        String name = relativePath.substring(relativePath.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        return dot >= 0 && TEXT_EXTENSIONS.contains(name.substring(dot + 1)) || NAMED_TEXT_FILE.matcher(relativePath).matches();
    }

    static List<String> inlineMarkersIn(String text) {
        List<String> found = new ArrayList<>();
        INLINE_MARKERS.forEach((marker, pattern) -> {
            if (pattern.matcher(text).find()) {
                found.add(marker);
            }
        });
        return found;
    }

    private static Map<String, Pattern> patterns(List<String> markers) {
        Map<String, Pattern> patterns = new LinkedHashMap<>();
        for (String marker : markers) {
            patterns.put(marker, Pattern.compile(Arrays.stream(marker.split(" ")).map(Pattern::quote)
                    .collect(Collectors.joining("[ \\t]*"))));
        }
        return patterns;
    }

    /** The text of a file in which a marker acts: all of it, but the code spans of a Markdown document. */
    static String actingText(String fileName, String text) {
        return fileName.endsWith(".md") ? CODE_SPAN.matcher(text).replaceAll(" ") : text;
    }

    /**
     * The text files of the repository and what the rules find in them, made once for the tests of this class: the repository is
     * walked once, without going into the folders that the scan skips, and each file is read once.
     */
    private static final class Repository {

        static final List<Path> TEXT_FILES = textFilesUnder(BuildScriptRulesTest.repoRoot());
        static final Findings FINDINGS = read();

        private static Findings read() {
            Path root = BuildScriptRulesTest.repoRoot();
            Findings found = new Findings(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                    new ArrayList<>());
            for (Path file : TEXT_FILES) {
                String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                String path = relative(root, file);
                String text = SuppressionRulesTest.read(file);
                if (name.endsWith(".java") || name.endsWith(".kt") || name.endsWith(".kts")) {
                    String code = name.endsWith(".java") ? code(text) : blanked(NOT_CODE_OF_KOTLIN, text);
                    suppressingAnnotationsIn(code)
                            .forEach(annotation -> found.suppressingAnnotations().add(path + ": " + annotation));
                    restrictedCallsIn(code).forEach(call -> found.restrictedCalls().add(path + ": " + call));
                }
                inlineMarkersIn(actingText(name, text)).forEach(marker -> found.inlineMarkers().add(path + ": " + marker));
                if (!name.endsWith(".md")) {
                    SONAR_SWITCHES.stream().filter(text::contains)
                            .forEach(setting -> found.sonarSwitches().add(path + ": " + setting));
                }
                if (name.endsWith(".kts") || name.endsWith(".gradle") || name.endsWith(".properties")) {
                    LINT_SWITCHES.stream().filter(text::contains).forEach(lint -> found.lintSwitches().add(path + ": " + lint));
                }
            }
            return found;
        }
    }

    /** What the rules find in the files, each as {@code <path>: <what>}. */
    private record Findings(List<String> suppressingAnnotations, List<String> restrictedCalls, List<String> inlineMarkers,
            List<String> sonarSwitches, List<String> lintSwitches) {
    }

    private static List<Path> textFiles() {
        assertThat(BuildScriptRulesTest.repoRoot().resolve(SELF_RELATIVE_PATH)).as("self exclusion path must stay valid")
                .isRegularFile();
        return Repository.TEXT_FILES;
    }

    private static Findings findings() {
        assertThat(textFiles()).as("the text files of the repository were found").isNotEmpty();
        return Repository.FINDINGS;
    }

    private static List<Path> textFilesUnder(Path root) {
        List<Path> found = new ArrayList<>();
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                    return !directory.equals(root) && isSkipped(directory) ? FileVisitResult.SKIP_SUBTREE
                            : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    String path = relative(root, file);
                    if (!isSkipped(file) && isRuleText(path) && !isSelfPath(path) && Files.isRegularFile(file)) {
                        found.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return found.stream().sorted().toList();
    }

    private static boolean isSkipped(Path path) {
        return SKIPPED_DIRECTORIES.contains(path.getFileName().toString());
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(file + " cannot be read", e);
        }
    }

    /** A Java source with comments and literals blanked, so that only code is left to be read. */
    static String code(String source) {
        return blanked(CodingScan.LEXEME, source);
    }

    private static String blanked(Pattern notCode, String source) {
        return notCode.matcher(source).replaceAll(match -> " ".repeat(match.group().length()));
    }

    /** The suppressing annotations ({@code @SuppressWarnings}, {@code @SuppressFBWarnings}, {@code @Suppress}) in the code. */
    static List<String> suppressingAnnotations(String source) {
        return suppressingAnnotationsIn(code(source));
    }

    private static List<String> suppressingAnnotationsIn(String code) {
        List<String> found = new ArrayList<>();
        Matcher matcher = SUPPRESSING_ANNOTATION.matcher(code);
        while (matcher.find()) {
            found.add(matcher.group());
        }
        return found;
    }

    /**
     * The restricted methods that the code calls ({@code libraryLookup}, {@code downcallHandle}, {@code upcallStub},
     * {@code reinterpret}, {@code System.load}, {@code System.loadLibrary}, {@code Runtime.getRuntime().load}).
     */
    static List<String> restrictedCalls(String source) {
        return restrictedCallsIn(code(source));
    }

    private static List<String> restrictedCallsIn(String code) {
        List<String> found = new ArrayList<>();
        Matcher call = RESTRICTED_CALL.matcher(code);
        while (call.find()) {
            found.add(call.group().strip());
        }
        return found;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1715")
    @Test
    @DisplayName("No source in the repository has @SuppressWarnings or another suppressing annotation")
    void noSuppressingAnnotation() {
        assertThat(findings().suppressingAnnotations()).as("a suppressing annotation hides a finding; repair the cause").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1711")
    @Test
    @DisplayName("No file carries an inline marker that tells SonarQube or another tool to look away (NOSONAR, noinspection and the markers of other tools)")
    void noInlineMarker() {
        assertThat(findings().inlineMarkers()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7028")
    @Test
    @DisplayName("A document may name a marker in a code span, and a marker outside a code span, in a code block or in any other file is still found")
    void aNameInACodeSpanOfADocumentIsNoMarker() {
        assertThat(inlineMarkersIn(actingText("review.md", "Forbidden: `NOSONAR`, `eslint-disable` and `# noqa`."))).isEmpty();
        assertThat(inlineMarkersIn(actingText("review.md", "`a` NOSONAR `b`"))).containsExactly("NOSONAR");
        assertThat(inlineMarkersIn(actingText("review.md", "<!-- markdownlint-disable -->"))).containsExactly("markdownlint-disable");
        assertThat(inlineMarkersIn(actingText("review.md", "one ` tick\nint a; // NOSONAR\nanother ` tick"))).containsExactly("NOSONAR");
        assertThat(inlineMarkersIn(actingText("review.md", "```java\nint a; // NOSONAR\n```"))).containsExactly("NOSONAR");
        assertThat(inlineMarkersIn(actingText("a.js", "`x` // `eslint-disable`"))).containsExactly("eslint-disable");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7029")
    @Test
    @DisplayName("The markers of the shell, container, C, C++, C# and PowerShell checkers are found too, and the scan reads the Dockerfile and the Git hooks, which have no extension")
    void theScanCoversTheOtherLanguages() {
        for (String line : List.of("# shellcheck disable=SC2086", "# hadolint ignore=DL3008", "# hadolint global ignore=DL3008",
                "# check=skip=all", "#pragma warning disable CS0168", "#pragma warning(disable: 4996)",
                "#pragma GCC diagnostic ignored \"-Wunused\"", "#pragma clang diagnostic ignored \"-Wunused\"",
                "[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSAvoidUsingWriteHost', '')]")) {
            assertThat(inlineMarkersIn(line)).as(line).hasSize(1);
        }
        assertThat(List.of("Dockerfile", "deploy/docker/Dockerfile.dev", "tools/web.dockerfile", ".githooks/commit-msg",
                "deploy/docker/entrypoint.sh", "native/a.cs", "native/a.c", "adapters/gradle/a.groovy", "tsconfig.json",
                "deploy/server.env", "docs/OLD.MD", "docs/images/a.svg",
                "deploy/veridger.service.template")).allMatch(SuppressionRulesTest::isRuleText);
        assertThat(List.of("LICENSE", "docs/images/a.png", "gradle/wrapper/gradle-wrapper.jar"))
                .noneMatch(SuppressionRulesTest::isRuleText);
        Path root = BuildScriptRulesTest.repoRoot();
        assertThat(textFiles()).contains(root.resolve("Dockerfile"), root.resolve(".githooks/commit-msg"),
                root.resolve("deploy/docker/entrypoint.sh"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7030")
    @Test
    @DisplayName("The test task has every file of the repository as input but the folders the scan skips, so a cached result is never reused after a change of a scanned file")
    void theInputsOfTheTaskAreTheScannedFiles() {
        String script = read(BuildScriptRulesTest.repoRoot().resolve("ledger-arch-checks/build.gradle.kts"));
        int start = script.indexOf("fileTree(rootDir)");
        assertThat(start).as("the input tree of the repository").isNotNegative();
        String tree = script.substring(start, script.indexOf("withPropertyName(\"repoWideArchInputs\")", start));

        assertThat(tree).as("an include would leave scanned files out").doesNotContain("include(");
        assertThat(Pattern.compile("\"([^\"]+)\"").matcher(tree).results().map(match -> match.group(1)).toList())
                .containsExactlyInAnyOrderElementsOf(SKIPPED_DIRECTORIES.stream().map(name -> "**/" + name + "/**").toList());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1714")
    @Test
    @DisplayName("No SonarQube exclusion, ignore or skip setting in a build script, a property file, a workflow or a script, and no sonar-project.properties")
    void noSonarExclusion() {
        assertThat(findings().sonarSwitches()).isEmpty();
        assertThat(BuildScriptRulesTest.repoRoot().resolve("sonar-project.properties")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1716")
    @Test
    @DisplayName("No build script turns a javac lint category off or silences the compiler, not even -Xlint:-restricted")
    void noCompilerLintSwitchedOff() {
        assertThat(findings().lintSwitches()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1712")
    @Test
    @DisplayName("The scan reads code and not comments or literals, so it finds any suppressing annotation (including restricted on class, method, or nested class) and misses a word in a comment or a string")
    void scanTellsCodeFromText() {
        String source = """
                // @SuppressWarnings("a") in a comment
                /* @SuppressFBWarnings in a block */
                @SuppressWarnings("restricted")
                class A {
                    String s = "@SuppressWarnings(\\"b\\")";
                    char c = '@';
                    String t = \"""
                            @SuppressWarnings("restricted")
                            \""";
                    @SuppressWarnings("unchecked")
                    void m() {
                    }
                    @SuppressWarnings("restricted")
                    void r() {
                    }
                    @SuppressFBWarnings(value = "X")
                    void n() {
                    }
                    @SuppressWarnings("restricted")
                    private static final class Functions {
                    }
                }
                """;

        assertThat(suppressingAnnotations(source)).containsExactly("@SuppressWarnings", "@SuppressWarnings",
                "@SuppressWarnings", "@SuppressFBWarnings", "@SuppressWarnings");
        assertThat(suppressingAnnotations("@SuppressWarnings(\"restricted\")\nfinal class WindowsAccountNames {}"))
                .containsExactly("@SuppressWarnings");
        assertThat(suppressingAnnotations("class A {\n@SuppressWarnings(\"restricted\")\nvoid m() {}\n}"))
                .containsExactly("@SuppressWarnings");
        assertThat(suppressingAnnotations(
                "class A {\n@SuppressWarnings(\"restricted\")\nprivate static final class Functions {}\n}"))
                .containsExactly("@SuppressWarnings");
        assertThat(code("String url = \"http://x\"; // @Suppress")).doesNotContain("Suppress");
        assertThat(suppressingAnnotations("class C { String t = \"\"\"\n\\\"\"\" // a \"\"\"; @SuppressWarnings(\"x\") int a; }"))
                .containsExactly("@SuppressWarnings");
        assertThat(suppressingAnnotations("class B { @Override void m() {} }")).isEmpty();
        assertThat(suppressingAnnotations("@java.lang.SuppressWarnings(\"unchecked\")\nclass Q {}"))
                .containsExactly("@java.lang.SuppressWarnings");
        assertThat(suppressingAnnotations("@edu.umd.cs.findbugs.annotations.SuppressFBWarnings\nclass F {}"))
                .containsExactly("@edu.umd.cs.findbugs.annotations.SuppressFBWarnings");
        assertThat(inlineMarkersIn("x = 1 # pragma: no cover\ny = 2 # pyright: ignore\n// eslint-disable\n/* istanbul ignore next */\n/* c8 ignore next */\n/* v8 ignore next */\n// @ts-ignore\n// @ts-expect-error\n// @ts-nocheck\n/* node:coverage disable */\n//nolint\n#[allow(dead_code)]\n// NOLINT"))
                .containsExactly("# pragma: no cover", "# pyright: ignore", "eslint-disable",
                        "istanbul ignore", "c8 ignore", "v8 ignore",
                        "@ts-ignore", "@ts-expect-error", "@ts-nocheck", "node:coverage", "// nolint", "#[allow", "NOLINT");
        assertThat(inlineMarkersIn("a = 1  #noqa\nb = 2  #  type:ignore\n//  nolint\n#![allow(dead_code)]"))
                .containsExactly("# noqa", "# type: ignore", "// nolint", "#![allow");
        assertThat(isSelfPath(SELF_RELATIVE_PATH)).isTrue();
        assertThat(isSelfPath("ledger-domain/src/main/java/org/veridger/domain/SuppressionRulesTest.java")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1713")
    @Test
    @DisplayName("No source of the repository calls a restricted method (libraryLookup, downcallHandle, upcallStub, reinterpret, System.load, System.loadLibrary, Runtime.getRuntime().load)")
    void noRestrictedMethodCalls() {
        assertThat(findings().restrictedCalls())
                .as("restricted native calls require @SuppressWarnings(\"restricted\") or -Xlint:-restricted and are banned")
                .isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1710")
    @Test
    @DisplayName("The scan of the restricted calls finds each restricted method anywhere in code and misses comments or strings")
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
                }
                """;

        assertThat(restrictedCalls(source)).containsExactly("libraryLookup(", ".downcallHandle(", ".upcallStub(",
                ".reinterpret(", "System.load(", "System.loadLibrary(", "Runtime.getRuntime().load(",
                "Runtime.getRuntime().loadLibrary(", "libraryLookup(", ".downcallHandle(");
        assertThat(restrictedCalls("class B { void m() { Path.of(\"a\").toString(); } }")).isEmpty();
    }
}
