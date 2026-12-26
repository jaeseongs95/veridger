// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing.database;

import java.nio.file.Files;
import java.nio.file.Path;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The PostgreSQL JDBC driver as the sample driver of the tests that register a driver by its jar path (the loader of the
 * product reads a jar and a class name). The path of the jar is passed in by the build ({@value #JAR_PROPERTY}, resolved by
 * Gradle from a test-only configuration), never guessed from a cache directory.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class PostgresDriver {

    /** The system property that carries the path of the driver jar. */
    public static final String JAR_PROPERTY = "ledger.test.postgres-jar";

    /** The driver class of the jar. */
    public static final String CLASS_NAME = "org.postgresql.Driver";

    /**
     * The path of the driver jar.
     *
     * @throws IllegalStateException naming the property when it is not set or the file does not exist
     */
    public static Path jar() {
        String path = System.getProperty(JAR_PROPERTY);
        if (path == null || path.isBlank()) {
            throw new IllegalStateException("the test property " + JAR_PROPERTY + " is not set (the root build.gradle.kts "
                    + "passes the path of the PostgreSQL driver jar to the test JVM)");
        }
        Path jar = Path.of(path);
        if (!Files.isRegularFile(jar)) {
            throw new IllegalStateException("the jar of the test property " + JAR_PROPERTY + " does not exist: " + jar);
        }
        return jar;
    }
}
