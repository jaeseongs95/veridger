// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import info.solidsoft.gradle.pitest.PitestPluginExtension;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.gradle.api.Buildable;
import org.gradle.api.GradleException;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.api.tasks.testing.Test;
import org.gradle.jvm.tasks.Jar;

/**
 * PIT (Pitest) mutation testing of a core pure-Java module, in addition to JaCoCo line and branch coverage. The PIT plugin is applied
 * only when a build asks for it (the task pitest or -Ppitest=true), so an ordinary build neither configures nor resolves it.
 */
public class MutationTestsPlugin implements Plugin<Project> {

    /** The settings veridger.* with which adapters/gradle/veridger-tests.gradle has the test tasks write their files for the ledger. */
    private static final Set<String> LEDGER_FILES = Set.of("manifest.out", "results.out", "parts.dir", "project.root", "framework",
            "tool.name", "suite", "variant", "source.roots");

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply(JavaModulePlugin.class);
        boolean requested = project.getGradle().getStartParameter().getTaskNames().stream()
                .anyMatch(name -> Objects.equals(name, "pitest") || name.endsWith(":pitest"))
                || project.getProviders().gradleProperty("pitest").map(value -> value.equalsIgnoreCase("true")).getOrElse(false);
        if (!requested) {
            return;
        }
        project.getPluginManager().apply("info.solidsoft.pitest");
        project.getExtensions().configure(PitestPluginExtension.class, pitest -> {
            pitest.getPitestVersion().set(Catalog.PITEST_VERSION);
            pitest.getJunit5PluginVersion().set(Catalog.PITEST_JUNIT5_VERSION);
            // Every module has the launcher of JUnit on its test classpath. The plugin would look for its version in a copy of the test
            // dependencies that lacks the exclusions of JavaModulePlugin, and would resolve a library that this build does not take.
            pitest.getAddJUnitPlatformLauncher().set(false);
            pitest.getTargetClasses().set(Set.of(project.getProviders().gradleProperty("pitestClasses").getOrElse("org.veridger.*").split(",")));
            // A module is also kept by the tests of the modules that use it: -PpitestModule names the module whose classes are
            // changed while the tests of this one run.
            String module = project.getProviders().gradleProperty("pitestModule").getOrElse(project.getName());
            if (!module.equals(project.getName())) {
                pitest.getAdditionalMutableCodePaths().add(project.provider(() -> project.project(":" + module).getTasks()
                        .named("jar", Jar.class).get().getArchiveFile().get().getAsFile()));
            }
            pitest.getTargetTests().set(Set.of("org.veridger.*Test"));
            pitest.getThreads().set(project.getProviders().gradleProperty("pitestThreads").map(Integer::valueOf).getOrElse(2));
            pitest.getOutputFormats().set(Set.of("XML", "HTML"));
            pitest.getTimestampedReports().set(false);
            // The mutants are run by the small tests and, where the module has them, its integration tests (src/integrationTest/java)
            // and its process tests (src/processTest/java): a database module proves much of its logic on the test database, and the
            // client of the hook proves its launcher with programs it starts. The JVM of the mutants gets what the test tasks of those
            // suites give theirs. That includes system properties such as the test database settings, JVM arguments such as native
            // access, and the values of their argument providers such as the path of a driver jar. These are read when PIT starts,
            // without a Java agent of the coverage report.
            List<String> suites = new java.util.ArrayList<>(List.of("test"));
            for (String suite : List.of(TestSuites.INTEGRATION, TestSuites.PROCESS)) {
                if (project.file("src/" + suite + "/java").isDirectory()) {
                    suites.add(suite);
                }
            }
            SourceSetContainer sourceSets = project.getExtensions().getByType(SourceSetContainer.class);
            pitest.getTestSourceSets().set(suites.stream().map(sourceSets::getByName).toList());
            pitest.getJvmArgs().set(project.provider(() -> {
                Set<String> arguments = new java.util.LinkedHashSet<>(List.of("-Duser.timezone=UTC", "-Dfile.encoding=UTF-8"));
                for (String suite : suites) {
                    Test test = project.getTasks().named(suite, Test.class).get();
                    test.getSystemProperties().forEach((name, value) -> arguments.add("-D" + name + "=" + value));
                    arguments.addAll(test.getJvmArgs());
                    test.getJvmArgumentProviders().forEach(provider -> provider.asArguments().forEach(arguments::add));
                }
                // PIT tells which test covers which line only when one test runs at a time, and what a mutant does is no result
                // for the ledger
                arguments.removeIf(argument -> argument.startsWith("-javaagent:")
                        || argument.startsWith("-Djunit.jupiter.execution.parallel")
                        || LEDGER_FILES.stream().anyMatch(name -> argument.startsWith("-Dveridger." + name + "=")));
                // PIT separates the arguments with commas and would take the rest of one for the program to start
                arguments.stream().filter(argument -> argument.contains(",")).findFirst().ifPresent(argument -> {
                    throw new GradleException("PIT cannot pass an argument with a comma: " + argument);
                });
                arguments.add("-Djunit.jupiter.execution.parallel.enabled=false");
                return List.copyOf(arguments);
            }));
            pitest.getFailWhenNoMutations().set(false);
        });
        project.getTasks().matching(task -> Objects.equals(task.getName(), "pitest")).configureEach(task -> {
            task.notCompatibleWithConfigurationCache("PIT mutation testing executes dynamic mutant runs");
            // what the test tasks need first, such as the packaged program that a process test starts
            for (String suite : List.of("test", TestSuites.INTEGRATION, TestSuites.PROCESS)) {
                if (project.file("src/" + suite + "/java").isDirectory()) {
                    Test test = project.getTasks().named(suite, Test.class).get();
                    task.dependsOn((Buildable) test::getTaskDependencies);
                }
            }
        });
    }
}
