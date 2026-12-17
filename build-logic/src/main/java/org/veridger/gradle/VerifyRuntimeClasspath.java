// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import java.util.List;
import java.util.Set;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.TaskAction;

/**
 * Fails when a forbidden artifact is on the runtime classpath of the module. The resolved artifacts of the runtime classpath are an
 * input (a provider that Gradle evaluates when it needs the value), so the task reads neither the project nor a configuration while it
 * runs and works with the configuration cache.
 */
public abstract class VerifyRuntimeClasspath extends DefaultTask {

    /**
     * No JDBC driver, JPA, migration tool, Lombok or CLI framework on any runtime classpath. "org.hibernate.orm" (not "org.hibernate"):
     * the Jakarta Validation implementation is org.hibernate.validator, which is allowed; the ORM stays forbidden.
     */
    static final List<String> FORBIDDEN_RUNTIME = List.of(
            "org.postgresql", "com.h2database", "com.mysql", "org.mariadb.jdbc", "com.oracle.database.jdbc",
            "com.microsoft.sqlserver", "org.liquibase", "org.flywaydb", "org.hibernate.orm", "jakarta.persistence",
            "org.projectlombok", "info.picocli", "org.springframework.shell", "org.zeroturnaround");

    /**
     * Single exception: the H2 driver on ledger-seed and ledger-cli only, solely for reading the packaged installation seed bundle that
     * `ledger-cli setup` copies into the operator's DBMS. The product refuses to register H2 as a ledger database, and the MCP server
     * and admin web carry zero JDBC drivers (verified by the packaged system tests).
     */
    static final String EMBEDDED_DRIVER_GROUP = "com.h2database";
    static final Set<String> EMBEDDED_DRIVER_MODULES = Set.of("ledger-seed", "ledger-cli");

    /**
     * The test platform is test code only: the support that the tests of every module share. It connects to the test PostgreSQL
     * instance, so its runtime classpath holds the PostgreSQL driver; in return no module may have it on the runtime classpath of its
     * main code ({@link #getRuntimeProjects()}).
     */
    static final String TEST_PLATFORM = ":ledger-test-platform";
    static final String TEST_PLATFORM_DRIVER_GROUP = "org.postgresql";

    @Input
    public abstract Property<String> getModuleName();

    /** group:name:version of every external artifact on the runtime classpath. */
    @Input
    public abstract SetProperty<String> getRuntimeArtifacts();

    @Input
    public abstract SetProperty<String> getForbiddenGroups();

    /** The paths of the projects of the build on the runtime classpath. */
    @Input
    public abstract SetProperty<String> getRuntimeProjects();

    /** Groups that are allowed on this module although they are forbidden on the others (the H2 driver of the seed bundle). */
    @Input
    public abstract SetProperty<String> getAllowedGroups();

    @TaskAction
    public void verify() {
        Set<String> allowed = getAllowedGroups().get();
        Set<String> forbidden = getForbiddenGroups().get();
        String module = getModuleName().get();
        List<String> problems = getRuntimeArtifacts().get().stream().sorted().filter(coordinates -> {
            String group = coordinates.substring(0, coordinates.indexOf(':'));
            return !allowed.contains(group) && forbidden.stream().anyMatch(f -> group.equals(f) || group.startsWith(f + "."));
        }).map(coordinates -> module + ": " + coordinates).toList();
        if (getRuntimeProjects().get().contains(TEST_PLATFORM)) {
            problems = new java.util.ArrayList<>(problems);
            problems.add(module + ": project " + TEST_PLATFORM + " (test code only)");
        }
        if (!problems.isEmpty()) {
            throw new GradleException("forbidden runtime dependencies: " + problems);
        }
    }
}
