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
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The rows of the catalogue that read the files of the repository: what the tree no longer holds (ARC-026) and what the build
 * settings and the guides say about the speed and the limits of the build (BLD-CC-01, BLD-CC-03, BLD-LIM-01). The files are read
 * as text from the root of the repository.
 */
@VeridgerKind("UNIT")
class RepositoryTreeRowsTest {

    private static final Path ROOT = BuildScriptRulesTest.repoRoot();
    private static final Set<String> SKIPPED_DIRECTORIES = Set.of(".git", ".gradle", ".idea", ".kotlin", ".venv",
            "__pycache__", "build", "node_modules", "out");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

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

    // ---- ARC-026 -------------------------------------------------------------------------------------------------------

    private static final Pattern DBHUB = Pattern.compile("(?i)\\bdbhub\\b");
    /** Files that only 1.x had. */
    private static final List<String> ONE_X_FILES = List.of("mcp/dbhub.toml", "deploy/apply-schema.sh", "deploy/render-tools.sh",
            "sql/10_tables.sql", "sql/20_api.sql", "tests/e2e.mjs", "tests/e2e.sh", "web/app.js");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6034")
    @Test
    @DisplayName("ARC-026: the tree holds none of the files of 1.x, and no script, unit text or build file names dbhub")
    void theOneXToolchainIsGoneFromTheTree() {
        List<String> scripts = new ArrayList<>();
        filesUnder(ROOT.resolve("deploy")).forEach(file -> scripts.add(relative(file)));
        filesUnder(ROOT.resolve(".github")).forEach(file -> scripts.add(relative(file)));
        filesUnder(ROOT.resolve("ledger-server-tool/src/main/java/org/veridger/servertool/deploy")).forEach(file -> scripts.add(relative(file)));
        scripts.add("gradle.properties");
        scripts.add("gradle/libs.versions.toml");
        filesUnder(ROOT).stream().map(RepositoryTreeRowsTest::relative).filter(name -> name.endsWith(".kts"))
                .forEach(scripts::add);

        List<String> problems = new ArrayList<>();
        for (String script : new LinkedHashSet<>(scripts)) {
            if (DBHUB.matcher(read(script)).find()) {
                problems.add(script + " names dbhub");
            }
        }

        assertThat(ONE_X_FILES).allSatisfy(file -> assertThat(ROOT.resolve(file)).doesNotExist());
        assertThat(scripts).as("the scan found the scripts, the unit texts and the build files").contains("deploy/install.sh",
                "deploy/install.cmd", "build.gradle.kts", "ledger-server-tool/src/main/java/org/veridger/servertool/deploy/SystemdUnits.java");
        assertThat(problems).isEmpty();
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
    private static final List<String> FORBIDDEN_ADVICE = List.of("--rerun-tasks", "--stop", "-x");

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
    @DisplayName("BLD-LIM-01: no limit of a machine (workers, daemon, file watching, toolchain download, foojay, the three ledger.test limits) is set in gradle.properties, settings.gradle.kts or a build script, the three limits are read from a Gradle property that has no default, and the guides give them as command arguments and advise no --rerun-tasks, -x or --stop")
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
}
