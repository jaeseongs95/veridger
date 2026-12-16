// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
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

/**
 * Enforces the Veridger test client adapter invariants across Java, Maven, Gradle, Jest, Vitest, and pytest adapters:
 * zero network API usage, AGPL-3.0-or-later SPDX license headers on every adapter source file, Java 17 bytecode
 * compatibility for the JUnit 5 adapter, and repository file-tree constraints (no .mjs, .cjs, or package.json).
 */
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

    @Test
    @DisplayName("JUnit 5 adapter production classes have zero network dependencies and no server/database dependencies")
    void javaAdapterHasZeroNetworkAndZeroServerDependencies() {
        JavaClasses adapterClasses = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.veridger.adapter");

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

    @Test
    @DisplayName("JUnit 5 adapter compiled main classes target Java 17 bytecode (class file major version <= 61)")
    void javaAdapterTargetsJava17Bytecode() throws IOException {
        String classesDirProp = System.getProperty("veridger.adapter.classes");
        Path classesDir = classesDirProp != null && !classesDirProp.isBlank()
                ? Path.of(classesDirProp)
                : repoRoot().resolve("ledger-test-adapter/build/classes/java/main");
        assertThat(classesDir).isDirectory();

        List<Path> classFiles;
        try (Stream<Path> walk = Files.walk(classesDir)) {
            classFiles = walk.filter(p -> p.toString().endsWith(".class")).sorted().toList();
        }
        assertThat(classFiles).isNotEmpty();
        for (Path classFile : classFiles) {
            try (DataInputStream in = new DataInputStream(Files.newInputStream(classFile))) {
                int magic = in.readInt();
                in.readUnsignedShort(); // minor
                int major = in.readUnsignedShort();
                assertThat(magic).as(classFile.toString()).isEqualTo(0xCAFEBABE);
                assertThat(major).as("bytecode major version of %s must be <= 61 (Java 17)", classFile)
                        .isLessThanOrEqualTo(61);
            }
        }
    }

    @Test
    @DisplayName("Every adapter source file carries SPDX-License-Identifier: AGPL-3.0-or-later, makes zero network calls, and obeys tree constraints")
    void allAdapterFilesHaveAgplHeaderZeroNetworkAndNoForbiddenTreeFiles() throws IOException {
        Path root = repoRoot();
        Path adaptersDir = root.resolve("adapters");
        assertThat(adaptersDir).isDirectory();

        List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(adaptersDir)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> !isInSkippedDir(adaptersDir, p))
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

    @Test
    @DisplayName("Adapters (.js and .py) never sniff OS names via os-name or platform properties")
    void adapterScriptsStayFreeOfOsNameSniffing() throws IOException {
        Path root = repoRoot();
        Path adaptersDir = root.resolve("adapters");
        assertThat(adaptersDir).isDirectory();

        List<String> violations = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(adaptersDir)) {
            List<Path> scripts = walk.filter(Files::isRegularFile)
                    .filter(p -> !isInSkippedDir(adaptersDir, p))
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
                .contains("--maven-pom=${project.file}");

        String mavenSh = Files.readString(root.resolve("adapters/maven/veridger-maven.sh"), StandardCharsets.UTF_8);
        assertThat(mavenSh)
                .doesNotContain("exec \"$MVN_BIN\"")
                .contains("expected manifest output was not created", "expected results output was not created");
        String mavenPs1 = Files.readString(root.resolve("adapters/maven/veridger-maven.ps1"), StandardCharsets.UTF_8);
        assertThat(mavenPs1)
                .contains("expected manifest output was not created", "expected results output was not created");

        String gradleInit = Files.readString(root.resolve("adapters/gradle/veridger-init.gradle"), StandardCharsets.UTF_8);
        assertThat(gradleInit)
                .as("veridger-init.gradle must be configuration-cache safe (no doFirst referencing tasks) and respect multi-project outputs")
                .doesNotContain("discoverTask.doFirst")
                .contains("resolveMultiProjectTarget");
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
    @DisplayName("JS adapter regression suite (adapters/js/test_adapters.js) executes under Node.js and passes cleanly")
    void jsAdapterRegressionSuitePassesUnderNode() throws Exception {
        Path script = repoRoot().resolve("adapters/js/test_adapters.js");
        ProcessBuilder pb = new ProcessBuilder("node", script.toString())
                .directory(repoRoot().toFile())
                .redirectErrorStream(true);
        Process proc;
        try {
            proc = pb.start();
        } catch (IOException noNode) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "node executable not available: " + noNode.getMessage());
            return;
        }
        String output = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        boolean finished = proc.waitFor(60, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(finished).as("node adapters/js/test_adapters.js timed out:\n%s", output).isTrue();
        assertThat(proc.exitValue()).as("node adapters/js/test_adapters.js failed:\n%s", output).isZero();
        assertThat(output).contains("JS ADAPTER TESTS PASSED");
    }

    private static boolean isInSkippedDir(Path base, Path file) {
        for (Path part : base.relativize(file)) {
            if (SKIPPED_DIRS.contains(part.toString())) {
                return true;
            }
        }
        return false;
    }
}
