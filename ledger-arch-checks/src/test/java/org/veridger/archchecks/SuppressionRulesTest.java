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
 * the text of the files. The one exception is the restricted-method category of javac, which the JDK gives no way to
 * acknowledge except the annotation or the {@code -Xlint:-restricted} switch (javac 25 has no {@code --enable-native-access}
 * option); the three places are listed below by path, so a fourth one fails.
 */
class SuppressionRulesTest {

    /** The sources that call the operating system with the foreign function API: the annotation of each, and where it is. */
    private static final Map<String, String> RESTRICTED_ANNOTATIONS = Map.of(
            "ledger-files/src/main/java/org/veridger/files/WindowsAccountNames.java", "@SuppressWarnings(\"restricted\")",
            "ledger-hook-client/src/main/java/org/veridger/hookclient/WindowsIsolatedProcess.java",
            "@SuppressWarnings(\"restricted\")");

    /** The build scripts that compile a class that calls the operating system with the foreign function API. */
    private static final Map<String, String> RESTRICTED_LINT_SWITCHES = Map.of("ledger-cli/build.gradle.kts",
            "-Xlint:-restricted");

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

    @Test
    @DisplayName("I0129-01: no source has @SuppressWarnings or another suppressing annotation; only the two restricted-method annotations that javac 25 gives no other way to acknowledge are left")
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
    @DisplayName("I0129-04: no build script turns a javac lint category off or silences the compiler; only -Xlint:-restricted of ledger-cli, for the test class that calls the operating system with the foreign function API, is left")
    void noCompilerLintSwitchedOff() {
        Path root = BuildScriptRulesTest.repoRoot();
        List<String> problems = new ArrayList<>();
        for (Path file : textFiles()) {
            String name = file.getFileName().toString();
            if (!name.endsWith(".kts") && !name.endsWith(".gradle") && !name.endsWith(".properties")) {
                continue;
            }
            String path = relative(root, file);
            String text = read(file);
            String allowed = RESTRICTED_LINT_SWITCHES.get(path);
            if (allowed != null) {
                text = text.replace(allowed, "");
            }
            for (String lint : LINT_SWITCHES) {
                if (text.contains(lint)) {
                    problems.add(path + ": " + lint);
                }
            }
        }
        assertThat(problems).isEmpty();
        assertThat(RESTRICTED_LINT_SWITCHES.keySet())
                .allSatisfy(path -> assertThat(read(root.resolve(path))).contains(RESTRICTED_LINT_SWITCHES.get(path)));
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
}
