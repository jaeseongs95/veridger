// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import static org.assertj.core.api.Assertions.assertThat;

import groovy.lang.GroovyObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.StreamSupport;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.file.FileCollection;
import org.gradle.api.services.BuildServiceRegistration;
import org.gradle.api.tasks.JavaExec;
import org.gradle.api.tasks.testing.Test;
import org.gradle.api.tasks.testing.junitplatform.JUnitPlatformOptions;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The convention plugins applied to a project of their own: what they add to it. No task runs and nothing is resolved. */
@VeridgerKind("UNIT")
class ConventionPluginsTest {

    @TempDir
    private Path folder;
    private Project project;

    @BeforeEach
    void aProjectWithVerificationMetadata() throws IOException {
        Files.writeString(Files.createDirectory(folder.resolve("gradle")).resolve("verification-metadata.xml"),
                "<verification-metadata/>");
        // the script of the test adapter is applied from the repository, which this folder is not: a stand-in with its settings and its service
        Files.writeString(Files.createDirectories(folder.resolve("adapters/gradle")).resolve("veridger-tests.gradle"), """
                class Settings {
                    Object adapterFiles
                    String suite
                }
                abstract class VeridgerRun implements org.gradle.api.services.BuildService<org.gradle.api.services.BuildServiceParameters.None> {
                }
                extensions.create('veridgerTests', Settings)
                gradle.sharedServices.registerIfAbsent('veridgerRun', VeridgerRun) {}
                """);
        project = ProjectBuilder.builder().withName("sample").withProjectDir(folder.toFile()).build();
    }

    private Test testTask(String name) {
        return project.getTasks().named(name, Test.class).get();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8162")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8163")
    @org.junit.jupiter.api.Test
    @DisplayName("the task veridgerSend takes the files of build/veridger, and reads the paths it is given from the folder of the project")
    void theTaskThatSendsTheFilesIsAdded() {
        project.getPluginManager().apply(VeridgerSendPlugin.class);

        VeridgerSend send = project.getTasks().named("veridgerSend", VeridgerSend.class).get();
        assertThat(send.getFolder().get().getAsFile()).isEqualTo(project.file("build/veridger"));
        assertThat(send.getBaseDirectory().get().getAsFile()).isEqualTo(project.getProjectDir());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8164")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8165")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8166")
    @org.junit.jupiter.api.Test
    @DisplayName("a module gives the script of the test adapter the adapter of this build and the suite, and offers the root project what its tests leave")
    void theTestAdapterAndTheFilesOfTheTestsAreConnected() {
        project.getPluginManager().apply(JavaModulePlugin.class);

        GroovyObject settings = (GroovyObject) project.getExtensions().getByName("veridgerTests");
        assertThat(settings.getProperty("suite")).isEqualTo("java");
        assertThat(settings.getProperty("adapterFiles")).isInstanceOf(FileCollection.class);
        for (String offered : List.of(JavaModulePlugin.TEST_RESULTS, JavaModulePlugin.TEST_LISTS)) {
            assertThat(project.getConfigurations().getByName(offered).isCanBeConsumed()).as(offered).isTrue();
        }
        assertThat(project.getConfigurations().getByName(JavaModulePlugin.TEST_RESULTS).getAllArtifacts().getBuildDependencies()
                .getDependencies(null)).as("a report waits for every suite").extracting(Task::getName)
                .contains("test", TestSuites.INTEGRATION, TestSuites.PROCESS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8451")
    @org.junit.jupiter.api.Test
    @DisplayName("a module joins its test files after every test task and lists each suite that has sources with the tags of its test task")
    void theModuleJoinsAndListsItsTests() throws IOException {
        Files.createDirectories(folder.resolve("src/test/java"));
        Files.createDirectories(folder.resolve("src/processTest/java"));
        project.getPluginManager().apply(JavaModulePlugin.class);
        project.getPluginManager().apply(TimedProcessTestsPlugin.class);

        for (String suite : List.of("test", TestSuites.PROCESS, TimedProcessTestsPlugin.TASK)) {
            Test test = testTask(suite);
            assertThat(test.getFinalizedBy().getDependencies(test)).as(suite).extracting(Task::getName).contains("joinTestFiles");
        }
        assertThat(project.getTasks().getNames()).contains("testDiscovery", "processTestDiscovery", "timedProcessTestDiscovery")
                .doesNotContain("integrationTestDiscovery");
        assertThat(discoveryArguments("processTestDiscovery")).contains("--exclude-tag=" + TimedProcessTestsPlugin.TAG);
        assertThat(discoveryArguments("timedProcessTestDiscovery")).contains("--include-tag=" + TimedProcessTestsPlugin.TAG);
    }

    private List<String> discoveryArguments(String name) {
        return project.getTasks().named(name, JavaExec.class).get().getArgumentProviders().stream()
                .flatMap(provider -> StreamSupport.stream(provider.asArguments().spliterator(), false)).toList();
    }

    private boolean isLimited(String suite) {
        return testTask(suite).getRequiredServices().isServiceRequired(processors().getService());
    }

    /** The shared limit, which the tasks that take part register. */
    private BuildServiceRegistration<?, ?> processors() {
        testTask("test");
        return project.getGradle().getSharedServices().getRegistrations().getByName("ledgerTestProcessors");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8167")
    @org.junit.jupiter.api.Test
    @DisplayName("a module with mutation tests is a Java module, and PIT is not applied unless the build asks for it")
    void mutationTestingIsAppliedOnRequestOnly() {
        project.getPluginManager().apply(MutationTestsPlugin.class);

        assertThat(project.getPlugins().hasPlugin(JavaModulePlugin.class)).isTrue();
        assertThat(project.getPluginManager().hasPlugin("info.solidsoft.pitest")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8168")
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
