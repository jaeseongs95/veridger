// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The tests set and remove the variables of a child process through {@code ChildEnvironment} of the shared test fixtures, never
 * through the plain map of {@link ProcessBuilder#environment()}: Windows matches the names of variables without case, the map
 * keeps each name as it is written, and the shell that started the build decides the case of the inherited names. A plain
 * {@code put} adds a second variable next to an inherited one of another case, a plain {@code remove} leaves it in place.
 */
class ChildEnvironmentRulesTest {

    /** A put, putAll or remove straight on the map of a process builder, also as a method reference. */
    private static final Pattern PLAIN_CHANGE = Pattern.compile(
            "\\.environment\\(\\)\\s*(?:\\.\\s*(?:put|putAll|remove)\\s*\\(|::\\s*(?:put|putAll|remove)\\b)");

    /** Text literals and line comments, which hold text but are not code. */
    private static final Pattern NOT_CODE = Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"|//.*$");

    /**
     * The files that may change the map themselves, each with the number of such changes and the reason. The test of the installer
     * sandbox makes three names of PATH on purpose, to show that the sandbox keeps one; the system tests have no access to the
     * fixtures and put only names whose whole family (LEDGER_, SPRING_) they removed without case just before.
     */
    private static final Map<String, Integer> ALLOWED = Map.of(
            "ledger-cli/src/processTest/java/org/veridger/cli/docs/InstallerSandboxTest.java", 3,
            "ledger-system-test/src/systemTest/java/org/veridger/system/JavaProcess.java", 1);

    private static List<Path> testSources(Path root) {
        try (Stream<Path> modules = Files.list(root)) {
            List<Path> sources = new ArrayList<>();
            for (Path module : modules.filter(Files::isDirectory).sorted().toList()) {
                Path src = module.resolve("src");
                if (!Files.isDirectory(src)) {
                    continue;
                }
                List<Path> sourceSets;
                try (Stream<Path> sets = Files.list(src)) {
                    sourceSets = sets.filter(Files::isDirectory)
                            .filter(dir -> !"main".equals(dir.getFileName().toString()))
                            .sorted()
                            .toList();
                }
                for (Path sourceSet : sourceSets) {
                    Path java = sourceSet.resolve("java");
                    if (Files.isDirectory(java)) {
                        try (Stream<Path> files = Files.walk(java)) {
                            files.filter(file -> file.toString().endsWith(".java")).sorted().forEach(sources::add);
                        }
                    }
                }
            }
            return sources;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The places of the plain changes in the code of this text (literals and comments left out), as {@code <line>: <text>}. */
    static List<String> plainChanges(String text) {
        List<String> found = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].strip();
            if (line.startsWith("*") || line.startsWith("/*")) {
                continue;
            }
            if (PLAIN_CHANGE.matcher(NOT_CODE.matcher(line).replaceAll("\"\"")).find()) {
                found.add((i + 1) + ": " + line);
            }
        }
        return found;
    }

    @Test
    @DisplayName("HEI-04 no test source puts, adds or removes a variable of a child process through the plain map of ProcessBuilder.environment(); the two files that must are named with their number of changes")
    void childVariablesGoThroughChildEnvironment() throws IOException {
        Path root = BuildScriptRulesTest.repoRoot();
        List<String> problems = new ArrayList<>();
        int scanned = 0;
        for (Path file : testSources(root)) {
            scanned++;
            String relative = root.relativize(file).toString().replace('\\', '/');
            List<String> changes = plainChanges(Files.readString(file, StandardCharsets.UTF_8));
            int allowed = ALLOWED.getOrDefault(relative, 0);
            if (changes.size() != allowed) {
                problems.add(relative + " (allowed " + allowed + "): " + changes);
            }
        }
        assertThat(scanned).as("the test sources were found").isGreaterThan(500);
        assertThat(problems).isEmpty();
    }

    @Test
    @DisplayName("HEI-04 the rule finds a put, a putAll and a remove on the map and as a method reference, and not the calls of ChildEnvironment, a text literal, a comment or a line of a doc comment")
    void theRuleFindsEveryForm() {
        String text = String.join("\n",
                "builder.environment().put(\"A\", \"1\");",
                "builder.environment() .putAll(env);",
                "List.of(\"X\").forEach(builder.environment()::remove);",
                "ChildEnvironment.put(builder.environment(), \"A\", \"1\");",
                "ChildEnvironment.remove(builder.environment(), \"X\");",
                "builder.environment().get(\"A\");",
                "String code = \"builder.environment().put(\\\"A\\\", x)\"; // builder.environment().remove(\"A\")",
                " * {@code builder.environment().put}");
        assertThat(plainChanges(text)).containsExactly("1: builder.environment().put(\"A\", \"1\");",
                "2: builder.environment() .putAll(env);", "3: List.of(\"X\").forEach(builder.environment()::remove);");
    }
}
