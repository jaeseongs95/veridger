// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The Java source roots of the module a test runs in (its working directory is the module directory, as Gradle starts it): the source
 * rules read the main code and the code of every test suite ({@code src/<source set>/java}), whichever suites the module has.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ModuleSources {

    /** The main code of the module. */
    public static final Path MAIN_JAVA = Path.of("src", "main", "java");

    /** The source roots of all source sets of the module, main first, then the others by name. */
    public static Path[] allJavaRoots() {
        try (Stream<Path> sourceSets = Files.list(Path.of("src"))) {
            return Stream.concat(Stream.of(MAIN_JAVA), sourceSets.map(set -> set.resolve("java"))
                            .filter(root -> !root.equals(MAIN_JAVA) && Files.isDirectory(root)).sorted())
                    .toArray(Path[]::new);
        } catch (IOException e) {
            throw new UncheckedIOException("the source sets of the module (src) cannot be listed from " + Path.of("").toAbsolutePath(), e);
        }
    }
}
