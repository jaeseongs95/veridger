// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import info.solidsoft.gradle.pitest.PitestPluginExtension;
import java.util.List;
import java.util.Set;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.VersionCatalog;
import org.gradle.api.artifacts.VersionCatalogsExtension;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.api.tasks.testing.Test;

/**
 * PIT (Pitest) mutation testing of a core pure-Java module, in addition to JaCoCo line and branch coverage. The PIT plugin is applied
 * only when a build asks for it (the task pitest or -Ppitest=true), so an ordinary build neither configures nor resolves it.
 */
public class MutationTestsPlugin implements Plugin<Project> {

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply(JavaModulePlugin.class);
        boolean requested = project.getGradle().getStartParameter().getTaskNames().stream()
                .anyMatch(name -> name.equals("pitest") || name.endsWith(":pitest"))
                || project.getProviders().gradleProperty("pitest").map(value -> value.equalsIgnoreCase("true")).getOrElse(false);
        if (!requested) {
            return;
        }
        VersionCatalog libs = project.getExtensions().getByType(VersionCatalogsExtension.class).named("libs");
        project.getPluginManager().apply("info.solidsoft.pitest");
        project.getExtensions().configure(PitestPluginExtension.class, pitest -> {
            pitest.getPitestVersion().set(JavaModulePlugin.version(libs, "pitest"));
            pitest.getJunit5PluginVersion().set(JavaModulePlugin.version(libs, "pitestJunit5"));
            pitest.getTargetClasses().set(Set.of("org.veridger.*"));
            pitest.getTargetTests().set(Set.of("org.veridger.*Test"));
            pitest.getThreads().set(2);
            pitest.getOutputFormats().set(Set.of("XML", "HTML"));
            pitest.getTimestampedReports().set(false);
            // The mutants are run by the small tests and, where the module has them, its integration tests (src/integrationTest/java)
            // and its process tests (src/processTest/java): a database module proves much of its logic on the test database, and the
            // client of the hook proves its launcher with programs it starts. The JVM of the mutants gets what the test tasks of those
            // suites give theirs (system properties such as the test database settings, JVM arguments such as native access, and the
            // values of their argument providers such as the path of a driver jar), read when PIT starts, without a Java agent of the
            // coverage report.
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
                arguments.removeIf(argument -> argument.startsWith("-javaagent:"));
                return List.copyOf(arguments);
            }));
            pitest.getFailWhenNoMutations().set(false);
        });
        project.getTasks().matching(task -> task.getName().equals("pitest"))
                .configureEach(task -> task.notCompatibleWithConfigurationCache("PIT mutation testing executes dynamic mutant runs"));
    }
}
