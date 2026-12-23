// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import java.util.List;
import java.util.concurrent.Callable;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.testing.Test;

/**
 * For a module whose process tests hold a real program to a real time limit of the product (the 9 seconds of a hook call, the
 * second that the copy of a replaced program is waited for): its process test task runs alone, after every other test task of the
 * build that the run holds, and one such task at a time ({@link ProcessTestService}). A machine busy with other test JVMs does not
 * keep those limits. A module names the plugin ({@code id("veridger.timed-process-tests")}) after {@code veridger.java-module};
 * the process tests of every other module run beside the other test tasks.
 */
public class TimedProcessTestsPlugin implements Plugin<Project> {

    @Override
    public void apply(Project project) {
        Provider<ProcessTestService> machine = project.getGradle().getSharedServices()
                .registerIfAbsent("ledgerTimedProcessTests", ProcessTestService.class, spec -> spec.getMaxParallelUsages().set(1));
        project.getTasks().withType(Test.class).matching(test -> test.getName().equals(TestSuites.PROCESS)).configureEach(test -> {
            test.usesService(machine);
            test.mustRunAfter((Callable<List<Object>>) () -> project.getRootProject().getAllprojects().stream()
                    .<Object>map(other -> other.getTasks().withType(Test.class)
                            .matching(task -> !task.getName().equals(TestSuites.PROCESS)))
                    .toList());
        });
    }
}
