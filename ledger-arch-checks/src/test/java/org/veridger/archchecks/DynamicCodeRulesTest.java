// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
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
 * No source of the repository, product or test, runs text as code: a page that writes markup into itself while it is parsed,
 * a script that evaluates a text (also indirectly), a function made of a text, a timer given a text, the {@code vm} module of
 * Node, a Node script that has a shell read a command line, an evaluator of the JVM (a script engine, Groovy or SpEL), a Python
 * script that compiles, evaluates or executes one, and a shell, PowerShell or workflow script that runs a text. Such text is
 * outside every review of the code it becomes, and in a page it runs with the rights of the console. The third-party files that
 * the console ships unchanged and what a build or a package manager puts down are not sources of the repository.
 */
@VeridgerKind("UNIT")
class DynamicCodeRulesTest {

    private static final Path ROOT = BuildScriptRulesTest.repoRoot();
    /** Folders that hold no source of the repository: what builds, tools and package managers write, and shipped third-party code. */
    private static final Set<String> NOT_SOURCES = Set.of(".git", ".gradle", ".idea", "build", "out", "node_modules", "vendor",
            ".venv", "venv", "__pycache__", ".pytest_cache", "dist", "target", "bin");
    /** Code of a page or of Node, also as a text in a Java test that a browser runs. */
    private static final String SCRIPT = "\\bdocument\\s*\\.\\s*write(?:ln)?\\s*\\(|(?<![.\\w])eval\\s*\\(|,\\s*eval\\s*\\)"
            + "|\\b(?:globalThis|window|self|global)\\s*(?:\\.\\s*eval\\b|\\[\\s*[\"'`]eval[\"'`]\\s*])"
            + "|(?<![.\\w$])Function\\s*\\(|\\b(?:globalThis|window|self|global)\\s*\\.\\s*Function\\b"
            + "|\\b(?:Async|Generator|AsyncGenerator)Function\\b|\\bset(?:Timeout|Interval)\\s*\\(\\s*[\"'`]"
            + "|\\bvm\\s*\\.\\s*(?:runInContext|runInNewContext|runInThisContext|compileFunction|Script|SourceTextModule)\\b"
            + "|\\b(?:require\\s*\\(\\s*|from\\s+)[\"'](?:node:)?vm[\"']"
            // a command line that a shell reads: child_process runs a program with its arguments instead
            + "|\\bexecSync\\s*\\(|\\bshell\\s*:\\s*true\\b"
            + "|(?:\\bchild_process\\b[\"'`]?(?:\\s*\\))?|\\b(?:childProcess|cp))\\s*\\.\\s*exec\\s*\\(";
    /** The evaluators of the JVM. */
    private static final String JVM = "\\b(?:ScriptEngineManager|GroovyShell|GroovyClassLoader|GroovyScriptEngine"
            + "|SpelExpressionParser)\\b|\\bEval\\s*\\.\\s*(?:me|x|xy|xyz)\\s*\\(";
    /** The built-ins of Python that run a text; a method of the same name, such as {@code re.compile}, is another thing. */
    private static final String PYTHON = "(?<![.\\w])(?:eval|exec|compile)\\s*\\("
            + "|\\b(?:builtins|__builtins__)\\s*\\.\\s*(?:eval|exec|compile)\\b"
            + "|\\bgetattr\\s*\\([^)]*,\\s*[\"'](?:eval|exec|compile)[\"']";
    /** The command {@code eval} where a shell reads a command: at the start of a line or behind what ends one. */
    private static final String SHELL = "(?:^|[;&|({`]|\\b(?:then|do|else|run:))\\s*(?:(?:builtin|command)\\s+)?eval(?=\\s)";
    private static final String POWERSHELL = "(?i:\\bInvoke-Expression\\b|(?<![\\w.$-])iex(?![\\w.-])"
            + "|\\[scriptblock]\\s*::\\s*Create\\b)";

    private static final Pattern IN_JAVA = Pattern.compile(SCRIPT + "|" + JVM);
    private static final Pattern IN_PAGE = Pattern.compile(SCRIPT);
    /** In a script of Node a bare {@code exec} is the one of child_process; {@code pattern.exec} is that of a RegExp. */
    private static final Pattern IN_NODE = Pattern.compile(SCRIPT + "|(?<![.\\w$])exec\\s*\\(");
    private static final Pattern IN_PYTHON = Pattern.compile(PYTHON);
    private static final Pattern IN_GRADLE = Pattern.compile(JVM);
    private static final Pattern IN_SHELL = Pattern.compile(SHELL);
    private static final Pattern IN_POWERSHELL = Pattern.compile(POWERSHELL);
    private static final Pattern IN_WORKFLOW = Pattern.compile(SHELL + "|" + POWERSHELL);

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
        return patternOf(file).isPresent();
    }

    /** The rule of a file by its name; a file that is no script has none. */
    private static Optional<Pattern> patternOf(Path file) {
        String name = file.getFileName().toString();
        Path parent = file.getParent();
        if (parent != null && parent.endsWith(".githooks")) {
            return Optional.of(IN_SHELL);
        }
        return Optional.ofNullable(switch (name.substring(name.lastIndexOf('.') + 1)) {
            case "java" -> IN_JAVA;
            case "html" -> IN_PAGE;
            case "js", "mjs", "cjs", "jsx", "ts", "mts", "cts", "tsx" -> IN_NODE;
            case "py" -> IN_PYTHON;
            case "gradle", "kts", "groovy" -> IN_GRADLE;
            case "sh" -> IN_SHELL;
            case "ps1", "psm1", "cmd", "bat" -> IN_POWERSHELL;
            case "yml", "yaml" -> IN_WORKFLOW;
            default -> null;
        });
    }

    private static List<String> placesIn(Path folder, Path file) {
        List<String> found = new ArrayList<>();
        Pattern pattern = patternOf(file).orElseThrow();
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
    @DisplayName("the rule finds document.write, every way to run a text as code in scripts, the JVM, Python, shells, "
            + "PowerShell and workflows, and not a method of the same name, a word that only holds one, a timer given a function, a program run "
            + "without a shell or a folder of a build")
    void theRuleFindsEveryForm(@TempDir Path folder) throws IOException {
        Files.writeString(folder.resolve("Page.java"), """
                class Page {
                    String list = "<script>document.write(window.t.html());</script>";
                    String run = "eval (text)";
                    String made = "new Function('a', text)";
                    String later = "setTimeout('go()', 10)";
                    String fine = "setTimeout(() => go(), 10); pattern.exec(text); window.evaluate(text)";
                    Object engine = new ScriptEngineManager();
                    Object shell = new GroovyShell();
                    Object spel = new SpelExpressionParser();
                    Object also = Function.identity();
                }
                """);
        Files.writeString(folder.resolve("page.mjs"), "document . writeln(x);\n");
        Files.writeString(folder.resolve("run.js"), """
                execSync('npm ci');
                spawnSync(node, args, { shell: true });
                spawnSync(node, args, { shell: false });
                """);
        Files.writeString(folder.resolve("tool.py"), """
                value = ast.literal_eval(node)
                exec(text)
                result = eval(text)
                code = compile(text, "f", "exec")
                run = getattr(builtins, "eval")
                builtins.exec(text)
                compiled = re.compile(text)
                """);
        Files.writeString(folder.resolve("vm.cjs"), """
                (0, eval)("1+1");
                globalThis.eval(text);
                globalThis["eval"](text);
                Function("return 1")();
                const made = new AsyncFunction(text);
                vm.runInNewContext(text);
                new vm.Script(text);
                child_process.exec(text);
                require('node:child_process').exec(text);
                const { runInThisContext } = require('node:vm');
                exec(text);
                const compiled = pattern.exec(text); window.evaluate(text); const isAsyncFunction = evaluate;
                """);
        Files.writeString(folder.resolve("work.ps1"), "Invoke-Expression $x\niex $x\n[scriptblock]::Create($x)\n");
        Files.writeString(folder.resolve("work.sh"), """
                eval "$cmd"
                if x; then eval "$y"; fi
                node --eval x
                # evaluate the result
                """);
        Files.writeString(folder.resolve("yaml.yml"), "  run: eval \"$X\"\n  - name: evaluate\n");
        Files.writeString(folder.resolve("zz.gradle"), "Eval.me(x)\n");
        Files.createDirectories(folder.resolve("node_modules/lib"));
        Files.writeString(folder.resolve("node_modules/lib/index.js"), "eval(text);\n");

        assertThat(places(folder)).containsExactly(
                "Page.java:2: String list = \"<script>document.write(window.t.html());</script>\";",
                "Page.java:3: String run = \"eval (text)\";",
                "Page.java:4: String made = \"new Function('a', text)\";",
                "Page.java:5: String later = \"setTimeout('go()', 10)\";",
                "Page.java:7: Object engine = new ScriptEngineManager();",
                "Page.java:8: Object shell = new GroovyShell();",
                "Page.java:9: Object spel = new SpelExpressionParser();",
                "page.mjs:1: document . writeln(x);",
                "run.js:1: execSync('npm ci');",
                "run.js:2: spawnSync(node, args, { shell: true });",
                "tool.py:2: exec(text)",
                "tool.py:3: result = eval(text)",
                "tool.py:4: code = compile(text, \"f\", \"exec\")",
                "tool.py:5: run = getattr(builtins, \"eval\")",
                "tool.py:6: builtins.exec(text)",
                "vm.cjs:1: (0, eval)(\"1+1\");",
                "vm.cjs:2: globalThis.eval(text);",
                "vm.cjs:3: globalThis[\"eval\"](text);",
                "vm.cjs:4: Function(\"return 1\")();",
                "vm.cjs:5: const made = new AsyncFunction(text);",
                "vm.cjs:6: vm.runInNewContext(text);",
                "vm.cjs:7: new vm.Script(text);",
                "vm.cjs:8: child_process.exec(text);",
                "vm.cjs:9: require('node:child_process').exec(text);",
                "vm.cjs:10: const { runInThisContext } = require('node:vm');",
                "vm.cjs:11: exec(text);",
                "work.ps1:1: Invoke-Expression $x",
                "work.ps1:2: iex $x",
                "work.ps1:3: [scriptblock]::Create($x)",
                "work.sh:1: eval \"$cmd\"",
                "work.sh:2: if x; then eval \"$y\"; fi",
                "yaml.yml:1: run: eval \"$X\"",
                "zz.gradle:1: Eval.me(x)");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8627")
    @Test
    @DisplayName("the rule reads a script of every extension of JavaScript and TypeScript, with or without markup in it")
    void theRuleReadsEveryKindOfScript(@TempDir Path folder) throws IOException {
        List<String> extensions = List.of("cjs", "cts", "js", "jsx", "mjs", "mts", "ts", "tsx");
        for (String extension : extensions) {
            Files.writeString(folder.resolve("run." + extension), "eval(text);\n");
        }

        assertThat(places(folder)).containsExactlyElementsOf(
                extensions.stream().map(extension -> "run." + extension + ":1: eval(text);").toList());
    }
}
