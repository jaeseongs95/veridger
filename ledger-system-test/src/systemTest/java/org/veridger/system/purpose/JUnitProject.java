// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.tools.ToolProvider;
import org.veridger.system.InstalledProduct;

/**
 * The project of a user of the product, with JUnit tests that carry the numbers of their test cases. Its sources are compiled and
 * run in a JVM of their own with the packaged test adapter on the class path, which writes the two files that the ledger takes.
 */
record JUnitProject(InstalledProduct product, Path folder) {

    /** What the adapter wrote: the list of the tests and what came out of them. */
    record Reports(Path manifest, Path results) {
    }

    /** The name of the one test class of the project. */
    private static final String TESTS = "CartTest";

    private static final String RUNNER = """
            import org.junit.platform.engine.discovery.DiscoverySelectors;
            import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
            import org.junit.platform.launcher.core.LauncherFactory;

            final class RunTests {
                static void main(String[] args) {
                    LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request()
                            .selectors(DiscoverySelectors.selectClass(args[0])).build());
                }
            }
            """;

    /** Compiles the source of the test class {@code CartTest} and runs its tests. */
    Reports run(String source) throws IOException, InterruptedException {
        Path sources = Files.createDirectories(folder.resolve("src"));
        Path classes = Files.createDirectories(folder.resolve("classes"));
        Path test = Files.writeString(sources.resolve(TESTS + ".java"), source, StandardCharsets.UTF_8);
        Path runner = Files.writeString(sources.resolve("RunTests.java"), RUNNER, StandardCharsets.UTF_8);
        String libraries = product.testAdapter() + File.pathSeparator + System.getProperty("java.class.path");
        ByteArrayOutputStream messages = new ByteArrayOutputStream();
        int compiled = ToolProvider.getSystemJavaCompiler().run(null, messages, messages, "-proc:none", "-encoding", "UTF-8",
                "-d", classes.toString(), "-cp", libraries, test.toString(), runner.toString());
        assertThat(compiled).as("the compilation of the tests:\n%s", messages.toString(StandardCharsets.UTF_8)).isZero();

        Reports written = new Reports(folder.resolve("manifest.ndjson"), folder.resolve("results.ndjson"));
        String log = product.java(List.of("-Dveridger.manifest.out=" + written.manifest(), "-Dveridger.results.out=" + written.results(),
                "-Dveridger.project.root=" + folder, "-Dveridger.suite=cart", "-cp", classes + File.pathSeparator + libraries,
                "RunTests", TESTS));
        assertThat(written.manifest()).as("the list of the tests; the run said:\n%s", log).isRegularFile();
        assertThat(written.results()).as("the results of the tests; the run said:\n%s", log).isRegularFile();
        return written;
    }
}
