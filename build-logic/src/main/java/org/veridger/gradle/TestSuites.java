// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.gradle.api.Project;

/**
 * The test suites by size (ADR "target test structure"). The built-in suite {@code test} holds the small tests: one JVM, files only
 * under a temporary directory, no database, no child process, no network, no Spring context.
 */
public final class TestSuites {

    /** Medium tests: the real test PostgreSQL instance, the Spring context catalog, loopback HTTP. */
    static final String INTEGRATION = "integrationTest";
    /** Tests that start child processes: child JVMs, cmd, PowerShell, sh, a headless browser. */
    static final String PROCESS = "processTest";
    /** Tests that read the files of the repository as text (documents, sources, build files); their inputs are the scanned files. */
    static final String REPOSITORY_SCAN = "repositoryScanTest";

    /**
     * Large tests: the packaged jars of the product started as one installation (the system under test), on the test PostgreSQL
     * instance; a test class starts its installation once.
     */
    static final String SYSTEM = "systemTest";

    static final List<String> NAMES = List.of(INTEGRATION, PROCESS, REPOSITORY_SCAN, SYSTEM);

    /** The suites that never open the test database. */
    static final Set<String> DATABASE_FREE = Set.of(PROCESS, REPOSITORY_SCAN);

    private TestSuites() {
    }

    /**
     * The paths of the test tasks that every module of the build has, for a task that runs after them. Only the names of the modules
     * are read: a project that looks into the tasks of another one could not be configured beside it.
     */
    public static List<String> ofEveryModule(Project project) {
        return project.getRootProject().getChildProjects().keySet().stream()
                .flatMap(module -> Stream.concat(Stream.of("test"), NAMES.stream()).map(suite -> ":" + module + ":" + suite)).toList();
    }
}
