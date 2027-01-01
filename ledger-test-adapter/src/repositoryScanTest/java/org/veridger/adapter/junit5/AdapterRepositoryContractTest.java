// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathFactory;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.ChildProcesses;
import org.w3c.dom.Document;

/**
 * Enforces the Veridger test client adapter invariants across Java, Maven, Gradle, Jest, Vitest, and pytest adapters:
 * zero network API usage, AGPL-3.0-or-later SPDX license headers on every adapter source file, and repository file-tree
 * constraints (no .mjs or .cjs, and no package.json but the one of the npm package in adapters/js, which node reads as CommonJS).
 */
@VeridgerKind("UNIT")
class AdapterRepositoryContractTest {

    private static final Set<String> SKIPPED_DIRS = Set.of(".git", "build", ".gradle", "__pycache__", "node_modules", ".pytest_cache");
    private static final Pattern JS_NETWORK_IMPORT = Pattern.compile(
            "require\\(\\s*['\"](?:node:)?(?:http|https|http2|net|tls|dgram|dns|fetch)['\"]\\s*\\)|\\bfetch\\s*\\(|\\bXMLHttpRequest\\b");
    private static final Pattern PY_NETWORK_IMPORT = Pattern.compile(
            "(?m)^\\s*(?:import|from)\\s+(?:urllib|http|socket|ssl|requests|httpx|aiohttp)\\b");
    private static final Pattern SCRIPT_NETWORK_CALL = Pattern.compile(
            "(?i)\\b(?:curl|wget|Invoke-WebRequest|Invoke-RestMethod)\\b");
    private static final Pattern ADAPTER_OS_SNIFF = Pattern.compile(
            "\\b(?:os" + "\\.name|sys\\.platform|process\\.platform)\\b"
                    + "|\\b(?:os\\.platform|os\\.type|platform\\.system|platform\\.platform)\\s*\\("
                    // Gradle
                    + "|\\bOperatingSystem\\.current\\b|\\bOs\\.isFamily\\b"
                    // the shells
                    + "|\\buname\\b|\\$\\{?OSTYPE\\b|\\$Is(?:Windows|Linux|MacOS)\\b|\\$env:OS\\b|\\bOSVersion\\b|\\bIsOSPlatform\\b");
    private static final Pattern RUN_SERVICE = Pattern.compile("(?ms)^abstract class VeridgerRun\\b.*?^}$");
    private static final Pattern ROOT_BUILD_VERSION = Pattern.compile(
            "(?m)^version=([0-9]+\\.[0-9]+\\.[0-9]+)$");

    private static Path repoRoot() {
        String configured = System.getProperty("veridger.repo.root");
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured).toAbsolutePath().normalize();
        }
        Path current = Path.of("").toAbsolutePath().normalize();
        while (current != null) {
            if (Files.isRegularFile(current.resolve("settings.gradle.kts"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("settings.gradle.kts not found");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6782")
    @Test
    @DisplayName("JUnit 5 adapter production classes have zero network dependencies and no server/database dependencies")
    void javaAdapterHasZeroNetworkAndZeroServerDependencies() {
        JavaClasses adapterClasses = ArchitectureRules.productionClasses("org.veridger.adapter");

        assertThat(adapterClasses).as("adapter classes imported").isNotEmpty();
        noClasses().should().dependOnClassesThat().resideInAnyPackage(
                "java.net..",
                "javax.net..",
                "org.springframework..",
                "org.veridger.domain..",
                "org.veridger.database..",
                "org.veridger.application..",
                "org.veridger.mcp..",
                "org.veridger.admin..",
                "org.veridger.cli..", "org.veridger.commandline..", "org.veridger.client..", "org.veridger.servertool..")
                .check(adapterClasses);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWD04")
    @Test
    @DisplayName("Both Gradle scripts hold and empty the parts folders with the same code")
    void theGradleScriptsHoldThePartsAlike() throws IOException {
        Path scripts = repoRoot().resolve("adapters/gradle");

        assertThat(runServiceOf(scripts.resolve("veridger-init.gradle")))
                .isEqualTo(runServiceOf(scripts.resolve("veridger-tests.gradle")));
    }

    /** The class of the build service in a script, which a user copies alone and so cannot be shared. */
    private static String runServiceOf(Path script) throws IOException {
        Matcher found = RUN_SERVICE.matcher(Files.readString(script, StandardCharsets.UTF_8).replace("\r\n", "\n"));
        assertThat(found.find()).as("the class VeridgerRun in %s", script).isTrue();
        return found.group();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6783")
    @Test
    @DisplayName("Every adapter source file carries SPDX-License-Identifier: AGPL-3.0-or-later and makes zero network calls")
    void allAdapterFilesHaveAgplHeaderAndZeroNetwork() throws IOException {
        Path root = repoRoot();
        Path adaptersDir = root.resolve("adapters");
        assertThat(adaptersDir).isDirectory();

        List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(adaptersDir)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> isOutsideSkippedDirs(adaptersDir, p))
                    .sorted()
                    .forEach(files::add);
        }
        try (Stream<Path> walk = Files.walk(root.resolve("ledger-test-adapter/src/main"))) {
            walk.filter(Files::isRegularFile).sorted().forEach(files::add);
        }

        assertThat(files).isNotEmpty();
        List<String> missingSpdx = new ArrayList<>();
        List<String> networkViolations = new ArrayList<>();

        for (Path file : files) {
            String rel = root.relativize(file).toString().replace('\\', '/');
            String name = file.getFileName().toString();
            if (name.endsWith(".pyc") || name.endsWith(".pyo")) {
                continue;
            }
            String text = Files.readString(file, StandardCharsets.UTF_8);
            List<String> firstFiveLines = text.lines().limit(5).toList();
            // JSON has no comment: the manifest of an npm package and its lock file name the licence in the SPDX field of npm
            boolean hasSpdx = "package.json".equals(name) || "package-lock.json".equals(name)
                    ? text.contains("\"license\": \"AGPL-3.0-or-later\"")
                    : firstFiveLines.stream().anyMatch(l -> l.contains("SPDX-License-Identifier: AGPL-3.0-or-later"));
            if (!hasSpdx) {
                missingSpdx.add(rel);
            }
            if (name.endsWith(".js") && JS_NETWORK_IMPORT.matcher(text).find()) {
                networkViolations.add(rel + ": JS network API");
            }
            if (name.endsWith(".py") && PY_NETWORK_IMPORT.matcher(text).find()) {
                networkViolations.add(rel + ": Python network import");
            }
            if ((name.endsWith(".sh") || name.endsWith(".ps1") || name.endsWith(".gradle"))
                    && SCRIPT_NETWORK_CALL.matcher(text).find()) {
                networkViolations.add(rel + ": script network call");
            }
        }

        assertThat(missingSpdx).as("every adapter source file must carry SPDX-License-Identifier: AGPL-3.0-or-later").isEmpty();
        assertThat(networkViolations).as("adapters must make zero network calls").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6784")
    @Test
    @DisplayName("No script of an adapter (.js, .py, .gradle, .sh, .ps1) asks for the name of the operating system")
    void adapterScriptsStayFreeOfOsNameSniffing() throws IOException {
        Path root = repoRoot();
        Path adaptersDir = root.resolve("adapters");
        assertThat(adaptersDir).isDirectory();

        List<String> violations = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(adaptersDir)) {
            List<Path> scripts = walk.filter(Files::isRegularFile)
                    .filter(p -> isOutsideSkippedDirs(adaptersDir, p))
                    .filter(p -> {
                        String name = p.getFileName().toString();
                        return Stream.of(".js", ".py", ".gradle", ".sh", ".ps1").anyMatch(name::endsWith);
                    })
                    .sorted()
                    .toList();
            assertThat(scripts).extracting(script -> script.getFileName().toString())
                    .contains("veridger-manifest.js", "veridger_pytest.py", "veridger-tests.gradle", "veridger-maven.sh",
                            "veridger-maven.ps1");
            for (Path script : scripts) {
                String text = Files.readString(script, StandardCharsets.UTF_8);
                Matcher match = ADAPTER_OS_SNIFF.matcher(text);
                if (match.find()) {
                    violations.add(root.relativize(script).toString().replace('\\', '/')
                            + ": OS sniffing '" + match.group() + "'");
                }
            }
        }
        assertThat(violations).as("adapters must use capability detection instead of OS name sniffing").isEmpty();

        // Negative control confirming the scanner flags each forbidden token.
        assertThat(ADAPTER_OS_SNIFF.matcher("if " + "os" + ".name == 'nt':").find()).isTrue();
        assertThat(ADAPTER_OS_SNIFF.matcher("if sys.platform == 'win32':").find()).isTrue();
        assertThat(ADAPTER_OS_SNIFF.matcher("process.platform === 'win32'").find()).isTrue();
        assertThat(ADAPTER_OS_SNIFF.matcher("os.platform() === 'win32'").find()).isTrue();
        assertThat(ADAPTER_OS_SNIFF.matcher("os.type() === 'Windows_NT'").find()).isTrue();
        assertThat(ADAPTER_OS_SNIFF.matcher("platform.system() == 'Windows'").find()).isTrue();
        assertThat(ADAPTER_OS_SNIFF.matcher("platform.platform().startswith('Win')").find()).isTrue();
        assertThat(List.of("System.getProperty('" + "os" + ".name')", "OperatingSystem" + ".current().is" + "Windows()", "Os.isFamily('windows')",
                "case \"$(uname -s)\" in", "if [ \"$OSTYPE\" = msys ]; then", "if ($IsWindows) {", "if ($env:OS -eq 'Windows_NT') {",
                "[Environment]::OSVersion", "[RuntimeInformation]::IsOSPlatform([OSPlatform]::Linux)"))
                .allMatch(line -> ADAPTER_OS_SNIFF.matcher(line).find());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6785")
    @Test
    @DisplayName("All five test client adapter files and both test-adapters docs match the project version in gradle.properties")
    void allAdapterVersionsAndDocsMatchRootBuildVersion() throws IOException {
        Path root = repoRoot();
        String rootBuild = Files.readString(root.resolve("gradle.properties"), StandardCharsets.UTF_8);
        Matcher versionMatch = ROOT_BUILD_VERSION.matcher(rootBuild);
        assertThat(versionMatch.find()).as("version in gradle.properties").isTrue();
        String expected = versionMatch.group(1);

        assertThat(ManifestFormat.DEFAULT_TOOL_VERSION)
                .as("ManifestFormat.DEFAULT_TOOL_VERSION")
                .isEqualTo(expected);

        String jsManifest = Files.readString(root.resolve("adapters/js/veridger-manifest.js"), StandardCharsets.UTF_8);
        assertThat(jsManifest)
                .as("adapters/js/veridger-manifest.js DEFAULT_TOOL_VERSION")
                .contains("const DEFAULT_TOOL_VERSION = '" + expected + "';");

        String mavenProfile = Files.readString(root.resolve("adapters/maven/veridger-profile.xml"), StandardCharsets.UTF_8);
        assertThat(mavenProfile)
                .as("adapters/maven/veridger-profile.xml")
                .contains("-Dversion=" + expected + " -Dpackaging=jar")
                .contains("<veridger.adapter.version>" + expected + "</veridger.adapter.version>")
                .contains("<version>${veridger.surefire.version}</version>")
                .contains("<version>${veridger.exec.plugin.version}</version>")
                .doesNotContain("--maven-pom")
                .as("the launcher of the discovery is the one of the JUnit version of the project, never a version of its own")
                .doesNotContain("junit-platform-launcher</artifactId>", "veridger.junit.platform.version");

        String mavenSh = Files.readString(root.resolve("adapters/maven/veridger-maven.sh"), StandardCharsets.UTF_8);
        assertThat(mavenSh)
                .doesNotContain("exec \"$MVN_BIN\"")
                .as("each named output that Maven did not write is named and fails the wrapper")
                .contains("expected $1 output was not created", "assert_written manifest \"$MANIFEST_OUT\"",
                        "assert_written results \"$RESULTS_OUT\"");
        String mavenPs1 = Files.readString(root.resolve("adapters/maven/veridger-maven.ps1"), StandardCharsets.UTF_8);
        assertThat(mavenPs1)
                .contains("expected $Kind output was not created", "Assert-Written \"manifest\" $ManifestOut",
                        "Assert-Written \"results\" $ResultsOut");

        String gradleInit = Files.readString(root.resolve("adapters/gradle/veridger-init.gradle"), StandardCharsets.UTF_8);
        assertThat(gradleInit)
                .as("veridger-init.gradle must be configuration-cache safe (no doFirst referencing tasks)")
                .doesNotContain("discoverTask.doFirst");
        String gradleTests = Files.readString(root.resolve("adapters/gradle/veridger-tests.gradle"), StandardCharsets.UTF_8);
        assertThat(gradleTests)
                .as("veridger-tests.gradle must be configuration-cache safe (no doFirst referencing tasks)")
                .doesNotContain("discoverTask.doFirst");

        String pyproject = Files.readString(root.resolve("adapters/pytest/pyproject.toml"), StandardCharsets.UTF_8);
        assertThat(pyproject)
                .as("adapters/pytest/pyproject.toml")
                .contains("version = \"" + expected + "\"");

        String pytestPlugin = Files.readString(root.resolve("adapters/pytest/veridger_pytest.py"), StandardCharsets.UTF_8);
        assertThat(pytestPlugin)
                .as("adapters/pytest/veridger_pytest.py")
                .contains("DEFAULT_TOOL_VERSION = \"" + expected + "\"");

        String docEn = Files.readString(root.resolve("docs/test-adapters.md"), StandardCharsets.UTF_8);
        assertThat(docEn)
                .as("docs/test-adapters.md")
                .contains("(default `" + expected + "`)")
                .contains("-Dversion=" + expected + " -Dpackaging=jar");

        String docKo = Files.readString(root.resolve("docs/test-adapters.ko.md"), StandardCharsets.UTF_8);
        assertThat(docKo)
                .as("docs/test-adapters.ko.md")
                .contains("(기본값 `" + expected + "`)")
                .contains("-Dversion=" + expected + " -Dpackaging=jar");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8313")
    @Test
    @DisplayName("SDK-02 the npm package of the test SDK has the version of the build and holds every script that the SDK loads, and none of the tests of the adapter")
    void theNpmPackageHoldsTheWholeSdk() throws IOException {
        Path folder = repoRoot().resolve("adapters/js");
        Matcher version = ROOT_BUILD_VERSION.matcher(Files.readString(repoRoot().resolve("gradle.properties")));
        assertThat(version.find()).as("version in gradle.properties").isTrue();
        String description = Files.readString(folder.resolve("package.json"));
        assertThat(description).contains("\"version\": \"" + version.group(1) + "\"", "\"type\": \"commonjs\"");
        // the package names no main script: the discovery knows the SDK by the name of its file
        assertThat(description).doesNotContain("\"main\"", "\"exports\"");

        List<PathMatcher> packed = Pattern.compile("\"(veridger-[^\"]+)\"").matcher(description).results()
                .map(pattern -> folder.getFileSystem().getPathMatcher("glob:" + pattern.group(1))).toList();
        List<String> scripts;
        try (Stream<Path> files = Files.list(folder)) {
            scripts = files.map(Path::getFileName).filter(name -> packed.stream().anyMatch(pattern -> pattern.matches(name)))
                    .map(Path::toString).sorted().toList();
        }
        assertThat(scripts).contains("veridger-sdk.js", "veridger-sdk.d.ts", "veridger-jest-reporter.js",
                "veridger-vitest-reporter.js", "veridger-node-reporter.js", "veridger-jest-discover.js")
                .allMatch(name -> name.startsWith("veridger-"));
        for (String script : scripts) {
            Matcher loaded = Pattern.compile("require\\('\\./([^']+)'\\)").matcher(Files.readString(folder.resolve(script)));
            while (loaded.find()) {
                assertThat(scripts).as("%s loads it", script).contains(loaded.group(1));
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7254")
    @Test
    @DisplayName("Each Maven profile defines every property of its own that it uses, none adds a JUnit launcher, and only a property of the command line sets a tag filter")
    void mavenProfilesStandAlone() throws Exception {
        DocumentBuilderFactory xml = DocumentBuilderFactory.newInstance();
        xml.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        xml.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        Document document = xml.newDocumentBuilder().parse(repoRoot().resolve("adapters/maven/veridger-profile.xml").toFile());
        XPath xpath = XPathFactory.newInstance().newXPath();

        for (String profile : List.of("veridger-tests", "veridger-discover")) {
            String path = "/profiles/profile[id='" + profile + "']";
            assertThat(xpath.evaluate("count(" + path + "/dependencies/dependency)", document)).as(profile).isEqualTo("1");
            assertThat(xpath.evaluate(path + "/dependencies/dependency/artifactId", document)).as(profile)
                    .isEqualTo("ledger-test-adapter");
            assertThat(xpath.evaluate("count(" + path + "//groups | " + path + "//excludedGroups)", document))
                    .as("%s leaves the tag filters of the project alone", profile).isEqualTo("0");
            // every ${veridger.*} below the profile has a definition among its own properties
            Matcher used = Pattern.compile("\\$\\{(veridger\\.[a-z.]+)}").matcher(xpath.evaluate(path, document));
            while (used.find()) {
                assertThat(xpath.evaluate("count(" + path + "/properties/*[name()='" + used.group(1) + "'])", document))
                        .as("%s defines %s", profile, used.group(1)).isEqualTo("1");
            }
        }
        for (String filter : List.of("groups", "excludedGroups")) {
            String path = "/profiles/profile[activation/property/name='" + filter + "']/build/plugins/plugin";
            for (String configuration : List.of(path + "/configuration", path + "/executions/execution[id='default-test']/configuration")) {
                assertThat(xpath.evaluate(configuration + "/" + filter, document)).as(configuration).isEqualTo("${" + filter + "}");
            }
        }
        assertThat(xpath.evaluate("count(/profiles/profile)", document)).isEqualTo("4");
    }

    /** This run and the one of the pytest suite share nothing: each has its own child process and its own files. */
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5952")
    @Test
    @Execution(ExecutionMode.CONCURRENT)
    @DisplayName("JS adapter regression suite (adapters/js/test_adapters.js) executes under Node.js and passes cleanly")
    void jsAdapterRegressionSuitePassesUnderNode() throws Exception {
        Path root = repoRoot();
        Optional<Path> node = allOnPath(System.getenv("PATH"), "node").stream().findFirst();
        assertThat(node)
                .as("node executable not found on PATH; required to execute adapters/js/test_adapters.js")
                .isPresent();
        Path manifest = ledgerFile("js-manifest.ndjson");
        Path results = ledgerFile("js-results.ndjson");
        ProcessBuilder pb = new ProcessBuilder(node.get().toString(), "--test", "--test-randomize",
                "--test-reporter=spec", "--test-reporter-destination=stdout",
                "--test-reporter=./adapters/js/veridger-node-reporter.js", "--test-reporter-destination=stdout",
                "adapters/js/test_adapters.js")
                .directory(root.toFile())
                .redirectErrorStream(true);
        ChildEnvironment.putAll(pb.environment(), Map.of("VERIDGER_MANIFEST_OUT", manifest.toString(),
                "VERIDGER_RESULTS_OUT", results.toString(), "VERIDGER_SUITE", "js"));
        ProcessResult result = runToEnd(pb);
        assertThat(result.exitCode()).as("node --test adapters/js/test_adapters.js failed:\n%s", result.output()).isZero();
        assertEveryTestPassed(manifest, results);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7255")
    @Test
    @Execution(ExecutionMode.CONCURRENT)
    @DisplayName("pytest adapter regression suite (adapters/pytest/tests/test_veridger_pytest.py) executes under pytest and passes cleanly")
    void pytestAdapterRegressionSuitePasses() throws Exception {
        assertThatPytestPasses("python", "adapters/pytest/tests/test_veridger_pytest.py");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8294")
    @Test
    @Execution(ExecutionMode.CONCURRENT)
    @DisplayName("the tests of the Python scripts of the workflows (.github/scripts) all name a test case and pass")
    void scriptTestsPassAndHaveCases() throws Exception {
        assertThatPytestPasses("scripts", ".github/scripts");
    }

    /** Runs the tests of a path of the repository with the pytest adapter, which leaves the two files of the suite. */
    private static void assertThatPytestPasses(String suite, String tests) throws Exception {
        Path root = repoRoot();
        Optional<Path> python = findPythonWithPytest(root);
        assertThat(python).as("python3 or python with pytest not found on PATH; required to execute %s", tests).isPresent();
        Path manifest = ledgerFile(suite + "-manifest.ndjson");
        Path results = ledgerFile(suite + "-results.ndjson");
        ProcessBuilder pb = new ProcessBuilder(
                python.get().toString(), "-B", "-m", "pytest", "-q", "-p", "no:cacheprovider", "-p", "veridger_pytest",
                "--veridger-manifest=" + manifest, "--veridger-results=" + results, "--veridger-suite=" + suite,
                "--veridger-project-root=" + root, root.resolve(tests).toString())
                .directory(root.toFile())
                .redirectErrorStream(true);
        ChildEnvironment.put(pb.environment(), "PYTHONPATH", root.resolve("adapters/pytest").toString());
        ProcessResult result = runToEnd(pb);
        assertThat(result.exitCode()).as("pytest %s failed:\n%s", tests, result.output()).isZero();
        assertEveryTestPassed(manifest, results);
    }

    private record ProcessResult(int exitCode, String output) {
    }

    /** A file of the build for the ledger, next to the ones of the Java tests; the one of an earlier run is gone. */
    private static Path ledgerFile(String name) throws IOException {
        Path file = Path.of(System.getProperty("veridger.ledger.files"), name);
        Files.createDirectories(file.getParent());
        Files.deleteIfExists(file);
        return file;
    }

    /** The adapter wrote a passing result for every test case that the tests of its own suite name, and each of them names one. */
    private static void assertEveryTestPassed(Path manifest, Path results) throws IOException {
        assertThat(Files.readAllLines(manifest)).as("every test names a test case").noneMatch(line -> line.contains("\"case_ids\":[]"));
        assertThat(caseIds(manifest)).isNotEmpty().containsExactlyInAnyOrderElementsOf(caseIds(results));
        assertThat(Files.readAllLines(results)).filteredOn(line -> line.contains("\"kind\":\"result\""))
                .allMatch(line -> line.contains("\"outcome\":\"PASS\""));
    }

    private static List<String> caseIds(Path file) throws IOException {
        return Pattern.compile("[A-Z_]+-TC-[A-Z0-9]+-[0-9]+").matcher(Files.readString(file)).results()
                .map(MatchResult::group).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7256")
    @Test
    @DisplayName("A Python is looked for folder by folder of the PATH, so the virtual environment in front wins over a python3 behind it")
    void theFirstFolderOfThePathGivesThePython(@TempDir Path tmp) throws IOException {
        Path environment = Files.createDirectory(tmp.resolve("environment"));
        Path system = Files.createDirectory(tmp.resolve("system"));
        List<Path> expected = List.of(environment.resolve("python"), system.resolve("python3"), system.resolve("python"));
        for (Path file : expected) {
            Files.createFile(file);
            assertThat(file.toFile().setExecutable(true)).as("%s is executable", file).isTrue();
        }

        assertThat(allOnPath(environment + File.pathSeparator + system, "python3", "python")).isEqualTo(expected);
    }

    private static Optional<Path> findPythonWithPytest(Path workDir) throws InterruptedException {
        for (Path candidate : allOnPath(System.getenv("PATH"), "python3", "python")) {
            Optional<Path> python = interpreterWithPytest(candidate, workDir);
            if (python.isPresent()) {
                return python;
            }
        }
        return Optional.empty();
    }

    /**
     * The interpreter that {@code executable} runs, when it has pytest. The program on the PATH can be an alias of the Python install
     * manager for Windows, which runs Python inside its own process: up to version 26.4 the standard input of that process is a closed
     * handle once pytest captures the output, and a program that a test starts then fails with WinError 6.
     */
    private static Optional<Path> interpreterWithPytest(Path executable, Path workDir) throws InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(executable.toString(), "-B", "-X", "utf8", "-c",
                "import pytest, sys; print(sys.executable)")
                .directory(workDir.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        ProcessResult result;
        try {
            result = runToEnd(pb);
        } catch (IOException unavailable) {
            // Capability probe across PATH candidates (skip broken alias stubs and continue scanning).
            return Optional.empty();
        }
        return result.exitCode() == 0 ? Optional.of(Path.of(result.output().strip())) : Optional.empty();
    }

    /** The programs of these names on the {@code path}, in the order of its folders and in each folder in the order of the names. */
    private static List<Path> allOnPath(@Nullable String path, String... names) {
        if (path == null || path.isBlank()) {
            return List.of();
        }
        List<Path> found = new ArrayList<>();
        for (String dir : path.split(Pattern.quote(File.pathSeparator))) {
            if (dir.isBlank()) {
                continue;
            }
            for (String name : names) {
                for (String candidateName : List.of(name, name + ".exe")) {
                    Path file = Path.of(dir.strip(), candidateName);
                    if (Files.isRegularFile(file) && Files.isExecutable(file)) {
                        found.add(file);
                    }
                }
            }
        }
        return found;
    }

    /** Runs the suite to its end: how long it takes is a matter of the machine and says nothing about the adapters. */
    private static ProcessResult runToEnd(ProcessBuilder pb) throws IOException, InterruptedException {
        try (ChildProcesses children = new ChildProcesses()) {
            Process proc = children.start(pb);
            proc.getOutputStream().close();
            String output = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return new ProcessResult(proc.waitFor(), output);
        }
    }

    private static boolean isOutsideSkippedDirs(Path base, Path file) {
        for (Path part : base.relativize(file)) {
            if (SKIPPED_DIRS.contains(part.toString())) {
                return false;
            }
        }
        return true;
    }
}
