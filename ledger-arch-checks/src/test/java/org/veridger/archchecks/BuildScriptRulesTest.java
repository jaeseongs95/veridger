// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Cross-module Gradle build script rules (ARC-BLD): no hardcoded BOM-managed dependency versions and no forbidden
 * libraries declared in any module script.
 */
@VeridgerKind("UNIT")
class BuildScriptRulesTest {

    private static final Pattern HARDCODED_BOM_COORD = Pattern.compile(
            "\"(org\\.springframework(?:\\.[a-z0-9-]+)*|tools\\.jackson(?:\\.[a-z0-9-]+)*|org\\.postgresql|org\\.junit(?:\\.[a-z0-9-]+)*|org\\.assertj|org\\.awaitility):[a-zA-Z0-9._-]+:[^\"\\s]+\"");
    private static final List<String> BANNED_TOKENS = List.of(
            "org.flywaydb", "org.liquibase", "org.hibernate.orm", "info.picocli",
            "org.springframework.shell");

    static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        while (current != null) {
            if (Files.isRegularFile(current.resolve("settings.gradle.kts"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("settings.gradle.kts not found from working directory");
    }

    private static List<Path> moduleBuildScripts() {
        Path root = repoRoot();
        try (Stream<Path> dirs = Files.list(root)) {
            return dirs.filter(Files::isDirectory)
                    .map(dir -> dir.resolve("build.gradle.kts"))
                    .filter(Files::isRegularFile)
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1702")
    @Test
    @DisplayName("No module build.gradle.kts pins a version on a BOM-managed coordinate")
    void noManualVersionsOnBomManagedDependencies() throws IOException {
        List<String> problems = new ArrayList<>();
        for (Path script : moduleBuildScripts()) {
            String text = Files.readString(script);
            Matcher matcher = HARDCODED_BOM_COORD.matcher(text);
            while (matcher.find()) {
                problems.add(script.getParent().getFileName() + "/build.gradle.kts: " + matcher.group());
            }
        }
        assertThat(problems).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1703")
    @Test
    @DisplayName("No module build.gradle.kts declares a banned ORM, migration, or CLI dependency")
    void noBannedDependenciesInBuildScripts() throws IOException {
        List<String> problems = new ArrayList<>();
        for (Path script : moduleBuildScripts()) {
            String text = Files.readString(script);
            for (String banned : BANNED_TOKENS) {
                if (text.contains(banned)) {
                    problems.add(script.getParent().getFileName() + "/build.gradle.kts mentions " + banned);
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    /**
     * What reads or changes another project than the one a script is applied to. Walking the projects through childProjects and
     * reading their names and folders is free: <a href="https://docs.gradle.org/current/userguide/isolated_projects.html">Isolated
     * Projects</a> allows the traversal and the immutable data of another project, and nothing else of it is read.
     */
    private static final Pattern OTHER_PROJECT = Pattern.compile("\\b(?:allprojects|subprojects|evaluationDependsOn|projectsEvaluated)\\b"
            + "|\\bget(?:Allprojects|Subprojects)\\(|\\brootProject\\.(?!childProjects\\b)"
            + "|\\bgetRootProject\\(\\)\\.(?!getChildProjects\\b)"
            + "|\\bapply\\s*\\(\\s*from\\b|\\bproject\\(\"[^\"]*\"\\)\\.");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8047")
    @Test
    @DisplayName("no build script, convention plugin or script of the Gradle adapter reads or changes another project, so projects can be configured apart from each other")
    void noScriptReachesIntoAnotherProject() throws IOException {
        Path root = repoRoot();
        List<Path> scripts = new ArrayList<>(moduleBuildScripts());
        scripts.add(root.resolve("build.gradle.kts"));
        scripts.add(root.resolve("adapters/gradle/veridger-init.gradle"));
        scripts.add(root.resolve("adapters/gradle/veridger-tests.gradle"));
        scripts.add(root.resolve(".github/scripts/configure-nexus-gradle-mirror.sh"));
        try (Stream<Path> plugins = Files.walk(root.resolve("build-logic/src/main/java"))) {
            plugins.filter(file -> file.toString().endsWith(".java")).forEach(scripts::add);
        }
        List<String> problems = new ArrayList<>();
        for (Path script : scripts) {
            // the tests of the build logic take the adapter as it stands: its script is applied to that build and changes no other
            String text = Files.readString(script).replace("apply(from = \"../adapters/gradle/veridger-tests.gradle\")", "");
            OTHER_PROJECT.matcher(text).results()
                    .forEach(found -> problems.add(root.relativize(script) + ": " + found.group()));
        }
        assertThat(problems).isEmpty();
    }
}
