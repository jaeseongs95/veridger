// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** Every package of every source set of every module, the build logic included, declares its types as not null by default. */
@VeridgerKind("UNIT")
class NullMarkedRulesTest {

    /** The annotation of the package itself: at the start of a line, so not in a comment. */
    private static final Pattern NULL_MARKED = Pattern.compile(
            "(?m)^@(?:org\\.jspecify\\.annotations\\.)?NullMarked\\s+package\\s");

    /** The package folders {@code <module>/src/<source set>/java/...} that hold a Java file. */
    private static Set<Path> packages(Path root) throws IOException {
        Set<Path> packages = new TreeSet<>();
        try (Stream<Path> modules = Files.list(root)) {
            for (Path src : modules.map(module -> module.resolve("src")).filter(Files::isDirectory).toList()) {
                try (Stream<Path> files = Files.walk(src)) {
                    files.filter(file -> file.toString().endsWith(".java"))
                            .filter(file -> src.relativize(file).getName(1).equals(Path.of("java")))
                            .forEach(file -> packages.add(file.getParent()));
                }
            }
        }
        return packages;
    }

    private static boolean isNullMarked(Path folder) throws IOException {
        Path info = folder.resolve("package-info.java");
        return Files.isRegularFile(info) && NULL_MARKED.matcher(Files.readString(info)).find();
    }

    private static List<String> unmarked(Path root) throws IOException {
        List<String> unmarked = new ArrayList<>();
        for (Path folder : packages(root)) {
            if (!isNullMarked(folder)) {
                unmarked.add(root.relativize(folder).toString().replace('\\', '/'));
            }
        }
        return unmarked;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7020")
    @Test
    @DisplayName("Every package of every source set, tests and build logic included, has a package-info.java with @NullMarked")
    void everyPackageIsNullMarked() throws IOException {
        Path root = BuildScriptRulesTest.repoRoot();

        assertThat(packages(root)).as("the packages of main code, of tests and of the build logic were found")
                .contains(root.resolve("ledger-domain/src/main/java/org/veridger/domain/value"),
                        root.resolve("ledger-arch-checks/src/test/java/org/veridger/archchecks"),
                        root.resolve("build-logic/src/test/java/org/veridger/gradle"));
        assertThat(unmarked(root)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7021")
    @Test
    @DisplayName("Negative control: a package without a package-info.java, or with the annotation in a comment only, is found in any source set")
    void aPackageWithoutTheAnnotationIsFound(@TempDir Path root) throws IOException {
        write(root, "a/src/main/java/p/package-info.java", "/** Text. */\n@NullMarked\npackage p;\n");
        write(root, "a/src/main/java/p/A.java", "package p;\n");
        write(root, "a/src/test/java/p/ATest.java", "package p;\n");
        write(root, "b/src/processTest/java/q/package-info.java", "// @NullMarked\npackage q;\n");
        write(root, "b/src/test/resources/r/Sample.java", "package r;\n");

        assertThat(unmarked(root)).containsExactly("a/src/test/java/p", "b/src/processTest/java/q");
    }

    private static void write(Path root, String file, String text) throws IOException {
        Path path = root.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }
}
