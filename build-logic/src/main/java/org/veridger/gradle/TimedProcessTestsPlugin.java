// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import java.util.concurrent.Callable;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.testing.Test;

/**
 * For a module some of whose process tests hold a real program to a real time limit of the product, such as the second that the copy
 * of a replaced program is waited for. A machine busy with other test JVMs does not keep those limits, so these tests, which carry the
 * tag {@value #TAG}, are a task of their own ({@value #TASK}) that runs alone: after every other test task of the build that the run
 * holds, and one such task at a time ({@link ProcessTestService}). The other process tests of the module run beside the other test
 * tasks. A module names the plugin ({@code id("veridger.timed-process-tests")}) after {@code veridger.java-module}.
 */
public class TimedProcessTestsPlugin implements Plugin<Project> {

    static final String TASK = "timedProcessTest";
    static final String TAG = "timed";

    @Override
    public void apply(Project project) {
        Provider<ProcessTestService> machine = project.getGradle().getSharedServices()
                .registerIfAbsent("ledgerTimedProcessTests", ProcessTestService.class, spec -> spec.getMaxParallelUsages().set(1));
        SourceSet suite = project.getExtensions().getByType(SourceSetContainer.class).getByName(TestSuites.PROCESS);
        project.getTasks().named(TestSuites.PROCESS, Test.class).configure(test -> test.useJUnitPlatform(tests -> tests.excludeTags(TAG)));
        TaskProvider<Test> timed = project.getTasks().register(TASK, Test.class, test -> {
            test.setGroup("verification");
            test.setDescription("Runs the process tests with a real time limit, alone.");
            test.setTestClassesDirs(suite.getOutput().getClassesDirs());
            // read when the task is, because a module script adds to the class path of the suite after this plugin
            test.setClasspath(project.files((Callable<Object>) suite::getRuntimeClasspath));
            test.useJUnitPlatform(tests -> tests.includeTags(TAG));
            test.usesService(machine);
            test.mustRunAfter(project.getTasks().withType(Test.class).matching(task -> !task.getName().equals(TASK)),
                    TestSuites.ofEveryModule(project));
        });
        project.getTasks().named("check", check -> check.dependsOn(timed));
        // the process tests with the tag are of this task, so the list of the suite leaves them out
        JavaModulePlugin.discoverTests(project, TASK, TestSuites.PROCESS);
    }
}
