// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ConflictCode;

/**
 * The rows of the catalogue that read the files of the repository: what the tree no longer holds (ARC-026, M1X-004, MIG-034) and
 * what the build settings and the guides say about the speed and the limits of the build (BLD-CC-01, BLD-CC-03, BLD-LIM-01,
 * BLD-DOC-01). The files are read as text from the root of the repository.
 */
@VeridgerKind("UNIT")
class RepositoryTreeRowsTest {

    private static final Path ROOT = BuildScriptRulesTest.repoRoot();
    private static final Set<String> SKIPPED_DIRECTORIES = Set.of(".git", ".gradle", ".idea", ".kotlin", ".venv",
            "__pycache__", "build", "node_modules");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern CODE_SPAN = Pattern.compile("`([^`]+)`");

    private static String read(Path file) {
        assertThat(file).as("%s exists", file).isRegularFile();
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(String relative) {
        return read(ROOT.resolve(relative));
    }

    /** Every regular file below the directory, without the folders that a build or a tool makes; none when it is not there. */
    private static List<Path> filesUnder(Path directory) {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        List<Path> files = new ArrayList<>();
        try (Stream<Path> children = Files.list(directory)) {
            for (Path child : children.sorted().toList()) {
                if (Files.isDirectory(child)) {
                    if (!SKIPPED_DIRECTORIES.contains(child.getFileName().toString())) {
                        files.addAll(filesUnder(child));
                    }
                } else if (Files.isRegularFile(child)) {
                    files.add(child);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return files;
    }

    private static String relative(Path file) {
        return ROOT.relativize(file).toString().replace('\\', '/');
    }

    /** The directories of the modules: the children of the root that have a build script. */
    private static List<Path> modules() {
        try (Stream<Path> children = Files.list(ROOT)) {
            return children.filter(child -> Files.isRegularFile(child.resolve("build.gradle.kts"))).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<Path> mainFiles(Path module) {
        return filesUnder(module.resolve("src").resolve("main"));
    }

    // ---- ARC-026 -------------------------------------------------------------------------------------------------------

    private static final Pattern RETIRED_RUNTIME = Pattern.compile("(?i)\\b(node|nodejs|npm|npx|dbhub)\\b");
    private static final String REPOSITORY_CHECKS_WORKFLOW = ".github/workflows/repository-checks.yml";
    private static final Set<String> ALLOWED_JS_ADAPTER_CI_LINES = Set.of(
            "- name: Set up Node.js",
            "node-version: \"22\"",
            "run: node adapters/js/test_adapters.js",
            "node adapters/js/test_adapters.js");
    private static final Pattern ALLOWED_SETUP_NODE_ACTION = Pattern.compile(
            "^uses: actions/setup-node@[0-9a-f]{40} # v\\d+\\.\\d+\\.\\d+$");

    /** Returns the first retired runtime match in {@code script}, excluding only the pinned JS adapter test lines in repository-checks.yml. */
    static Optional<String> retiredRuntimeViolation(String script, String text) {
        boolean allowJsAdapterCi = REPOSITORY_CHECKS_WORKFLOW.equals(script);
        for (String line : text.lines().toList()) {
            String stripped = line.strip();
            if (allowJsAdapterCi && (ALLOWED_JS_ADAPTER_CI_LINES.contains(stripped)
                    || ALLOWED_SETUP_NODE_ACTION.matcher(stripped).matches())) {
                continue;
            }
            Matcher matcher = RETIRED_RUNTIME.matcher(line);
            if (matcher.find()) {
                return Optional.of(script + " names '" + matcher.group() + "'");
            }
        }
        return Optional.empty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6034")
    @Test
    @DisplayName("ARC-026: the tree holds no *.mjs file and none of the removed 1.x paths, and no script, unit text or build file runs node, npm or dbhub")
    void theOneXToolchainIsGoneFromTheTree() {
        List<String> scripts = new ArrayList<>();
        filesUnder(ROOT.resolve("deploy")).forEach(file -> scripts.add(relative(file)));
        filesUnder(ROOT.resolve(".github")).forEach(file -> scripts.add(relative(file)));
        filesUnder(ROOT.resolve("ledger-cli/src/main/java/org/veridger/cli/deploy")).forEach(file -> scripts.add(relative(file)));
        scripts.add("gradle.properties");
        scripts.add("gradle/libs.versions.toml");
        filesUnder(ROOT).stream().map(RepositoryTreeRowsTest::relative).filter(name -> name.endsWith(".kts"))
                .forEach(scripts::add);

        List<String> problems = new ArrayList<>();
        for (String script : new LinkedHashSet<>(scripts)) {
            if (script.endsWith(".py") || script.endsWith(".pyc") || script.endsWith(".pyo")) {
                continue;
            }
            retiredRuntimeViolation(script, read(script)).ifPresent(problems::add);
        }

        assertThat(filesUnder(ROOT).stream().map(RepositoryTreeRowsTest::relative).filter(name -> name.endsWith(".mjs")))
                .as("no *.mjs file").isEmpty();
        assertThat(ROOT.resolve("mcp/dbhub.toml")).as("mcp/dbhub.toml of 1.x").doesNotExist();
        assertThat(ROOT.resolve("deploy/render-tools.sh")).doesNotExist();
        assertThat(filesUnder(ROOT.resolve("web"))).as("web/").isEmpty();
        assertThat(filesUnder(ROOT.resolve("sql")).stream().map(RepositoryTreeRowsTest::relative)
                .filter(name -> name.endsWith(".sql"))).as("sql/*.sql of 1.x").isEmpty();
        assertThat(filesUnder(ROOT.resolve("tests")).stream().map(RepositoryTreeRowsTest::relative)
                .filter(name -> name.endsWith(".mjs") || name.endsWith(".sh"))).as("tests/*.mjs and tests/*.sh of 1.x").isEmpty();
        assertThat(scripts).as("the scan found the scripts, the unit texts and the build files").contains("deploy/install.sh",
                "deploy/install.cmd", "build.gradle.kts", "ledger-cli/src/main/java/org/veridger/cli/deploy/SystemdUnits.java");
        assertThat(problems).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7022")
    @Test
    @DisplayName("ARC-026: only the pinned JS adapter test lines in repository-checks.yml are allowed; npm, unpinned setup-node, other node calls, and other files are rejected")
    void retiredRuntimeScanAllowsOnlyPinnedJsAdapterCiLines() {
        String allowed = """
                      - name: Set up Node.js
                        uses: actions/setup-node@2028fbc5c25fe9cf00d9f06a71cc4710d4507903 # v6.0.0
                        with:
                          node-version: "22"
                          package-manager-cache: false
                      - name: Run JS adapter regression tests
                        run: node adapters/js/test_adapters.js
                        node adapters/js/test_adapters.js
                """;
        assertThat(retiredRuntimeViolation(REPOSITORY_CHECKS_WORKFLOW, allowed)).isEmpty();
        assertThat(retiredRuntimeViolation(".github/workflows/main-checks.yml", allowed))
                .hasValueSatisfying(value -> assertThat(value).contains("names 'Node'"));
        assertThat(retiredRuntimeViolation(REPOSITORY_CHECKS_WORKFLOW, "uses: actions/setup-node@v6"))
                .hasValueSatisfying(value -> assertThat(value).contains("names 'node'"));
        assertThat(retiredRuntimeViolation(REPOSITORY_CHECKS_WORKFLOW, "run: npm ci"))
                .hasValueSatisfying(value -> assertThat(value).contains("names 'npm'"));
        assertThat(retiredRuntimeViolation(REPOSITORY_CHECKS_WORKFLOW, "run: node other.js"))
                .hasValueSatisfying(value -> assertThat(value).contains("names 'node'"));
    }

    // ---- M1X-004 -------------------------------------------------------------------------------------------------------

    private static final Pattern ORIGIN_COLUMN = Pattern.compile("(?i)\\borigin\\b");

    private static Set<String> keysOf(String resource) {
        String text = read(ROOT.resolve("ledger-domain/src/main/resources/messages").resolve(resource));
        Set<String> keys = new LinkedHashSet<>();
        text.lines().filter(line -> line.contains("=") && !line.startsWith("#"))
                .forEach(line -> keys.add(line.substring(0, line.indexOf('=')).strip()));
        return keys;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6035")
    @Test
    @DisplayName("M1X-004: the body has no REQUEST_ID_LEGACY (no constant, no message in either language, no mention anywhere in a main source), no ReceiptOrigin, and V2__history_and_receipts.sql has no column origin and no legacy_ref")
    void theOneXReceiptsAreGoneFromTheBody() {
        assertThat(Arrays.stream(ConflictCode.values()).map(Enum::name)).doesNotContain("REQUEST_ID_LEGACY");
        assertThat(keysOf("ledger-errors.properties")).doesNotContain("error.REQUEST_ID_LEGACY");
        assertThat(keysOf("ledger-errors_ko.properties")).doesNotContain("error.REQUEST_ID_LEGACY");
        assertThat(keysOf("ledger-errors.properties")).as("the scan reads the bundle").contains("error.OPERATION_CONFLICT");

        List<String> mentions = new ArrayList<>();
        for (Path module : modules()) {
            for (Path file : mainFiles(module)) {
                String name = file.getFileName().toString();
                if (name.endsWith(".java") || name.endsWith(".properties") || name.endsWith(".sql")
                        || name.endsWith(".yaml") || name.endsWith(".yml") || name.endsWith(".html")) {
                    String text = read(file);
                    if (text.contains("REQUEST_ID_LEGACY")) {
                        mentions.add(relative(file) + " names REQUEST_ID_LEGACY");
                    }
                    if (text.contains("ReceiptOrigin") || name.startsWith("ReceiptOrigin")) {
                        mentions.add(relative(file) + " names ReceiptOrigin");
                    }
                }
            }
        }
        assertThat(mentions).isEmpty();

        String v2 = read("ledger-database/src/main/resources/db/V2__history_and_receipts.sql");
        assertThat(v2).contains("CREATE TABLE request_receipt");
        assertThat(ORIGIN_COLUMN.matcher(v2).find()).as("a column origin in V2").isFalse();
        assertThat(v2).doesNotContain("legacy_ref");
    }

    // ---- BLD-CC-01 -----------------------------------------------------------------------------------------------------

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6036")
    @Test
    @DisplayName("BLD-CC-01: gradle.properties sets org.gradle.configuration-cache=true, org.gradle.caching=true and org.gradle.parallel=true, and its org.gradle.jvmargs line is the one of the repository")
    void theBuildSpeedIsSwitchedOnInGradleProperties() {
        List<String> settings = read("gradle.properties").lines().map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#")).toList();

        assertThat(settings).contains("org.gradle.configuration-cache=true", "org.gradle.caching=true",
                "org.gradle.parallel=true", "org.gradle.jvmargs=-Xmx1g -Dfile.encoding=UTF-8");
    }

    // ---- BLD-CC-03 -----------------------------------------------------------------------------------------------------

    /** The Kotlin text of a build script with its comments dropped and the text of its string literals blanked, but the code of their templates kept. */
    private static String codeOnly(String kotlin) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < kotlin.length()) {
            char c = kotlin.charAt(i);
            if (kotlin.startsWith("//", i)) {
                while (i < kotlin.length() && kotlin.charAt(i) != '\n') {
                    i++;
                }
            } else if (kotlin.startsWith("/*", i)) {
                int end = kotlin.indexOf("*/", i + 2);
                i = end < 0 ? kotlin.length() : end + 2;
            } else if (c == '"') {
                i = skipString(kotlin, i + 1, out);
                out.append("\"\"");
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    /** Skips the literal that starts after its quote; the code of a {@code ${...}} template is appended to {@code out}. */
    private static int skipString(String text, int from, StringBuilder out) {
        int i = from;
        while (i < text.length() && text.charAt(i) != '"') {
            if (text.charAt(i) == '\\') {
                i += 2;
            } else if (text.startsWith("${", i)) {
                int depth = 1;
                int start = i + 2;
                i = start;
                while (i < text.length() && depth > 0) {
                    depth += text.charAt(i) == '{' ? 1 : text.charAt(i) == '}' ? -1 : 0;
                    i++;
                }
                out.append(' ').append(text, start, Math.max(start, i - 1)).append(' ');
            } else {
                i++;
            }
        }
        return i + 1;
    }

    /** The text between the first opening brace after {@code from} and its closing brace. */
    private static String blockAfter(String code, int from) {
        int open = code.indexOf('{', from);
        assertThat(open).as("a block after offset %d", from).isNotNegative();
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            depth += code.charAt(i) == '{' ? 1 : code.charAt(i) == '}' ? -1 : 0;
            if (depth == 0) {
                return code.substring(open + 1, i);
            }
        }
        throw new IllegalStateException("the block that opens at " + open + " is not closed");
    }

    private static final Pattern TASK_ACTION_START = Pattern.compile("@TaskAction|\\bdoFirst\\b|\\bdoLast\\b");
    private static final Pattern READS_THE_BUILD = Pattern
            .compile("\\b(project|subprojects|allprojects|configurations|rootProject|Configuration|TaskProvider)\\b");
    /** The same reads in the Java of the convention plugins (build-logic): the getters of Project and the types that hold the build. */
    private static final Pattern JAVA_READS_THE_BUILD = Pattern.compile(
            "\\b(getProject|getRootProject|getSubprojects|getAllprojects|getConfigurations|Project|Configuration|TaskProvider)\\b");
    private static final String BUILD_LOGIC = "build-logic/src/main/java/org/veridger/gradle/";

    /** The Java sources of the convention plugins of build-logic, relative to the root. */
    private static List<String> buildLogicSources() {
        return filesUnder(ROOT.resolve(BUILD_LOGIC)).stream().filter(file -> file.getFileName().toString().endsWith(".java"))
                .map(RepositoryTreeRowsTest::relative).sorted().toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6037")
    @Test
    @DisplayName("BLD-CC-03: no task action of a build script or of a convention plugin of build-logic (@TaskAction, doFirst, doLast) reads project, subprojects, configurations, rootProject or a Configuration or TaskProvider, and the path of the PostgreSQL driver jar reaches the test JVM through an argument provider, not through a task action")
    void noTaskActionReadsTheBuild() {
        List<String> scripts = new ArrayList<>();
        scripts.add("build.gradle.kts");
        modules().forEach(module -> scripts.add(relative(module.resolve("build.gradle.kts"))));

        List<String> problems = new ArrayList<>();
        for (String script : scripts) {
            String code = codeOnly(read(script));
            Matcher start = TASK_ACTION_START.matcher(code);
            while (start.find()) {
                Matcher reads = READS_THE_BUILD.matcher(blockAfter(code, start.end()));
                while (reads.find()) {
                    problems.add(script + ": a task action reads '" + reads.group() + "'");
                }
            }
        }

        int javaActions = 0;
        for (String source : buildLogicSources()) {
            String code = codeOnly(read(source));
            Matcher start = TASK_ACTION_START.matcher(code);
            while (start.find()) {
                javaActions++;
                Matcher reads = JAVA_READS_THE_BUILD.matcher(blockAfter(code, start.end()));
                while (reads.find()) {
                    problems.add(source + ": a task action reads '" + reads.group() + "'");
                }
            }
        }

        assertThat(javaActions).as("the scan found the task actions of the convention plugins").isGreaterThanOrEqualTo(3);
        assertThat(problems).isEmpty();
        assertThat(codeOnly(read(BUILD_LOGIC + "JarPathProperty.java"))).contains("implements CommandLineArgumentProvider");
        assertThat(codeOnly(read(BUILD_LOGIC + "DatabaseTestsPlugin.java"))).contains("getJvmArgumentProviders().add(");
        assertThat(read(BUILD_LOGIC + "DatabaseTestsPlugin.java")).contains("getPropertyName().set(\"ledger.test.postgres-jar\")")
                .doesNotContain("systemProperty(\"ledger.test.postgres-jar\"");
    }

    // ---- BLD-LIM-01 ----------------------------------------------------------------------------------------------------

    private static final List<String> LIMIT_PROPERTIES = List.of("ledger.test.forks", "ledger.test.maxHeapSize",
            "ledger.test.activeProcessorCount");
    private static final Pattern NO_DAEMON_SETTING = Pattern.compile("org\\.gradle\\.daemon\\s*=\\s*false");
    private static final List<String> FORBIDDEN_DEFAULTS = List.of("org.gradle.workers.max", "org.gradle.vfs.watch",
            "org.gradle.java.installations.auto-download", "foojay");
    private static final List<String> FORBIDDEN_ADVICE = List.of("--rerun-tasks", "--no-daemon", "--stop", "-x");

    private static List<String> guides() {
        List<String> guides = new ArrayList<>(List.of("README.md", "README.ko.md"));
        try (Stream<Path> children = Files.list(ROOT.resolve("docs"))) {
            children.filter(child -> child.getFileName().toString().endsWith(".md")).sorted()
                    .forEach(child -> guides.add(relative(child)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return guides;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6038")
    @Test
    @DisplayName("BLD-LIM-01: no limit of a machine (workers, daemon, file watching, toolchain download, foojay, the three ledger.test limits) is set in gradle.properties, settings.gradle.kts or a build script, the three limits are read from a Gradle property that has no default, and the guides give them as command arguments and advise no --rerun-tasks, -x, --no-daemon or --stop")
    void noLimitOfAMachineIsARepositorySetting() {
        List<String> buildFiles = new ArrayList<>(List.of("gradle.properties", "settings.gradle.kts", "gradle/libs.versions.toml",
                "build.gradle.kts"));
        modules().forEach(module -> buildFiles.add(relative(module.resolve("build.gradle.kts"))));
        buildFiles.add("build-logic/settings.gradle.kts");
        buildFiles.addAll(buildLogicSources());
        List<String> problems = new ArrayList<>();
        for (String file : buildFiles) {
            String text = read(file);
            FORBIDDEN_DEFAULTS.stream().filter(text::contains).forEach(token -> problems.add(file + " has " + token));
            if (NO_DAEMON_SETTING.matcher(text).find()) {
                problems.add(file + " switches the daemon off");
            }
        }
        for (String file : List.of("gradle.properties", "settings.gradle.kts")) {
            LIMIT_PROPERTIES.stream().filter(read(file)::contains).forEach(token -> problems.add(file + " has " + token));
        }
        assertThat(problems).isEmpty();

        // the module convention reads each limit as an optional Gradle property: no default value, no other use of the name
        String convention = stripComments(read(BUILD_LOGIC + "JavaModulePlugin.java"));
        for (String limit : LIMIT_PROPERTIES) {
            Matcher read = Pattern.compile("ledgerTestProperty\\(project, \"" + Pattern.quote(limit) + "\"\\)\\s*\\.(\\w+)\\(")
                    .matcher(convention);
            assertThat(read.find()).as("the convention reads %s", limit).isTrue();
            assertThat(read.group(1)).as("the convention uses %s only when it is given", limit).isEqualTo("ifPresent");
            assertThat(read.find()).as("%s is read once", limit).isFalse();
        }
        assertThat(codeOnly(read(BUILD_LOGIC + "BuildProperties.java")))
                .contains("Optional.ofNullable(project.getProviders().gradleProperty(name).getOrNull())");

        // the limits are command arguments in the guide of the build, in both languages
        for (String guide : List.of("docs/development.md", "docs/development.ko.md")) {
            String text = read(guide);
            for (String limit : LIMIT_PROPERTIES) {
                Matcher uses = Pattern.compile(Pattern.quote(limit)).matcher(text);
                assertThat(uses.find()).as("%s names %s", guide, limit).isTrue();
                do {
                    assertThat(text.substring(Math.max(0, uses.start() - 2), uses.start())).as("%s: %s", guide, limit)
                            .isEqualTo("-P");
                } while (uses.find());
            }
        }

        // no guide advises a way of running Gradle that a repository setting or a limit would have to replace
        List<String> advised = new ArrayList<>();
        for (String guide : guides()) {
            for (String line : read(guide).lines().toList()) {
                if (line.contains("gradlew")) {
                    List<String> words = Arrays.asList(WHITESPACE.split(line.strip()));
                    FORBIDDEN_ADVICE.stream().filter(words::contains).forEach(word -> advised.add(guide + ": " + line.strip() + " (" + word + ")"));
                }
            }
        }
        assertThat(advised).isEmpty();
    }

    /** The text of a Kotlin script without its comments (the text of the strings stays). */
    private static String stripComments(String kotlin) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < kotlin.length()) {
            if (kotlin.charAt(i) == '"') {
                int end = i + 1;
                while (end < kotlin.length() && kotlin.charAt(end) != '"') {
                    end += kotlin.charAt(end) == '\\' ? 2 : 1;
                }
                out.append(kotlin, i, Math.min(kotlin.length(), end + 1));
                i = end + 1;
            } else if (kotlin.startsWith("//", i)) {
                while (i < kotlin.length() && kotlin.charAt(i) != '\n') {
                    i++;
                }
            } else if (kotlin.startsWith("/*", i)) {
                int end = kotlin.indexOf("*/", i + 2);
                i = end < 0 ? kotlin.length() : end + 2;
            } else {
                out.append(kotlin.charAt(i));
                i++;
            }
        }
        return out.toString();
    }

    // ---- BLD-DOC-01 ----------------------------------------------------------------------------------------------------

    /** The section of a guide that starts at the heading, with its whitespace made single, up to the next heading. */
    private static String section(String guide, String heading) {
        List<String> lines = read(guide).lines().toList();
        int start = lines.indexOf(heading);
        assertThat(start).as("%s has the heading %s", guide, heading).isNotNegative();
        StringBuilder text = new StringBuilder();
        for (int i = start + 1; i < lines.size() && !lines.get(i).startsWith("#"); i++) {
            text.append(lines.get(i)).append(' ');
        }
        return WHITESPACE.matcher(text).replaceAll(" ").strip();
    }

    private static Set<String> codeSpans(String text) {
        Set<String> spans = new LinkedHashSet<>();
        Matcher matcher = CODE_SPAN.matcher(text);
        while (matcher.find()) {
            spans.add(matcher.group(1));
        }
        return spans;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6039")
    @Test
    @DisplayName("BLD-DOC-01: the section on the build speed of the development guide, in English and in Korean, says that the configuration cache, the build cache and parallel execution are on by default in gradle.properties, that the tests of the modules that use the database always run and are never taken from the build cache, and that the limits of a machine are command arguments, not repository settings; the code spans of the two languages are the same set")
    void theGuideTellsTheBuildSpeed() {
        String english = section("docs/development.md", "### Build speed");
        String korean = section("docs/development.ko.md", "### 빌드 속도");

        assertThat(codeSpans(english)).contains("gradle.properties", "org.gradle.configuration-cache", "org.gradle.caching",
                "org.gradle.parallel", "./gradlew build", "ledger-database", "ledger-application", "ledger-mcp-server",
                "ledger-admin-web", "ledger-cli", "ledger-system-test", "--max-workers=1");
        assertThat(codeSpans(korean)).isEqualTo(codeSpans(english));
        assertThat(english.toLowerCase(Locale.ROOT)).contains("switches on the gradle configuration cache, the build cache and parallel execution")
                .contains("gradle daemon and file watching keep their defaults").contains("run every time and are never taken from the build cache")
                .contains("are not repository settings: give them as command arguments");
        assertThat(korean).contains("구성 캐시, 빌드 캐시, 병렬 실행을 켭니다").contains("Gradle 데몬과 파일 감시는 기본값을 그대로 씁니다")
                .contains("매번 실행하며, 빌드 캐시에서 가져오지도 않고 캐시에 저장하지도 않습니다")
                .contains("저장소 설정이 아니므로").contains("명령 인자로 줍니다");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6040")
    @Test
    @DisplayName("filesUnder skips __pycache__ directories containing binary .pyc bytecode files")
    void filesUnderSkipsPycacheBytecodeDirectories(@org.junit.jupiter.api.io.TempDir Path dir) throws IOException {
        Path pycache = Files.createDirectories(dir.resolve("__pycache__"));
        Files.write(pycache.resolve("commit_hygiene.cpython-312.pyc"), new byte[] { (byte) 0xFF, (byte) 0xFE, 0x00 });
        Path script = Files.writeString(dir.resolve("sample.sh"), "#!/bin/sh\necho ok\n");

        List<Path> discovered = filesUnder(dir);
        assertThat(discovered).containsExactly(script);
        assertThat(read(discovered.getFirst())).contains("echo ok");
    }
}
