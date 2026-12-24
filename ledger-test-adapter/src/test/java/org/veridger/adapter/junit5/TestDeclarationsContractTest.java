// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.veridger.adapter.junit5.VeridgerTestExecutionListener.Config;
import tools.jackson.databind.JsonNode;

/**
 * The Java sources of the shared contract vectors, compiled and read by the discovery and by the listener: both write the tests
 * that the vectors expect, and both refuse what the vectors refuse, naming every problem at once.
 */
@VeridgerKind("UNIT")
class TestDeclarationsContractTest {

    @TempDir
    Path tmp;

    /** One vector; its text is the name that a report shows. */
    record Vector(String title, JsonNode node) {

        @Override
        public String toString() {
            return title;
        }
    }

    static Stream<Vector> accepted() throws IOException {
        return vectors(ContractVectors.of("sources").required("java"), "name");
    }

    static Stream<Vector> refused() throws IOException {
        return vectors(ContractVectors.of("sources").required("refused").required("java"), "why");
    }

    private static Stream<Vector> vectors(JsonNode array, String title) {
        return StreamSupport.stream(array.spliterator(), false)
                .map(node -> new Vector(node.required(title).asString(), node));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7349")
    @ParameterizedTest(name = "{0}")
    @MethodSource("accepted")
    @DisplayName("The discovery and the listener write the tests of the sources")
    void theTestsAreFound(Vector vector) throws IOException {
        List<String> expected = new ArrayList<>();
        for (JsonNode test : vector.node().required("tests")) {
            expected.add(test.required("name").asString() + " " + test.required("kind").asString() + " "
                    + ContractVectors.texts(test.required("caseIds")));
        }
        Path discovered = tmp.resolve("discovered.ndjson");
        Path listened = tmp.resolve("listened.ndjson");

        withClassesOf(vector, () -> {
            discover(discovered);
            listen(new Config(listened.toString(), null, tmp, null, null, null, null, null, null));
        });

        for (Path file : List.of(discovered, listened)) {
            assertThat(ManifestFiles.tests(file).values()).as(file.getFileName().toString())
                    .extracting(test -> test.name() + " " + test.caseKind() + " " + test.caseIds())
                    .containsExactlyInAnyOrderElementsOf(expected);
            assertThat(ManifestFiles.tests(file).values()).allSatisfy(test -> assertThat(tmp.resolve(String.valueOf(test.path())))
                    .as("the source of %s", test.name()).isRegularFile());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7350")
    @ParameterizedTest(name = "{0}")
    @MethodSource("refused")
    @DisplayName("The discovery and the listener write nothing and name every problem")
    void theProblemsAreNamed(Vector vector) throws IOException {
        List<String> mentions = ContractVectors.texts(vector.node().required("mentions"));
        Path manifest = tmp.resolve("manifest.ndjson");
        Path results = tmp.resolve("results.ndjson");
        ManifestFiles.write(manifest);
        ManifestFiles.write(results);

        withClassesOf(vector, () -> {
            Throwable discovery = catchThrowable(() -> discover(manifest));
            assertThat(discovery).isInstanceOf(IllegalStateException.class).message().contains(mentions);
            assertThat(manifest).as("the file of an earlier discovery").doesNotExist();

            ManifestFiles.write(manifest);
            Throwable listener = catchThrowable(() -> listen(new Config(manifest.toString(), results.toString(), tmp, null, null,
                    null, null, null, null)));
            assertThat(listener).isInstanceOf(IllegalStateException.class).message().contains(mentions);
        });

        assertThat(manifest).doesNotExist();
        assertThat(results).doesNotExist();
    }

    private void discover(Path out) throws IOException {
        VeridgerJUnitDiscovery.run(new String[] { "--out=" + out, "--root=" + tmp,
                "--classpath-root=" + ContractVectors.classesOf(tmp) });
    }

    /** Runs a listener through a plan of the compiled classes without running them, as its exceptions would only be logged. */
    private void listen(Config config) {
        LauncherDiscoveryRequest request = LauncherDiscoveryRequestBuilder.request()
                .selectors(DiscoverySelectors.selectClasspathRoots(Set.of(ContractVectors.classesOf(tmp)))).build();
        TestPlan plan = LauncherFactory.create().discover(request);
        VeridgerTestExecutionListener listener = new VeridgerTestExecutionListener(config, () -> 0L);
        listener.testPlanExecutionStarted(plan);
        listener.testPlanExecutionFinished(plan);
    }

    /** What a test does while the compiled classes of its vector are the ones that JUnit loads. */
    @FunctionalInterface
    private interface Work {
        void run() throws IOException;
    }

    private void withClassesOf(Vector vector, Work work) throws IOException {
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        try (URLClassLoader classes = ContractVectors.compile(vector.node().required("files"), tmp)) {
            thread.setContextClassLoader(classes);
            work.run();
        } finally {
            thread.setContextClassLoader(before);
        }
    }
}
