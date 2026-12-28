// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * No source of the repository, product or test, runs text as code: a page that writes markup into itself while it is parsed, a script
 * that evaluates a text, a function made of a text, a timer given a text, a Node script that has a shell read a command line, or a
 * Python script that evaluates or executes one. Such text
 * is outside every review of the code it becomes, and in a page it runs with the rights of the console. The third-party files that
 * the console ships unchanged and what a build or a package manager puts down are not sources of the repository.
 */
@VeridgerKind("UNIT")
class DynamicCodeRulesTest {

    private static final Path ROOT = BuildScriptRulesTest.repoRoot();
    /** Folders that hold no source of the repository: what builds, tools and package managers write, and shipped third-party code. */
    private static final Set<String> NOT_SOURCES = Set.of(".git", ".gradle", ".idea", "build", "out", "node_modules", "vendor",
            ".venv", "venv", "__pycache__", ".pytest_cache", "dist", "target", "bin");
    /** Code of a page or of Node, also as a text in a Java test that a browser runs. */
    private static final Pattern SCRIPT = Pattern.compile("\\bdocument\\s*\\.\\s*write(?:ln)?\\s*\\(|(?<![.\\w])eval\\s*\\("
            + "|\\bnew\\s+Function\\s*\\(|\\bset(?:Timeout|Interval)\\s*\\(\\s*[\"'`]"
            // a command line that a shell reads: child_process runs a program with its arguments instead
            + "|\\bexecSync\\s*\\(|\\bshell\\s*:\\s*true\\b");
    /** The built-ins of Python that run a text; a method of the same name, such as {@code ast.literal_eval}, is another thing. */
    private static final Pattern PYTHON = Pattern.compile("(?<![.\\w])(?:eval|exec)\\s*\\(");

    /** The places in the files under the folder, as {@code path:line: text}; the samples of this rule are no such place. */
    static List<String> places(Path folder) {
        Path samples = Path.of("ledger-arch-checks/src/test/java/org/veridger/archchecks/DynamicCodeRulesTest.java");
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(folder)) {
            files.filter(Files::isRegularFile).filter(file -> sourceOfTheRepository(folder, file))
                    .filter(file -> !folder.relativize(file).equals(samples)).sorted()
                    .forEach(file -> found.addAll(placesIn(folder, file)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return found;
    }

    private static boolean sourceOfTheRepository(Path folder, Path file) {
        for (Path part : folder.relativize(file)) {
            if (NOT_SOURCES.contains(part.toString())) {
                return false;
            }
        }
        String name = file.getFileName().toString();
        return name.endsWith(".py") || Stream.of(".java", ".js", ".mjs", ".cjs", ".ts", ".html").anyMatch(name::endsWith);
    }

    private static Pattern patternOf(Path file) {
        return file.getFileName().toString().endsWith(".py") ? PYTHON : SCRIPT;
    }

    private static List<String> placesIn(Path folder, Path file) {
        List<String> found = new ArrayList<>();
        Pattern pattern = patternOf(file);
        try {
            List<String> lines = Files.readAllLines(file);
            for (int no = 0; no < lines.size(); no++) {
                Matcher matcher = pattern.matcher(lines.get(no));
                if (matcher.find()) {
                    found.add(folder.relativize(file).toString().replace('\\', '/') + ":" + (no + 1) + ": " + lines.get(no).strip());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(file.toString(), e);
        }
        return found;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8394")
    @Test
    @DisplayName("no source of the repository, product or test, writes markup into a page while it is parsed, runs a text as code or "
            + "has a shell read a command line")
    void noSourceRunsTextAsCode() {
        assertThat(places(ROOT)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8395")
    @Test
    @DisplayName("the rule finds document.write, eval, a function made of a text, a timer given a text and a command given to a "
            + "shell, also inside a Java text, and eval and exec in Python, and not a method of the same name, a timer given a function, "
            + "a program run without a shell or a folder of a build")
    void theRuleFindsEveryForm(@TempDir Path folder) throws IOException {
        Files.writeString(folder.resolve("Page.java"), """
                class Page {
                    String list = "<script>document.write(window.t.html());</script>";
                    String run = "eval (text)";
                    String made = "new Function('a', text)";
                    String later = "setTimeout('go()', 10)";
                    String fine = "setTimeout(() => go(), 10); pattern.exec(text); window.evaluate(text)";
                }
                """);
        Files.writeString(folder.resolve("page.mjs"), "document . writeln(x);\n");
        Files.writeString(folder.resolve("run.js"), "execSync('npm ci');\nspawnSync(node, args, { shell: true });\n"
                + "spawnSync(node, args, { shell: false });\n");
        Files.writeString(folder.resolve("tool.py"), "value = ast.literal_eval(node)\nexec(text)\nresult = eval(text)\n");
        Files.createDirectories(folder.resolve("node_modules/lib"));
        Files.writeString(folder.resolve("node_modules/lib/index.js"), "eval(text);\n");

        assertThat(places(folder)).containsExactly(
                "Page.java:2: String list = \"<script>document.write(window.t.html());</script>\";",
                "Page.java:3: String run = \"eval (text)\";",
                "Page.java:4: String made = \"new Function('a', text)\";",
                "Page.java:5: String later = \"setTimeout('go()', 10)\";",
                "page.mjs:1: document . writeln(x);",
                "run.js:1: execSync('npm ci');",
                "run.js:2: spawnSync(node, args, { shell: true });",
                "tool.py:2: exec(text)",
                "tool.py:3: result = eval(text)");
    }
}
