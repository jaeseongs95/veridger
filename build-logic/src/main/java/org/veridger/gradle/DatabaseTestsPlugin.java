// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.testing.Test;

/**
 * The tests of a module that use the test PostgreSQL instance. Each setting is a Gradle property whose default is the test database of
 * {@code dev/test-db/compose.yaml} (the server, accounts and database of the CI test database, on 127.0.0.1:55432), and reaches the test
 * JVM as a system property; another instance is named on the command line or in ~/.gradle/gradle.properties. The two password file
 * properties carry the PATH of a one-line file only, by default the published test passwords of that folder: the test support reads the
 * file, and the value is never a property, a log line or a message. A test that cannot reach the database fails; it is not skipped.
 */
public class DatabaseTestsPlugin implements Plugin<Project> {

    /** The test database of dev/test-db/compose.yaml. */
    static final Map<String, String> TEST_DATABASE = defaults();

    /** The test JVMs of an integration test task at the same time, unless -Pledger.test.forks says otherwise. */
    static final int INTEGRATION_FORKS = 2;

    /** The password file properties and their default files, relative to the root of the repository. */
    static final Map<String, String> PASSWORD_FILES = Map.of("ledger.test.jdbc-password-file", "dev/test-db/owner.pw",
            "ledger.test.app-password-file", "dev/test-db/app.pw");

    /**
     * Test tasks of a database module, outside the suites by size, that never open the test database: serverTest of ledger-cli runs
     * mcp-check against an in-process embedded Tomcat without a database. They get no database settings and do not hold the test
     * database service, so they run beside the database tasks and stay cacheable.
     */
    static final Set<String> DATABASE_FREE_TEST_TASKS = Set.of("serverTest");

    private static Map<String, String> defaults() {
        Map<String, String> defaults = new LinkedHashMap<>();
        defaults.put("ledger.test.jdbc-url", "jdbc:postgresql://127.0.0.1:55432/ledger_test");
        defaults.put("ledger.test.jdbc-user", "ledger_test");
        defaults.put("ledger.test.app-user", "ledger_test_app");
        return Map.copyOf(defaults);
    }

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply(JavaModulePlugin.class);

        // Up to 2 database test tasks run concurrently by default (override via -Pledger.test.dbParallel=N, e.g. 1 for a tightly
        // connection-limited role).
        int dbParallel = BuildProperties.ledgerTestProperty(project, "ledger.test.dbParallel")
                .map(value -> BuildProperties.positiveInt("ledger.test.dbParallel", value)).orElse(2);
        Provider<TestDatabaseService> testDatabase = project.getGradle().getSharedServices()
                .registerIfAbsent("ledgerTestDatabase", TestDatabaseService.class, spec -> spec.getMaxParallelUsages().set(dbParallel));

        // The PostgreSQL JDBC driver jar, for the tests that register a driver jar by its path (the test selects the one jar).
        // Test-only: no runtime classpath of any module has a driver (verifyRuntimeClasspath).
        Configuration postgresDriverJar = project.getConfigurations().create("postgresDriverJar", configuration -> {
            configuration.setCanBeConsumed(false);
            configuration.setCanBeResolved(true);
        });
        project.getDependencies().add(postgresDriverJar.getName(),
                project.getDependencies().platform(Catalog.SPRING_BOOT_BOM));
        project.getDependencies().add(postgresDriverJar.getName(), Catalog.POSTGRESQL);

        // The small tests (src/test) of a module whose tests are split by size never open the test database: the integration tests
        // (src/integrationTest) do. Until a module is split, its built-in suite holds its database tests.
        project.getTasks().withType(Test.class).configureEach(test -> {
            if (DATABASE_FREE_TEST_TASKS.contains(test.getName()) || TestSuites.DATABASE_FREE.contains(test.getName())
                    || test.getName().equals("test") && project.file("src/" + TestSuites.INTEGRATION + "/java").isDirectory()) {
                return;
            }
            TEST_DATABASE.forEach((name, fallback) ->
                    test.systemProperty(name, BuildProperties.ledgerTestProperty(project, name).orElse(fallback)));
            // a path that is not absolute is resolved against the repository root, not the folder of the test JVM (the module)
            PASSWORD_FILES.forEach((name, fallback) -> test.systemProperty(name, project.getRootDir().toPath()
                    .resolve(BuildProperties.ledgerTestProperty(project, name).orElse(fallback)).toString()));
            // The path of the PostgreSQL JDBC driver jar (test-only configuration), for the tests that register a driver. The version
            // comes from the Boot BOM (a platform needs the transitive resolution); the driver jar is the file named postgresql-<version>.jar
            // among the resolved files.
            JarPathProperty driverJar = project.getObjects().newInstance(JarPathProperty.class);
            driverJar.getJars().from(postgresDriverJar);
            driverJar.getPropertyName().set("ledger.test.postgres-jar");
            driverJar.getFilePrefix().set("postgresql-");
            test.getJvmArgumentProviders().add(driverJar);
            // A test of a database is never up to date and never taken from or stored in the build cache: the state of the database is an
            // input that Gradle cannot see. Both are stated; the build cache does not look at upToDateWhen.
            test.getOutputs().upToDateWhen(_ -> false);
            test.getOutputs().doNotCacheIf("the state of the test database is an input that Gradle cannot see", _ -> true);
            test.usesService(testDatabase);
            // The integration tests run in two test JVMs at the same time, each with databases of its own copied from the template and
            // its tests one after the other (the Spring and database tests are never run at the same time in one JVM). Two keep the
            // connections of a run within the budget of the test instance (max_connections 100) while another database task runs
            // beside them; -Pledger.test.forks=N sets another number for every test task.
            if (test.getName().equals(TestSuites.INTEGRATION) && BuildProperties.ledgerTestProperty(project, "ledger.test.forks").isEmpty()) {
                test.setMaxParallelForks(INTEGRATION_FORKS);
            }
        });
    }
}
