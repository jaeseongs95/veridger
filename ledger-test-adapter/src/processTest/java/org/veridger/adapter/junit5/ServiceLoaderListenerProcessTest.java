// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.platform.engine.EngineDiscoveryRequest;
import org.junit.platform.engine.ExecutionRequest;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestEngine;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.discovery.ClassSelector;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor;
import org.junit.platform.engine.support.descriptor.EngineDescriptor;
import org.junit.platform.launcher.core.LauncherConfig;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.veridger.testing.ChildEnvironment;

/**
 * The listener as a build runs it: a JVM of its own whose JUnit Platform launcher finds the listener through
 * {@link java.util.ServiceLoader} and gives it the system properties of the build. The launcher logs an exception that a
 * listener throws and goes on, so a refused declaration, setting, output or count must leave no file of an earlier run
 * behind; a run without a fault writes both files.
 */
@VeridgerKind("CLI")
@Execution(ExecutionMode.CONCURRENT)
class ServiceLoaderListenerProcessTest {

    private static final long RUN_MINUTES = 5;
    private static final String STALE = "{\"format_version\":3,\"kind\":\"header\",\"tool\":\"STALE-OLD\",\"suite\":\"junit5\"}\n";

    @TempDir
    Path tmp;

    /**
     * The main class of the child JVM: runs the class it names with no listener but the ones the launcher finds, as often
     * as told, each time with a launcher of its own, as a build does that runs failed tests again.
     */
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    static final class Launch {
        static void main(String[] args) {
            for (int run = 0; run < Integer.parseInt(args[1]); run++) {
                execute(args[0]);
            }
        }

        static void execute(String className) {
            LauncherConfig config = LauncherConfig.builder().addTestEngines(new TestsWithoutClassEngine()).build();
            LauncherFactory.create(config).execute(LauncherDiscoveryRequestBuilder.request()
                    .configurationParameter("junit.jupiter.execution.parallel.enabled", "false")
                    .selectors(DiscoverySelectors.selectClass(className)).build());
        }
    }

    @Tag("veridger-fixture")
    static class PassingTestCase {
        @Test
        @VeridgerCase("SHOP-TC-CLI-0301")
        void passes() {
            assertThat(STALE).isNotEmpty();
        }
    }

    /** A test that fails in the first launch of the JVM and passes in the next one. */
    @Tag("veridger-fixture")
    static class PassesOnRetryTestCase {
        private static final AtomicInteger RUNS = new AtomicInteger();

        @Test
        @VeridgerCase("SHOP-TC-CLI-0302")
        void passesTheSecondTime() {
            assertThat(RUNS.incrementAndGet()).as("run of the test").isEqualTo(2);
        }
    }

    /** A test that launches other tests in its own JVM. */
    @Tag("veridger-fixture")
    static class LaunchesOthersTestCase {
        @Test
        @VeridgerCase("SHOP-TC-CLI-0303")
        void launches() {
            Launch.execute(PassingTestCase.class.getName());
        }
    }

    /** Selects one test that stands in no class, so that nothing states its kind. */
    static final class OneTestWithoutKind {
    }

    /** Selects one test more than a file may hold. */
    static final class TooManyTests {
    }

    /** An engine that finds as many tests without a class as the selected class above says. */
    static final class TestsWithoutClassEngine implements TestEngine {

        private static final class Case extends AbstractTestDescriptor {
            Case(UniqueId id) {
                super(id, id.getLastSegment().getValue());
            }

            @Override
            public Type getType() {
                return Type.TEST;
            }
        }

        @Override
        public String getId() {
            return "tests-without-class";
        }

        @Override
        public TestDescriptor discover(EngineDiscoveryRequest request, UniqueId uniqueId) {
            EngineDescriptor engine = new EngineDescriptor(uniqueId, "Tests without a class");
            int count = request.getSelectorsByType(ClassSelector.class).stream().map(ClassSelector::getClassName)
                    .mapToInt(name -> name.equals(OneTestWithoutKind.class.getName()) ? 1
                            : name.equals(TooManyTests.class.getName()) ? ManifestFormat.MAX_TESTS + 1 : 0).sum();
            for (int i = 0; i < count; i++) {
                engine.addChild(new Case(uniqueId.append("case", Integer.toString(i))));
            }
            return engine;
        }

        @Override
        public void execute(ExecutionRequest request) {
            TestDescriptor engine = request.getRootTestDescriptor();
            request.getEngineExecutionListener().executionStarted(engine);
            for (TestDescriptor test : engine.getChildren()) {
                request.getEngineExecutionListener().executionStarted(test);
                request.getEngineExecutionListener().executionFinished(test, TestExecutionResult.successful());
            }
            request.getEngineExecutionListener().executionFinished(engine, TestExecutionResult.successful());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1614")
    @Test
    @DisplayName("a run without a fault writes the manifest and the results in place of the files of an earlier run, with a setting "
            + "of the environment where no property gives it")
    void aCleanRunWritesBothFiles() throws Exception {
        Outputs outputs = staleOutputs();

        launch(PassingTestCase.class, 1, outputs.root(), outputs.manifest().toString(), outputs.results(),
                Map.of(VeridgerTestExecutionListener.ENV_VARIANT, "windows", VeridgerTestExecutionListener.ENV_SUITE, "of-the-environment"),
                "-D" + VeridgerTestExecutionListener.PROP_SUITE + "=of-the-property");

        assertThat(Files.readString(outputs.manifest(), StandardCharsets.UTF_8)).doesNotContain("STALE-OLD")
                .contains("\"suite\":\"of-the-property\",\"variant\":\"windows\"")
                .contains(PassingTestCase.class.getName() + ".passes()");
        assertThat(Files.readString(outputs.results(), StandardCharsets.UTF_8))
                .contains("\"case_id\":\"SHOP-TC-CLI-0301\",\"outcome\":\"PASS\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1615")
    @Test
    @DisplayName("a test that a build runs again with a new launcher in the same JVM folds into one flaky pass")
    void aRetryWithANewLauncherIsFlaky() throws Exception {
        Outputs outputs = staleOutputs();

        launch(PassesOnRetryTestCase.class, 2, outputs.root(), outputs.manifest().toString(), outputs.results(), Map.of());

        assertThat(Files.readAllLines(outputs.results(), StandardCharsets.UTF_8)).hasSize(2).last().asString()
                .contains("SHOP-TC-CLI-0302", "\"outcome\":\"PASS\"", "\"flaky\":true", "\"attempts\":2");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1616")
    @Test
    @DisplayName("tests that a test launches in its own JVM never join the files of the run that holds it")
    void aLaunchInsideATestStaysOutOfTheRun() throws Exception {
        Outputs outputs = staleOutputs();

        launch(LaunchesOthersTestCase.class, outputs.root(), outputs.manifest().toString(), outputs.results());

        assertThat(Files.readAllLines(outputs.results(), StandardCharsets.UTF_8)).hasSize(2).last().asString()
                .contains("SHOP-TC-CLI-0303", "\"outcome\":\"PASS\"");
        assertThat(Files.readAllLines(outputs.manifest(), StandardCharsets.UTF_8)).hasSize(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1617")
    @Test
    @DisplayName("a test without a kind leaves neither file, and the output of the tests names it")
    void aMissingKindLeavesNoFile() throws Exception {
        Outputs outputs = staleOutputs();

        String log = launch(OneTestWithoutKind.class, outputs.root(), outputs.manifest().toString(), outputs.results());

        assertThat(outputs.manifest()).doesNotExist();
        assertThat(outputs.results()).doesNotExist();
        assertThat(log).contains("nothing was written, because of what the tests declare", "the kind of the test is missing");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1618")
    @Test
    @DisplayName("a suite name that is refused leaves neither file, and the output of the tests names it")
    void aBadSuiteLeavesNoFile() throws Exception {
        Outputs outputs = staleOutputs();

        String log = launch(PassingTestCase.class, 1, outputs.root(), outputs.manifest().toString(), outputs.results(), Map.of(),
                "-D" + VeridgerTestExecutionListener.PROP_SUITE + "=back/end");

        assertThat(outputs.manifest()).doesNotExist();
        assertThat(outputs.results()).doesNotExist();
        assertThat(log).contains("invalid suite name \"back/end\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1619")
    @Test
    @DisplayName("an output that cannot be written leaves no results of an earlier run")
    void anUnwritableOutputLeavesNoFile() throws Exception {
        Outputs outputs = staleOutputs();
        Path folder = Files.createDirectory(tmp.resolve("manifest-is-a-folder"));

        launch(PassingTestCase.class, outputs.root(), folder.toString(), outputs.results());

        assertThat(folder).isDirectory();
        assertThat(outputs.results()).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1620")
    @Test
    @DisplayName("more tests than a file may hold leave neither file")
    void tooManyTestsLeaveNoFile() throws Exception {
        Outputs outputs = staleOutputs();

        String log = launch(TooManyTests.class, outputs.root(), outputs.manifest().toString(), outputs.results());

        assertThat(outputs.manifest()).doesNotExist();
        assertThat(outputs.results()).doesNotExist();
        assertThat(log).contains("test count exceeds limit");
    }

    /** The project root and the two outputs, each holding the file of an earlier run. */
    private record Outputs(Path root, Path manifest, Path results) {
    }

    private Outputs staleOutputs() throws IOException {
        Path root = Files.createDirectory(tmp.resolve("project"));
        Path manifest = Files.writeString(tmp.resolve("manifest.ndjson"), STALE, StandardCharsets.UTF_8);
        Path results = Files.writeString(tmp.resolve("results.ndjson"), STALE, StandardCharsets.UTF_8);
        return new Outputs(root, manifest, results);
    }

    private String launch(Class<?> fixture, Path root, String manifest, Path results) throws IOException, InterruptedException {
        return launch(fixture, 1, root, manifest, results, Map.of());
    }

    /** Runs the fixture in a JVM of its own and answers what the JVM wrote to its two output streams. */
    private String launch(Class<?> fixture, int runs, Path root, String manifest, Path results, Map<String, String> environment,
            String... options) throws IOException, InterruptedException {
        String classPath = System.getProperty("veridger.adapter.jar") + File.pathSeparator + System.getProperty("java.class.path");
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", classPath,
                "-Dstdout.encoding=UTF-8",
                "-Dstderr.encoding=UTF-8",
                "-D" + VeridgerTestExecutionListener.PROP_MANIFEST_OUT + "=" + manifest,
                "-D" + VeridgerTestExecutionListener.PROP_RESULTS_OUT + "=" + results,
                "-D" + VeridgerTestExecutionListener.PROP_PROJECT_ROOT + "=" + root));
        command.addAll(List.of(options));
        command.addAll(List.of(Launch.class.getName(), fixture.getName(), Integer.toString(runs)));
        Path log = tmp.resolve("child.log");
        ProcessBuilder builder = new ProcessBuilder(command).directory(tmp.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        ChildEnvironment.putAll(builder.environment(), environment);
        Process child = builder.start();
        if (!child.waitFor(RUN_MINUTES, TimeUnit.MINUTES)) {
            child.destroyForcibly().waitFor();
            throw new AssertionError("the child JVM did not end in " + RUN_MINUTES + " minutes:\n"
                    + Files.readString(log, StandardCharsets.UTF_8));
        }
        String output = Files.readString(log, StandardCharsets.UTF_8);
        assertThat(output).as("output of the child JVM").doesNotContain("ClassNotFoundException", "NoClassDefFoundError");
        return output;
    }
}
