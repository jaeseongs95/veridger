// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.internal.TaskInternal;
import org.gradle.api.services.BuildServiceRegistration;
import org.gradle.api.tasks.testing.Test;
import org.gradle.api.tasks.testing.junitplatform.JUnitPlatformOptions;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;

/** The convention plugins applied to a project of their own: what they add to it. No task runs and nothing is resolved. */
class ConventionPluginsTest {

    @TempDir
    private Path folder;
    private Project project;

    @BeforeEach
    void aProjectWithVerificationMetadata() throws IOException {
        Files.writeString(Files.createDirectory(folder.resolve("gradle")).resolve("verification-metadata.xml"),
                "<verification-metadata/>");
        // the test adapter is applied from the repository, which this folder is not
        Files.writeString(folder.resolve("gradle/veridger-tests.gradle"), "");
        project = ProjectBuilder.builder().withName("sample").withProjectDir(folder.toFile()).build();
    }

    private Test testTask(String name) {
        return project.getTasks().named(name, Test.class).get();
    }

    @org.junit.jupiter.api.Test
    @DisplayName("the root checks run with check, and the summary of the test times names the 15 slowest classes")
    void theRootChecksAreWired() {
        project.getPluginManager().apply(RootChecksPlugin.class);

        Task check = project.getTasks().getByName("check");
        assertThat(check.getTaskDependencies().getDependencies(check)).extracting(Task::getName)
                .contains("verifyTrustedArtifactsOffClasspath");
        TestTimeSummary summary = project.getTasks().named("testTimeSummary", TestTimeSummary.class).get();
        assertThat(summary.getSlowest().get()).isEqualTo(15);
        assertThat(summary.getRepositoryDirectory().get().getAsFile()).isEqualTo(project.getProjectDir());
    }

    @org.junit.jupiter.api.Test
    @DisplayName("the integration tests of a database module get the test database and several JVMs; the suites without a database get neither")
    void theIntegrationTestsGetTheTestDatabase() {
        project.getPluginManager().apply(DatabaseTestsPlugin.class);

        Test integration = testTask(TestSuites.INTEGRATION);
        assertThat(integration.getSystemProperties()).containsAllEntriesOf(DatabaseTestsPlugin.TEST_DATABASE);
        assertThat(integration.getSystemProperties()).containsKeys(DatabaseTestsPlugin.PASSWORD_FILES.keySet().toArray(String[]::new));
        assertThat(integration.getMaxParallelForks()).isEqualTo(DatabaseTestsPlugin.INTEGRATION_FORKS);
        for (String suite : TestSuites.DATABASE_FREE) {
            assertThat(testTask(suite).getSystemProperties()).as(suite)
                    .doesNotContainKeys(DatabaseTestsPlugin.TEST_DATABASE.keySet().toArray(String[]::new));
        }
    }

    @org.junit.jupiter.api.Test
    @DisplayName("the suites with a thread for each processor share one limit of tasks at the same time, and the other suites do not take part")
    void theSuitesThatFillTheProcessorsShareALimit() {
        project.getPluginManager().apply(JavaModulePlugin.class);

        for (String suite : List.of("test", TestSuites.REPOSITORY_SCAN)) {
            assertThat(isLimited(suite)).as(suite).isTrue();
        }
        for (String suite : List.of(TestSuites.INTEGRATION, TestSuites.PROCESS, TestSuites.SYSTEM)) {
            assertThat(isLimited(suite)).as(suite).isFalse();
        }
        assertThat(processors().getMaxParallelUsages().get()).isEqualTo(JavaModulePlugin.PROCESSOR_TASKS);
    }

    private boolean isLimited(String suite) {
        TaskInternal task = (TaskInternal) testTask(suite);
        return task.getRequiredServices().isServiceRequired(processors().getService());
    }

    /** The shared limit, which the tasks that take part register. */
    private BuildServiceRegistration<?, ?> processors() {
        testTask("test");
        return project.getGradle().getSharedServices().getRegistrations().getByName("ledgerTestProcessors");
    }

    @org.junit.jupiter.api.Test
    @DisplayName("a module with mutation tests is a Java module, and PIT is not applied unless the build asks for it")
    void mutationTestingIsAppliedOnRequestOnly() {
        project.getPluginManager().apply(MutationTestsPlugin.class);

        assertThat(project.getPlugins().hasPlugin(JavaModulePlugin.class)).isTrue();
        assertThat(project.getPluginManager().hasPlugin("info.solidsoft.pitest")).isFalse();
    }

    @org.junit.jupiter.api.Test
    @DisplayName("the process tests with a time limit are a task of their own, which runs after every other test task, and check runs both")
    void timedProcessTestsRunLast() {
        project.getPluginManager().apply(JavaModulePlugin.class);
        project.getPluginManager().apply(TimedProcessTestsPlugin.class);

        Test timed = testTask(TimedProcessTestsPlugin.TASK);
        Set<? extends Task> before = timed.getMustRunAfter().getDependencies(timed);
        assertThat(before).extracting(Task::getName).contains("test", TestSuites.INTEGRATION, TestSuites.PROCESS)
                .doesNotContain(TimedProcessTestsPlugin.TASK);
        assertThat(((JUnitPlatformOptions) timed.getOptions()).getIncludeTags()).containsExactly(TimedProcessTestsPlugin.TAG);
        assertThat(((JUnitPlatformOptions) testTask(TestSuites.PROCESS).getOptions()).getExcludeTags())
                .containsExactly(TimedProcessTestsPlugin.TAG);
        Task check = project.getTasks().getByName("check");
        assertThat(check.getTaskDependencies().getDependencies(check)).extracting(Task::getName)
                .contains(TestSuites.PROCESS, TimedProcessTestsPlugin.TASK);
    }
}
