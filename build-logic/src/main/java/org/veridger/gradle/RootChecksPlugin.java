// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import org.gradle.api.Plugin;
import org.gradle.api.Project;

/**
 * The checks of the root project: the plugins and their dependencies (the build script classpath of the root project, which
 * `./gradlew buildEnvironment` lists) hold no artifact that a trust rule of the verification metadata matches. Also, the summary of
 * the test times of all modules ({@link TestTimeSummary}).
 */
public class RootChecksPlugin implements Plugin<Project> {

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply("base");
        var verify = project.getTasks().register("verifyTrustedArtifactsOffClasspath", VerifyTrustedArtifactsOffClasspath.class, task -> {
            task.setGroup("verification");
            task.setDescription("Fails when an artifact that a trust rule of gradle/verification-metadata.xml matches is on the build "
                    + "script classpath.");
            task.getCheckedScope().set("buildscript");
            task.getTrustedFilePatterns().set(VerifyTrustedArtifactsOffClasspath.trustPatterns(project.getProviders()
                    .fileContents(project.getLayout().getProjectDirectory().file("gradle/verification-metadata.xml")).getAsText().get()));
            task.getResolvedFiles().addAll(VerifyTrustedArtifactsOffClasspath.resolvedFileNames(
                    project.getBuildscript().getConfigurations().getByName("classpath")));
        });
        project.getTasks().named("check", check -> check.dependsOn(verify));
        project.getTasks().register("testTimeSummary", TestTimeSummary.class, task -> {
            task.setGroup("verification");
            task.setDescription("Prints the times of the last test run per module and suite, and the slowest test classes (run it "
                    + "after the tests: ./gradlew check testTimeSummary).");
            task.getRepositoryDirectory().set(project.getLayout().getProjectDirectory());
            task.getSlowest().convention(15);
            task.getReport().set(project.getLayout().getBuildDirectory().file("reports/test-times/summary.txt"));
        });
    }
}
