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
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * No source of the repository, product or test, runs text as code, also not by a way around the names that do it: a page that writes markup into itself while it is parsed,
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
    /**
     * Code of a page or of Node, also as a text in a Java test that a browser runs. Beside the names themselves it finds the
     * ways around them: a property of the global object or of the document that brackets pick, whose name can be put together
     * while the code runs; a dangerous name between brackets on any object; the function that makes functions reached through
     * the constructor of any value; and {@code eval} or {@code Function} handed on as a value. A dot reaches every property
     * that a script names on purpose, so brackets on the two objects are left only to a number and to deleting.
     */
    private static final String SCRIPT = "\\bdocument\\s*\\??\\.\\s*write(?:ln)?\\s*(?:\\?\\.)?\\s*\\(|(?<![.\\w])eval\\s*(?:\\?\\.)?\\s*\\(|,\\s*eval\\s*\\)"
            + "|\\b(?:globalThis|window|self|global)\\s*\\??\\.\\s*(?:eval|Function)\\b"
            + "|(?<!delete )\\b(?:globalThis|window|self|global|document)\\s*(?:\\?\\.)?\\s*\\[(?!\\s*\\d)"
            + "|[\\w$\\])}]\\s*(?:\\?\\.)?\\s*\\[\\s*[\"'`](?:eval|Function|constructor|write|writeln)[\"'`]\\s*]"
            + "|(?<![.\\w$])Function\\s*(?:\\?\\.)?\\s*\\(|\\b(?:Async|Generator|AsyncGenerator)Function\\b"
            + "|\\.\\s*constructor\\s*(?:\\?\\.\\s*)?(?:\\(|\\.\\s*(?:call|apply|bind)\\s*\\()"
            + "|\\bReflect\\s*\\.\\s*(?:apply|construct)\\s*\\(\\s*(?:eval|Function)\\b"
            + "|[(,=\\[?:]\\s*eval\\s*(?=[,)\\];?:]|$)"
            + "|\\bset(?:Timeout|Interval)\\s*\\(\\s*[\"'`]"
            + "|\\bvm\\s*\\.\\s*(?:runInContext|runInNewContext|runInThisContext|compileFunction|Script|SourceTextModule)\\b"
            + "|\\b(?:require\\s*\\(\\s*|from\\s+|import\\s*\\(\\s*)[\"'`](?:node:)?vm[\"'`]"
            // a module whose source is the address itself
            + "|\\bimport\\s*\\(\\s*[\"'`](?:data|blob):"
            // a command line that a shell reads: child_process runs a program with its arguments instead
            + "|\\bexecSync\\s*\\(|\\bshell\\s*:\\s*true\\b"
            + "|(?:\\bchild_process\\b[\"'`]?(?:\\s*\\))?|\\b(?:childProcess|cp))\\s*\\.\\s*exec\\s*\\(";
    /** {@code Function} handed on as a value; in Java the same words are the cast to the interface of that name. */
    private static final String FUNCTION_AS_A_VALUE = "[(,=\\[?:]\\s*Function\\s*(?=[,)\\];?:]|$)";
    /**
     * A script element that code makes. The pattern starts with the name of the method, so that it is looked for as a text and
     * never tried at every place of a line; the name that the element is kept under is read back from there by
     * {@link #keptUnder}.
     */
    private static final Pattern SCRIPT_ELEMENT = Pattern.compile(
            "(?<!\\w)createElement(?:NS)?\\s*+\\((?:[^)\"'`]++|[\"'`](?!script[\"'`])[^\"'`]*+[\"'`])*+[\"'`]script[\"'`]");
    /** The evaluators of the JVM. */
    private static final String JVM = "\\b(?:ScriptEngineManager|GroovyShell|GroovyClassLoader|GroovyScriptEngine"
            + "|SpelExpressionParser|Ognl|OgnlContext|MVEL|JexlEngine|JexlBuilder)\\b|\\bEval\\s*\\.\\s*(?:me|x|xy|xyz)\\s*\\(";
    /**
     * The built-ins of Python that run a text; a method of the same name, such as {@code re.compile}, is another thing. They are
     * found by their names, also picked out of a mapping or out of the module of the built-ins that is imported for it.
     */
    private static final String PYTHON = "(?<![.\\w])(?:eval|exec|compile)\\s*\\("
            + "|\\b(?:builtins|__builtins__)\\s*\\.\\s*(?:eval|exec|compile)\\b"
            + "|\\bgetattr\\s*\\([^)]*,\\s*[\"'](?:eval|exec|compile)[\"']"
            + "|\\[\\s*[\"'](?:eval|exec|compile)[\"']\\s*]"
            + "|\\b(?:__import__|import_module)\\s*\\(\\s*[\"']builtins[\"']";
    /** The command {@code eval} where a shell reads a command: at the start of a line or behind what ends one. */
    private static final String SHELL = "(?:^|[;&|({`]|\\b(?:then|do|else|run:))\\s*(?:(?:builtin|command)\\s+)?eval(?=\\s)";
    private static final String POWERSHELL = "(?i:\\bInvoke-Expression\\b|(?<![\\w.$-])iex(?![\\w.-])"
            + "|\\[scriptblock]\\s*::\\s*Create\\b)";

    private static final Pattern IN_JAVA = Pattern.compile(SCRIPT + "|" + JVM);
    private static final Pattern IN_PAGE = Pattern.compile(SCRIPT + "|" + FUNCTION_AS_A_VALUE);
    /** In a script of Node a bare {@code exec} is the one of child_process; {@code pattern.exec} is that of a RegExp. */
    private static final Pattern IN_NODE = Pattern.compile(SCRIPT + "|" + FUNCTION_AS_A_VALUE + "|(?<![.\\w$])exec\\s*\\(");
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
        int dot = name.lastIndexOf('.');
        // a name without a dot has no extension: a file called "sh" or "js" is not a script for that
        return Optional.ofNullable(dot < 0 ? null : switch (name.substring(dot + 1)) {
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
                if (pattern.matcher(lines.get(no)).find() || makesScript(pattern, lines, no)) {
                    found.add(folder.relativize(file).toString().replace('\\', '/') + ":" + (no + 1) + ": " + lines.get(no).strip());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(file.toString(), e);
        }
        return found;
    }

    /**
     * Whether the line makes a script element that can run: one whose type the next line sets to JSON only carries data.
     */
    private static boolean makesScript(Pattern pattern, List<String> lines, int no) {
        if (pattern != IN_JAVA && pattern != IN_PAGE && pattern != IN_NODE) {
            return false;
        }
        Matcher element = SCRIPT_ELEMENT.matcher(lines.get(no));
        if (!element.find()) {
            return false;
        }
        String name = keptUnder(lines.get(no), element.start());
        return name == null || no + 1 >= lines.size() || !lines.get(no + 1)
                .matches("\\s*" + name + "\\.type\\s*=\\s*[\"']application/(?:ld\\+)?json[\"'].*");
    }

    /**
     * The name that a value is kept under when the call at {@code at} is the right side of an assignment, as {@code name} in
     * {@code name = document.createElement(...)}, or null.
     */
    private static @Nullable String keptUnder(String line, int at) {
        int i = at;
        while (i > 0 && (isWordCharacter(line.charAt(i - 1)) || line.charAt(i - 1) == '.')) {
            i--;
        }
        while (i > 0 && Character.isWhitespace(line.charAt(i - 1))) {
            i--;
        }
        if (i == 0 || line.charAt(i - 1) != '=') {
            return null;
        }
        i--;
        while (i > 0 && Character.isWhitespace(line.charAt(i - 1))) {
            i--;
        }
        int end = i;
        while (i > 0 && isWordCharacter(line.charAt(i - 1))) {
            i--;
        }
        return i == end ? null : line.substring(i, end);
    }

    /** A character of a word as a pattern reads it: an ASCII letter or digit, or the underscore. */
    private static boolean isWordCharacter(char c) {
        return c == '_' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8701")
    @Test
    @DisplayName("the rule finds the ways around the names of what runs a text, and not the harmless code that looks like them")
    void theRuleFindsTheWaysAround(@TempDir Path folder) throws IOException {
        List<String> around = List.of(
                "globalThis['ev' + 'al'](text);",
                "globalThis['Function'](text)();",
                "eval?.(text);",
                "Reflect.construct(Function, [text]);",
                "Reflect.apply(eval, null, [text]);",
                "(() => {}).constructor(text)();",
                "await import('node:vm');",
                "document['write'](text);",
                "const made = document.createElement('script');",
                "window?.[name](text);",
                "const run = eval;",
                "[].filter['constructor'](text)();",
                "queue.map(Function);",
                "await import(`data:text/javascript,${text}`);");
        Files.write(folder.resolve("around.mjs"), around);
        List<String> python = List.of(
                "__import__('builtins').__dict__['eval'](text)",
                "importlib.import_module(\"builtins\")",
                "table['exec'](text)");
        Files.write(folder.resolve("around.py"), python);
        List<String> java = List.of(
                "Object a = Ognl.getValue(text, root);",
                "Object b = MVEL.eval(text);",
                "Object c = new JexlEngine();");
        Files.write(folder.resolve("Around.java"), java);
        Files.writeString(folder.resolve("fine.ts"), """
                delete globalThis[name];
                const size = window[0];
                const data = document.createElement("script");
                data.type = "application/json";
                const box = document.createElement("div");
                const kinds = ["write", "eval"];
                class A { constructor(x) {} }
                await import("./page.js");
                Reflect.apply(veridgerCase, null, []);
                document.body.append(box);
                """);
        Files.writeString(folder.resolve("fine.py"), "names = frozenset({\"eval\", \"exec\"})\n");
        // no extension, so no script, whatever the name says
        Files.writeString(folder.resolve("js"), "eval(text);\n");

        assertThat(places(folder)).containsExactlyInAnyOrderElementsOf(Stream.of(
                        numbered("around.mjs", around), numbered("around.py", python), numbered("Around.java", java))
                .flatMap(List::stream).toList());
    }

    private static List<String> numbered(String file, List<String> lines) {
        return IntStream.range(0, lines.size()).mapToObj(no -> file + ":" + (no + 1) + ": " + lines.get(no)).toList();
    }
}
