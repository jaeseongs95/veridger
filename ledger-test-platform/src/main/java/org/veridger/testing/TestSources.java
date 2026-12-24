// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The Java source roots of the tests of the module that runs the scan (the working directory of a test JVM is its module): one per
 * test suite that the module has, so a rule over the test sources reads the tests of every size.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TestSources {

    /** The suites by size, in the order of their size. */
    public static final List<String> SUITES = List.of("test", "integrationTest", "processTest", "repositoryScanTest",
            "systemTest");

    /** {@code src/<suite>/java} of every suite of the module that exists. */
    public static Path[] javaRoots() {
        return SUITES.stream().map(suite -> Path.of("src", suite, "java")).filter(Files::isDirectory).toArray(Path[]::new);
    }

    /** The main sources first, then {@link #javaRoots()}. */
    public static Path[] mainAndTestJavaRoots() {
        return Stream.concat(Stream.of(Path.of("src", "main", "java")), Stream.of(javaRoots())).toArray(Path[]::new);
    }
}
