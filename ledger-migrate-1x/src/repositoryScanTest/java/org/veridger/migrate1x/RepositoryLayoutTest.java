// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x;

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

/**
 * M1X-001 and M1X-006: the module of the tool is part of the build, builds its own jar, uses only the modules below it, and no other
 * module uses it. The repository root is passed in by the build ({@code ledger.docs.root}), never guessed.
 */
class RepositoryLayoutTest {

    private static final Path ROOT = Path.of(System.getProperty("ledger.docs.root"));
    private static final String MODULE = "ledger-migrate-1x";
    /**
     * The modules of the body that the tool uses (the domain and the database come with the application module; ledger-cli is used
     * for its command line machinery and secret store, without its libraries; ledger-seed gives the installation defaults, such as
     * the instance name).
     */
    private static final Set<String> USED = Set.of(":ledger-application", ":ledger-attestation", ":ledger-domain",
            ":ledger-database", ":ledger-cli", ":ledger-seed");
    /** The shared test support of every module: its tests may use it, the tool itself never. */
    private static final String TEST_PLATFORM = ":ledger-test-platform";
    private static final Pattern PROJECT = Pattern.compile("project\\((?:path\\s*=\\s*)?\"(:[a-z0-9-]+)\"");
    /** A line of a build script that adds a dependency to a configuration of the tests (testImplementation, integrationTestImplementation and the like). */
    private static final Pattern TEST_CONFIGURATION = Pattern.compile("^\\s*(?:test|[a-z]+Test)[A-Za-z]*\\(");
    /** An import of a class of the tool, or a class of the tool named with its package. */
    private static final Pattern USES_THE_TOOL = Pattern.compile(
            "\\bimport\\s+(?:static\\s+)?org\\.veridger\\.migrate1x\\b|\\borg\\.veridger\\.migrate1x\\.[A-Z]");

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    @DisplayName("M1X-001 the module is included in settings.gradle.kts, its application jar is ledger-migrate-1x.jar, and it uses only the domain, database, application, attestation, command line and seed modules (its tests the test platform as well)")
    void m1x001_theModuleIsBuiltAsItsOwnJar() {
        assertThat(read(ROOT.resolve("settings.gradle.kts"))).contains("\"" + MODULE + "\"");
        String build = read(ROOT.resolve(MODULE).resolve("build.gradle.kts"));
        assertThat(build).contains("archiveFileName = \"ledger-migrate-1x.jar\"");
        List<String> used = new ArrayList<>();
        Matcher matcher = PROJECT.matcher(build);
        while (matcher.find()) {
            used.add(matcher.group(1));
        }
        assertThat(used).isNotEmpty().allMatch(module -> USED.contains(module) || TEST_PLATFORM.equals(module));
        assertThat(build.lines().filter(line -> line.contains("\"" + TEST_PLATFORM + "\"")))
                .as("the test platform is a dependency of the tests only").allMatch(line -> TEST_CONFIGURATION.matcher(line).find());
        assertThat(read(ROOT.resolve(MODULE).resolve("src/main/java/org/veridger/migrate1x/Migrate1xApplication.java")))
                // a main of Java 25: the launcher of the jar finds it whatever its access (getDeclaredMethod)
                .contains("static void main(String[] args)");
    }

    @Test
    @DisplayName("M1X-006 no build script of another module names ledger-migrate-1x (the system test excepted: it starts the jar) and no main source of another module imports org.veridger.migrate1x")
    void m1x006_nothingUsesTheTool() throws IOException {
        List<String> problems = new ArrayList<>();
        try (Stream<Path> modules = Files.list(ROOT)) {
            for (Path module : modules.filter(p -> p.getFileName().toString().startsWith("ledger-")).sorted().toList()) {
                String name = module.getFileName().toString();
                if (name.equals(MODULE)) {
                    continue;
                }
                Path build = module.resolve("build.gradle.kts");
                if (!name.equals("ledger-system-test") && !name.equals("ledger-arch-checks")
                        && Files.isRegularFile(build) && read(build).contains("\":" + MODULE + "\"")) {
                    problems.add(build + " names " + MODULE);
                }
                Path sources = module.resolve("src/main/java");
                if (Files.isDirectory(sources)) {
                    try (Stream<Path> files = Files.walk(sources)) {
                        for (Path file : files.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                            if (USES_THE_TOOL.matcher(read(file)).find()) {
                                problems.add(file + " imports org.veridger.migrate1x");
                            }
                        }
                    }
                }
            }
        }
        assertThat(problems).isEmpty();
    }
}
