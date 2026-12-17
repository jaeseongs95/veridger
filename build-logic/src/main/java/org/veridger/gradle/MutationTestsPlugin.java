// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import info.solidsoft.gradle.pitest.PitestPluginExtension;
import java.util.List;
import java.util.Set;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.VersionCatalog;
import org.gradle.api.artifacts.VersionCatalogsExtension;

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
            pitest.getJvmArgs().set(List.of("-Duser.timezone=UTC", "-Dfile.encoding=UTF-8"));
            pitest.getFailWhenNoMutations().set(false);
        });
        project.getTasks().matching(task -> task.getName().equals("pitest"))
                .configureEach(task -> task.notCompatibleWithConfigurationCache("PIT mutation testing executes dynamic mutant runs"));
    }
}
