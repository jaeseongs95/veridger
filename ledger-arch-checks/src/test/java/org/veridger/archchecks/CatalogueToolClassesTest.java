// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The rows of docs/testing/TEST_CASES.md name the classes of the MCP tools that exist (I-0192). When the tools were split into
 * one class each, three rows kept naming the removed multi-tool classes, and the row check of I-0130 does not read the text of
 * a row. Here every class name in a code span of a row that ends in {@code Tool} or {@code Tools} has to be a type declared
 * in a Java source of the repository; an annotation ({@code @McpTool}) and a row marked {@code **removed by ...:**}, which
 * keeps the old wording on purpose, are left out.
 */
class CatalogueToolClassesTest {

    private static final Pattern CODE_SPAN = Pattern.compile("`([^`]+)`");
    private static final Pattern TOOL_CLASS = Pattern.compile("(?<![@A-Za-z0-9_$])([A-Z][A-Za-z0-9]*Tools?)(?![A-Za-z0-9_])");
    private static final Pattern DECLARATION = Pattern.compile(
            "\\b(?:class|interface|enum|record|@interface)\\s+([A-Z][A-Za-z0-9_]*)");
    private static final Set<String> SKIPPED_DIRECTORIES = Set.of(".git", ".gradle", ".idea", "build", "node_modules");

    /** The names in the rows that no Java source declares, each with its line. */
    static List<String> unknownToolClasses(Path catalogue, List<Path> sources) throws IOException {
        Set<String> declared = new HashSet<>();
        for (Path source : sources) {
            Matcher declaration = DECLARATION.matcher(Files.readString(source));
            while (declaration.find()) {
                declared.add(declaration.group(1));
            }
        }
        List<String> unknown = new ArrayList<>();
        List<String> lines = Files.readAllLines(catalogue);
        for (int index = 0; index < lines.size(); index++) {
            String line = lines.get(index);
            if (!line.startsWith("|") || line.contains("| **removed by ")) {
                continue;
            }
            Matcher span = CODE_SPAN.matcher(line);
            while (span.find()) {
                Matcher name = TOOL_CLASS.matcher(span.group(1));
                while (name.find()) {
                    if (!declared.contains(name.group(1))) {
                        unknown.add(name.group(1) + " (line " + (index + 1) + ")");
                    }
                }
            }
        }
        return unknown;
    }

    /** Every Java source below the root, outside the directories of builds and tools. */
    private static List<Path> javaSources(Path root) throws IOException {
        List<Path> files = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                boolean skipped = !dir.equals(root) && SKIPPED_DIRECTORIES.contains(dir.getFileName().toString());
                return skipped ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (file.getFileName().toString().endsWith(".java")) {
                    files.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        files.sort(null);
        return files;
    }

    @Test
    @DisplayName("I0192-01: every Tool or Tools class that a row of TEST_CASES.md names in code is declared in the repository")
    void theCatalogueNamesExistingToolClasses() throws IOException {
        Path root = BuildScriptRulesTest.repoRoot();

        assertThat(unknownToolClasses(root.resolve("docs/testing/TEST_CASES.md"), javaSources(root)))
                .as("tool classes that the catalogue names and no source declares").isEmpty();
    }

    @Test
    @DisplayName("I0192-02: a row naming a removed tool class is reported with its line; a declared class, an annotation and a removed row are not")
    void theRuleCatchesARemovedToolClass(@TempDir Path directory) throws IOException {
        Path catalogue = Files.writeString(directory.resolve("TEST_CASES.md"), """
                | ID | Level | Given | When | Then |
                |---|---|---|---|---|
                | A-01 | UNIT | the detail limit of `ReadTools` | read | `LedgerGetTool.call` |
                | A-02 | UNIT | `@McpTool` methods | scan | `GoneTools.Input.command(key)` |
                | A-03 | UNIT | **removed by X:** `GoneTools` | read | then |
                ReadTools outside a table and outside code
                """);
        Path source = Files.writeString(directory.resolve("Sample.java"), """
                package sample;

                final class LedgerGetTool {
                }
                """);

        assertThat(unknownToolClasses(catalogue, List.of(source))).containsExactly("ReadTools (line 3)", "GoneTools (line 4)");
    }
}
