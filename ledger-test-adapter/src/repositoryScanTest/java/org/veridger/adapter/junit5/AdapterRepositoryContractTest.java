// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathFactory;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.ArchitectureRules;
import org.w3c.dom.Document;

/**
 * Enforces the Veridger test client adapter invariants across Java, Maven, Gradle, Jest, Vitest, and pytest adapters:
 * zero network API usage, AGPL-3.0-or-later SPDX license headers on every adapter source file, and repository file-tree
 * constraints (no .mjs, .cjs, or package.json).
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
                    + "|\\b(?:os\\.platform|os\\.type|platform\\.system|platform\\.platform)\\s*\\(");
    private static final Pattern ROOT_BUILD_VERSION = Pattern.compile(
            "(?m)^version\\s*=\\s*\"([0-9]+\\.[0-9]+\\.[0-9]+)\"$");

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
                "org.veridger.cli..")
                .check(adapterClasses);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6783")
    @Test
    @DisplayName("Every adapter source file carries SPDX-License-Identifier: AGPL-3.0-or-later, makes zero network calls, and obeys tree constraints")
    void allAdapterFilesHaveAgplHeaderZeroNetworkAndNoForbiddenTreeFiles() throws IOException {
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
        List<String> forbiddenFiles = new ArrayList<>();

        for (Path file : files) {
            String rel = root.relativize(file).toString().replace('\\', '/');
            String name = file.getFileName().toString();
            if (name.endsWith(".mjs") || name.endsWith(".cjs") || "package.json".equals(name)) {
                forbiddenFiles.add(rel);
            }
            if (name.endsWith(".pyc") || name.endsWith(".pyo")) {
                continue;
            }
            String text = Files.readString(file, StandardCharsets.UTF_8);
            List<String> firstFiveLines = text.lines().limit(5).toList();
            boolean hasSpdx = firstFiveLines.stream().anyMatch(l -> l.contains("SPDX-License-Identifier: AGPL-3.0-or-later"));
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

        assertThat(forbiddenFiles).as("no .mjs, .cjs, or package.json under adapters/").isEmpty();
        assertThat(missingSpdx).as("every adapter source file must carry SPDX-License-Identifier: AGPL-3.0-or-later").isEmpty();
        assertThat(networkViolations).as("adapters must make zero network calls").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6784")
    @Test
    @DisplayName("Adapters (.js and .py) never sniff OS names via os-name or platform properties")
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
                        return name.endsWith(".js") || name.endsWith(".py");
                    })
                    .sorted()
                    .toList();
            assertThat(scripts).isNotEmpty();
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
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6785")
    @Test
    @DisplayName("All five test client adapter files and both test-adapters docs match the root build.gradle.kts project version")
    void allAdapterVersionsAndDocsMatchRootBuildVersion() throws IOException {
        Path root = repoRoot();
        String rootBuild = Files.readString(root.resolve("build.gradle.kts"), StandardCharsets.UTF_8);
        Matcher versionMatch = ROOT_BUILD_VERSION.matcher(rootBuild);
        assertThat(versionMatch.find()).as("version declaration in root build.gradle.kts").isTrue();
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
                .contains("<artifactId>junit-platform-launcher</artifactId>")
                .contains("<version>${veridger.surefire.version}</version>")
                .contains("<version>${veridger.exec.plugin.version}</version>")
                .contains("--include-tags=${groups}")
                .contains("--exclude-tags=${excludedGroups}")
                .as("the run and the discovery read the same tag properties")
                .contains("<groups>${groups}</groups>", "<excludedGroups>${excludedGroups}</excludedGroups>")
                .doesNotContain("--maven-pom")
                .as("the launcher of the discovery comes from the dependencyManagement of the project, never a version of its own")
                .doesNotContain("veridger.junit.platform.version");

        String mavenSh = Files.readString(root.resolve("adapters/maven/veridger-maven.sh"), StandardCharsets.UTF_8);
        assertThat(mavenSh)
                .doesNotContain("exec \"$MVN_BIN\"")
                .contains("expected manifest output was not created", "expected results output was not created");
        String mavenPs1 = Files.readString(root.resolve("adapters/maven/veridger-maven.ps1"), StandardCharsets.UTF_8);
        assertThat(mavenPs1)
                .contains("expected manifest output was not created", "expected results output was not created");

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

    @Test
    @DisplayName("The Maven profile that runs the tests adds no JUnit launcher and gives the tag filters to the default execution too; only the discovery profile adds the launcher, without a version")
    void mavenProfilesSplitTheRunFromTheDiscovery() throws Exception {
        Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(repoRoot().resolve("adapters/maven/veridger-profile.xml").toFile());
        XPath xpath = XPathFactory.newInstance().newXPath();

        assertThat(xpath.evaluate("count(/profiles/profile)", document)).isEqualTo("2");
        String launcher = "/dependencies/dependency[artifactId='junit-platform-launcher']";
        String run = "/profiles/profile[id='veridger-tests']";
        assertThat(xpath.evaluate("count(" + run + launcher + ")", document))
                .as("a project without the JUnit BOM can run its tests").isEqualTo("0");
        String discovery = "/profiles/profile[id='veridger-discover']";
        assertThat(xpath.evaluate("count(" + discovery + launcher + ")", document)).isEqualTo("1");
        assertThat(xpath.evaluate("count(" + discovery + launcher + "/version)", document)).isEqualTo("0");

        String surefire = run + "/build/plugins/plugin[artifactId='maven-surefire-plugin']";
        for (String configuration : List.of(surefire + "/configuration",
                surefire + "/executions/execution[id='default-test']/configuration")) {
            assertThat(xpath.evaluate(configuration + "/groups", document)).as(configuration).isEqualTo("${groups}");
            assertThat(xpath.evaluate(configuration + "/excludedGroups", document)).as(configuration)
                    .isEqualTo("${excludedGroups}");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5952")
    @Test
    @DisplayName("JS adapter regression suite (adapters/js/test_adapters.js) executes under Node.js and passes cleanly")
    void jsAdapterRegressionSuitePassesUnderNode() throws Exception {
        Path root = repoRoot();
        Optional<Path> node = allOnPath(System.getenv("PATH"), "node").stream().findFirst();
        assertThat(node)
                .as("node executable not found on PATH; required to execute adapters/js/test_adapters.js")
                .isPresent();
        Path script = root.resolve("adapters/js/test_adapters.js");
        ProcessBuilder pb = new ProcessBuilder(node.get().toString(), script.toString())
                .directory(root.toFile())
                .redirectErrorStream(true);
        ProcessResult result = runBounded(pb, 60);
        assertThat(result.finished()).as("node adapters/js/test_adapters.js timed out:\n%s", result.output()).isTrue();
        assertThat(result.exitCode()).as("node adapters/js/test_adapters.js failed:\n%s", result.output()).isZero();
        assertThat(result.output()).contains("JS ADAPTER TESTS PASSED");
    }

    @Test
    @DisplayName("pytest adapter regression suite (adapters/pytest/tests/test_veridger_pytest.py) executes under pytest and passes cleanly")
    void pytestAdapterRegressionSuitePasses() throws Exception {
        Path root = repoRoot();
        Optional<Path> python = findPythonWithPytest(root);
        if (python.isEmpty()) {
            String reason = "python3/python with pytest module not found on PATH";
            if (Boolean.getBoolean("veridger.require.pytest")
                    || "true".equalsIgnoreCase(System.getenv("VERIDGER_REQUIRE_PYTEST"))) {
                throw new AssertionError(reason);
            }
            Assumptions.abort(reason);
            return;
        }
        Path suite = root.resolve("adapters/pytest/tests/test_veridger_pytest.py");
        ProcessBuilder pb = new ProcessBuilder(
                python.get().toString(), "-B", "-m", "pytest", "-q", "-p", "no:cacheprovider", suite.toString())
                .directory(root.toFile())
                .redirectErrorStream(true);
        ProcessResult result = runBounded(pb, 120);
        assertThat(result.finished()).as("pytest adapters/pytest timed out:\n%s", result.output()).isTrue();
        assertThat(result.exitCode()).as("pytest adapters/pytest failed:\n%s", result.output()).isZero();
        assertThat(result.output()).matches("(?s).*\\b[1-9][0-9]* passed\\b.*");
    }

    private record ProcessResult(boolean finished, int exitCode, String output) {
    }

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
            if (hasPytest(candidate, workDir)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    private static boolean hasPytest(Path executable, Path workDir) throws InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(executable.toString(), "-B", "-c", "import pytest")
                .directory(workDir.toFile())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        Process proc;
        try {
            proc = pb.start();
            proc.getOutputStream().close();
        } catch (IOException unavailable) {
            // Capability probe across PATH candidates (skip broken alias stubs and continue scanning).
            return false;
        }
        boolean finished = proc.waitFor(15, TimeUnit.SECONDS);
        if (!finished) {
            proc.destroyForcibly();
            return false;
        }
        return proc.exitValue() == 0;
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

    private static ProcessResult runBounded(ProcessBuilder pb, long timeoutSeconds) throws IOException, InterruptedException {
        Process proc = pb.start();
        proc.getOutputStream().close();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        AtomicReference<@Nullable IOException> readError = new AtomicReference<>();
        Thread reader = Thread.ofPlatform().daemon(true).start(() -> {
            try {
                proc.getInputStream().transferTo(buffer);
            } catch (IOException err) {
                readError.set(err);
            }
        });
        boolean finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        if (!finished) {
            proc.destroyForcibly();
        }
        reader.join(TimeUnit.SECONDS.toMillis(5));
        IOException streamFailure = readError.get();
        if (streamFailure != null && finished) {
            throw new UncheckedIOException("failed reading child process output", streamFailure);
        }
        return new ProcessResult(finished, finished ? proc.exitValue() : -1, buffer.toString(StandardCharsets.UTF_8));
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
