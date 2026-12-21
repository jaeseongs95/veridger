// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/**
 * The listener as a build runs it: a JVM of its own whose JUnit Platform launcher finds the listener through
 * {@link java.util.ServiceLoader} and gives it the system properties of the build. The launcher logs an exception that a
 * listener throws and goes on, so a refused annotation, kind map, output or count must leave no file of an earlier run
 * behind; a run without a fault writes both files.
 */
class ServiceLoaderListenerProcessTest {

    private static final long RUN_MINUTES = 5;
    private static final String STALE = "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"STALE-OLD\"}\n";

    @TempDir
    Path tmp;

    /** The main class of the child JVM: runs the class it names with no listener but the ones the launcher finds. */
    static final class Launch {
        private Launch() {
        }

        public static void main(String[] args) {
            LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request()
                    .configurationParameter("junit.jupiter.execution.parallel.enabled", "false")
                    .selectors(DiscoverySelectors.selectClass(args[0])).build());
        }
    }

    @Tag("veridger-fixture")
    static class GoodFixture {
        @Test
        void passes() {
            assertThat(true).isTrue();
        }
    }

    @Tag("veridger-fixture")
    static class BadKindFixture {
        @Test
        void passes() {
            assertThat(true).isTrue();
        }

        @Test
        @VeridgerCase(kind = "it")
        void declaresABadKind() {
            assertThat(true).isTrue();
        }
    }

    @Tag("veridger-fixture")
    static class TooManyCasesFixture {
        /** One case more than a file may hold, each with a test_ref of its own. */
        @TestFactory
        Stream<DynamicTest> oneTooMany() {
            return IntStream.rangeClosed(0, ManifestFormat.MAX_CASES).mapToObj(i -> DynamicTest.dynamicTest("case " + i,
                    URI.create("classpath:/veridger-fixture/case-" + i), () -> { }));
        }
    }

    @Test
    @DisplayName("a run without a fault writes the manifest and the results in place of the files of an earlier run")
    void aCleanRunWritesBothFiles() throws Exception {
        Outputs outputs = staleOutputs("** = UNIT\n");

        launch(GoodFixture.class, outputs.root(), outputs.manifest().toString(), outputs.results());

        assertThat(Files.readString(outputs.manifest(), StandardCharsets.UTF_8)).doesNotContain("STALE-OLD")
                .contains(GoodFixture.class.getName() + ".passes()");
        assertThat(Files.readString(outputs.results(), StandardCharsets.UTF_8)).contains("\"outcome\":\"PASS\"");
    }

    @Test
    @DisplayName("a declared kind that is not a kind code leaves neither file, not only that case out")
    void aBadDeclaredKindLeavesNoFile() throws Exception {
        Outputs outputs = staleOutputs("** = UNIT\n");

        launch(BadKindFixture.class, outputs.root(), outputs.manifest().toString(), outputs.results());

        assertThat(outputs.manifest()).doesNotExist();
        assertThat(outputs.results()).doesNotExist();
    }

    @Test
    @DisplayName("a kind map with a rule that names no kind code leaves neither file")
    void aBadKindMapLeavesNoFile() throws Exception {
        Outputs outputs = staleOutputs("** = bad-kind\n");

        launch(GoodFixture.class, outputs.root(), outputs.manifest().toString(), outputs.results());

        assertThat(outputs.manifest()).doesNotExist();
        assertThat(outputs.results()).doesNotExist();
    }

    @Test
    @DisplayName("an output that cannot be written leaves no results of an earlier run")
    void anUnwritableOutputLeavesNoFile() throws Exception {
        Outputs outputs = staleOutputs("** = UNIT\n");
        Path folder = Files.createDirectory(tmp.resolve("manifest-is-a-folder"));

        launch(GoodFixture.class, outputs.root(), folder.toString(), outputs.results());

        assertThat(folder).isDirectory();
        assertThat(outputs.results()).doesNotExist();
    }

    @Test
    @DisplayName("more cases than a file may hold leave neither file")
    void tooManyCasesLeaveNoFile() throws Exception {
        Outputs outputs = staleOutputs("** = UNIT\n");

        launch(TooManyCasesFixture.class, outputs.root(), outputs.manifest().toString(), outputs.results());

        assertThat(outputs.manifest()).doesNotExist();
        assertThat(outputs.results()).doesNotExist();
    }

    /** The project root with its kind map, and the two outputs, each holding the file of an earlier run. */
    private record Outputs(Path root, Path manifest, Path results) {
    }

    private Outputs staleOutputs(String kindMap) throws IOException {
        Path root = Files.createDirectory(tmp.resolve("project"));
        Files.writeString(root.resolve(TestKindMap.FILE_NAME), kindMap, StandardCharsets.UTF_8);
        Path manifest = Files.writeString(tmp.resolve("manifest.ndjson"), STALE, StandardCharsets.UTF_8);
        Path results = Files.writeString(tmp.resolve("results.ndjson"), STALE, StandardCharsets.UTF_8);
        return new Outputs(root, manifest, results);
    }

    private void launch(Class<?> fixture, Path root, String manifest, Path results) throws IOException, InterruptedException {
        String classPath = System.getProperty("veridger.adapter.jar") + File.pathSeparator + System.getProperty("java.class.path");
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", classPath,
                "-Dstdout.encoding=UTF-8",
                "-Dstderr.encoding=UTF-8",
                "-D" + VeridgerTestExecutionListener.PROP_MANIFEST_OUT + "=" + manifest,
                "-D" + VeridgerTestExecutionListener.PROP_RESULTS_OUT + "=" + results,
                "-D" + VeridgerTestExecutionListener.PROP_PROJECT_ROOT + "=" + root,
                Launch.class.getName(), fixture.getName()));
        Path log = tmp.resolve("child.log");
        Process child = new ProcessBuilder(command).directory(tmp.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        if (!child.waitFor(RUN_MINUTES, TimeUnit.MINUTES)) {
            child.destroyForcibly().waitFor();
            throw new AssertionError("the child JVM did not end in " + RUN_MINUTES + " minutes:\n"
                    + Files.readString(log, StandardCharsets.UTF_8));
        }
        assertThat(Files.readString(log, StandardCharsets.UTF_8)).as("output of the child JVM")
                .doesNotContain("ClassNotFoundException", "NoClassDefFoundError");
    }
}
