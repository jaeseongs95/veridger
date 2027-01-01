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
import java.util.regex.MatchResult;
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
 * outside every review of the code it becomes, and in a page it runs with the rights of the console. A file is read as one
 * text, so that what is split over lines is found too. The third-party files that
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
     * the constructor of any value, called or kept for a later call; and {@code eval} or {@code Function} handed on as a value,
     * also taken out of the global object by its name. A dot reaches every property
     * that a script names on purpose, so brackets on the two objects are left only to a number and to deleting.
     */
    private static final String SCRIPT = "\\bdocument\\s*\\??\\.\\s*write(?:ln)?\\s*(?:\\?\\.)?\\s*\\(|(?<![.\\w])eval\\s*(?:\\?\\.)?\\s*\\(|,\\s*eval\\s*\\)"
            + "|\\b(?:globalThis|window|self|global)\\s*\\??\\.\\s*(?:eval|Function)\\b"
            + "|(?<!delete )\\b(?:globalThis|window|self|global|document)\\s*(?:\\?\\.)?\\s*\\[(?!\\s*\\d)"
            + "|[\\w$\\])}]\\s*(?:\\?\\.)?\\s*\\[\\s*[\"'`](?:eval|Function|constructor|write|writeln)[\"'`]\\s*]"
            + "|(?<![.\\w$])Function\\s*(?:\\?\\.)?\\s*\\(|\\b(?:Async|Generator|AsyncGenerator)Function\\b"
            + "|\\.\\s*constructor\\s*(?:\\?\\.\\s*)?(?:\\(|\\.\\s*(?:call|apply|bind)\\s*\\()"
            + "|[)\\]}]\\s*\\.\\s*constructor\\b(?!\\s*(?:\\.\\s*[\\w$]|[=!]=))"
            + "|\\bFunction\\s*(?:\\.\\s*prototype\\s*)?\\.\\s*constructor\\b"
            + "|(?<![=!<>])=\\s*[\\w$]+(?:\\??\\.[\\w$]+)*\\??\\.constructor[ \\t]*(?=[;,)]|$)"
            // taken out of any value by its own name
            + "|(?:\\b(?:const|let|var)\\s*|\\(\\s*)\\{(?:[^{}=]*,)?\\s*constructor\\s*(?:,[^{}=]*)?}\\s*=(?!=)"
            + "|\\bconstructor\\s*:\\s*[\\w$]+\\s*(?:,[^{}=]*)?}\\s*=(?!=)"
            + "|(?<![.\\w$])(?:eval|Function)\\s*(?::\\s*[\\w$]+\\s*)?(?:,[^{}=]*)?}\\s*=\\s*(?:globalThis|window|self|global)\\b"
            + "|\\bReflect\\s*\\.\\s*(?:apply|construct)\\s*\\(\\s*(?:eval|Function)\\b"
            // unless the name is written out, and is not one that runs a text
            + "|\\bReflect\\s*\\.\\s*get\\s*\\(\\s*(?:globalThis|window|self|global|document)\\b"
            + "(?!\\s*,\\s*[\"'](?!(?:eval|Function)[\"'])\\w+[\"']\\s*[,)])"
            + "|[(,=\\[?:]\\s*eval\\s*(?=[,)\\];?:]|$)"
            + "|\\bset(?:Timeout|Interval)\\s*(?:\\?\\.)?\\s*\\(\\s*[\"'`]"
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
            // any name picked out of the built-ins by a text, which can be put together while the code runs
            + "|\\bgetattr\\s*\\(\\s*(?:builtins|__builtins__)\\b"
            + "|\\[\\s*[\"'](?:eval|exec|compile)[\"']\\s*]"
            + "|\\b(?:__import__|import_module)\\s*\\(\\s*[\"']builtins[\"']";
    /** The command {@code eval} where a shell reads a command: at the start of a line or behind what ends one. */
    private static final String SHELL = "(?:^|[;&|({`]|\\b(?:then|do|else|run:))[ \\t]*(?:(?:builtin|command)[ \\t]+)?eval(?=[ \\t])";
    private static final String POWERSHELL = "(?i:\\bInvoke-Expression\\b|(?<![\\w.$-])iex(?![\\w.-])"
            + "|\\[scriptblock]\\s*::\\s*Create\\b)";

    private static final Pattern IN_JAVA = lineAware(SCRIPT + "|" + JVM);
    private static final Pattern IN_PAGE = lineAware(SCRIPT + "|" + FUNCTION_AS_A_VALUE);
    /** In a script of Node a bare {@code exec} is the one of child_process; {@code pattern.exec} is that of a RegExp. */
    private static final String NODE = SCRIPT + "|" + FUNCTION_AS_A_VALUE + "|(?<![.\\w$])exec\\s*\\(";
    private static final Pattern IN_NODE = lineAware(NODE);
    private static final Pattern IN_PYTHON = lineAware(PYTHON);
    private static final Pattern IN_GRADLE = lineAware(JVM);
    private static final Pattern IN_SHELL = lineAware(SHELL);
    private static final Pattern IN_POWERSHELL = lineAware(POWERSHELL);
    /** A step of a workflow runs a shell, and a shell runs a script of Python or Node that the step itself holds. */
    private static final Pattern IN_WORKFLOW = lineAware(SHELL + "|" + POWERSHELL + "|" + PYTHON + "|" + NODE);

    /** A pattern that is looked for in a whole file, where {@code ^} and {@code $} still mean the ends of a line. */
    private static Pattern lineAware(String pattern) {
        return Pattern.compile(pattern, Pattern.MULTILINE);
    }

    /** The places in the files under the folder, as {@code path:line: text}; the samples of this rule are no such place. */
    static List<String> places(Path folder) {
        Path samples = Path.of("ledger-arch-checks/src/test/java/org/veridger/archchecks/DynamicCodeRulesTest.java");
        List<String> found = new ArrayList<>();
        for (Path file : RepositoryFiles.under(folder, NOT_SOURCES)) {
            if (sourceOfTheRepository(folder, file) && !folder.relativize(file).equals(samples)) {
                found.addAll(placesIn(folder, file));
            }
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
        Pattern pattern = patternOf(file).orElseThrow();
        try {
            List<String> lines = Files.readAllLines(file);
            String text = String.join("\n", lines);
            String path = folder.relativize(file).toString().replace('\\', '/');
            return IntStream.concat(pattern.matcher(text).results().mapToInt(MatchResult::start), scriptsMade(pattern, text))
                    .map(at -> lineAt(text, at)).sorted().distinct()
                    .mapToObj(no -> path + ":" + (no + 1) + ": " + lines.get(no).strip()).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(file.toString(), e);
        }
    }

    /** The number, from zero, of the line with the first character at or behind {@code at} that is no blank. */
    private static int lineAt(String text, int at) {
        int first = at;
        while (first < text.length() - 1 && Character.isWhitespace(text.charAt(first))) {
            first++;
        }
        return (int) text.substring(0, first).chars().filter(c -> c == '\n').count();
    }

    /** Where code of a page or of Node makes a script element that can run. */
    private static IntStream scriptsMade(Pattern pattern, String text) {
        if (pattern != IN_JAVA && pattern != IN_PAGE && pattern != IN_NODE) {
            return IntStream.empty();
        }
        return SCRIPT_ELEMENT.matcher(text).results().filter(element -> !carriesDataOnly(text, element))
                .mapToInt(MatchResult::start);
    }

    /** Whether the next line does nothing but set the type of the element to JSON: such an element only carries data. */
    private static boolean carriesDataOnly(String text, MatchResult element) {
        String name = keptUnder(text, element.start());
        int next = text.indexOf('\n', element.end()) + 1;
        if (name == null || next == 0) {
            return false;
        }
        int end = text.indexOf('\n', next);
        return text.substring(next, end < 0 ? text.length() : end)
                .matches("\\s*" + name + "\\.type\\s*=\\s*([\"'])application/(?:ld\\+)?json\\1\\s*;?\\s*(?://.*)?");
    }

    /**
     * The name that a value is kept under when the call at {@code at} is the right side of an assignment, as {@code name} in
     * {@code name = document.createElement(...)}, or null.
     */
    private static @Nullable String keptUnder(String text, int at) {
        int i = at;
        while (i > 0 && (isWordCharacter(text.charAt(i - 1)) || text.charAt(i - 1) == '.')) {
            i--;
        }
        i = beforeSpace(text, i);
        if (i == 0 || text.charAt(i - 1) != '=') {
            return null;
        }
        i = beforeSpace(text, i - 1);
        int end = i;
        while (i > 0 && isWordCharacter(text.charAt(i - 1))) {
            i--;
        }
        return i == end ? null : text.substring(i, end);
    }

    /** Where the space that ends before {@code at} begins; {@code at} itself when no space is there. */
    private static int beforeSpace(String text, int at) {
        int i = at;
        while (i > 0 && Character.isWhitespace(text.charAt(i - 1))) {
            i--;
        }
        return i;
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
                "await import(`data:text/javascript,${text}`);",
                "const { eval: run } = globalThis;",
                "const { Function: Made, JSON } = window;",
                "const { constructor: Made } = value;",
                "const C = (() => {}).constructor;",
                "const D = Function.prototype.constructor;",
                "const E = handler.constructor;",
                "const F = value?.constructor;",
                "const G = value?.inner.constructor;",
                "const { constructor } = fn;",
                "let { name, constructor, } = fn;",
                "({ constructor } = fn);",
                "Reflect.get(globalThis, 'ev' + 'al')(text);",
                "setTimeout?.('go()', 0);");
        Files.write(folder.resolve("around.mjs"), around);
        List<String> python = List.of(
                "__import__('builtins').__dict__['eval'](text)",
                "importlib.import_module(\"builtins\")",
                "table['exec'](text)",
                "getattr(builtins, 'ev' + 'al')(text)");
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
                const { name } = value?.constructor.prototype;
                const made = value?.constructor === Object;
                await import("./page.js");
                Reflect.apply(veridgerCase, null, []);
                document.body.append(box);
                if (value.constructor === Object) { keep(value); }
                const label = make().constructor.name;
                Child.prototype.constructor = Child;
                setTimeout?.(() => go(), 0);
                Reflect.get(window, "setTimeout");
                """);
        Files.writeString(folder.resolve("fine.py"), "names = frozenset({\"eval\", \"exec\"})\n");
        // no extension, so no script, whatever the name says
        Files.writeString(folder.resolve("js"), "eval(text);\n");

        assertThat(places(folder)).containsExactlyInAnyOrderElementsOf(Stream.of(
                        numbered("around.mjs", around), numbered("around.py", python), numbered("Around.java", java))
                .flatMap(List::stream).toList());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8869")
    @Test
    @DisplayName("the rule finds a call that is split over lines, an inline script of Python or Node in a workflow, and a script "
            + "element whose type the next line does not only set to JSON")
    void theRuleReadsAFileAsOneText(@TempDir Path folder) throws IOException {
        Files.writeString(folder.resolve("split.mjs"), """
                eval
                (text);
                const made = document.createElement(
                'script'
                );
                const box = document.createElement("script");
                box.type = "application/json"; box.type = "text/javascript"; box.text = text;
                const data = document.createElement("script");
                data.type = 'application/ld+json'; // read by search engines
                """);
        Files.writeString(folder.resolve("split.py"), "result = eval\n(text)\n");
        Files.writeString(folder.resolve("steps.yaml"), """
                - run: python3 -c "eval(input())"
                - run: node -e "new Function(process.argv[1])()"
                - run: |

                    eval "$X"
                """);

        assertThat(places(folder)).containsExactlyInAnyOrder(
                "split.mjs:1: eval",
                "split.mjs:3: const made = document.createElement(",
                "split.mjs:6: const box = document.createElement(\"script\");",
                "split.py:1: result = eval",
                "steps.yaml:1: - run: python3 -c \"eval(input())\"",
                "steps.yaml:2: - run: node -e \"new Function(process.argv[1])()\"",
                "steps.yaml:5: eval \"$X\"");
    }

    private static List<String> numbered(String file, List<String> lines) {
        return IntStream.range(0, lines.size()).mapToObj(no -> file + ":" + (no + 1) + ": " + lines.get(no)).toList();
    }
}
