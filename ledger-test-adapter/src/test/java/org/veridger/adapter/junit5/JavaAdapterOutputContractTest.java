// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.application.tests.ingest.TestRecord.Header;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;

/**
 * The files that the Java producers write pass the server reader as they are and round-trip byte for byte through its
 * writer. They name only kinds of the seed catalog of test case kinds. The producers are the listener, the discovery and the
 * merger, which the Gradle and Maven wrappers run. The JavaScript and pytest adapters check their own files in their own
 * suites.
 */
class JavaAdapterOutputContractTest {

    private static final String PARALLEL_ENABLED = "junit.jupiter.execution.parallel.enabled";
    private static final Pattern SEEDED_KIND = Pattern.compile("'TEST_CASE_KIND'\\s*,\\s*'([A-Z][A-Z0-9_]*)'");

    @TempDir
    Path tmp;

    @Tag("veridger-fixture")
    static class KindsTestCase {
        @Test
        void mappedByPath() {
            assertThat(true).isTrue();
        }

        @Test
        @VeridgerCase(kind = "SEC", title = "Refuses a forged token", priority = "P1", tags = { "auth" })
        void declaresSecurity() {
            assertThat(true).isTrue();
        }

        @Test
        @VeridgerCase(kind = "E2E")
        void declaresEndToEnd() {
            fail("expected 2 but got 1");
        }
    }

    @Test
    @DisplayName("Listener, discovery and merger files pass the server reader unchanged and name only seeded test case kinds")
    void javaProducerFilesPassTheServerReaderAndTheCatalog() throws Exception {
        Path source = tmp.resolve("src/test/java/" + JavaAdapterOutputContractTest.class.getName().replace('.', '/') + ".java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "// the source of the suite\n", StandardCharsets.UTF_8);
        Files.writeString(tmp.resolve(TestKindMap.FILE_NAME), "**/src/test/** = INT\n", StandardCharsets.UTF_8);
        Path manifest = tmp.resolve("manifest.ndjson");
        Path results = tmp.resolve("results.ndjson");
        Path discovered = tmp.resolve("discovered.ndjson");
        Path mergedManifest = tmp.resolve("merged-manifest.ndjson");
        Path mergedResults = tmp.resolve("merged-results.ndjson");

        LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request()
                .configurationParameter(PARALLEL_ENABLED, "false")
                .selectors(DiscoverySelectors.selectClass(KindsTestCase.class)).build(),
                new VeridgerTestExecutionListener(new VeridgerTestExecutionListener.Config(manifest.toString(),
                        results.toString(), tmp, null, null, null, List.of("src/test/java")), () -> 0L));
        VeridgerJUnitDiscovery.run(new String[] { "--out=" + discovered, "--root=" + tmp, "--source-roots=src/test/java",
                "--select-class=" + KindsTestCase.class.getName() });
        VeridgerNdjsonMerger.run(new String[] { "--mode=manifest", "--out=" + mergedManifest, manifest.toString(),
                discovered.toString() });
        VeridgerNdjsonMerger.run(new String[] { "--mode=results", "--out=" + mergedResults, results.toString() });

        Set<String> catalog = seededKinds();
        assertThat(catalog).as("kinds seeded by the migrations").isNotEmpty();
        Set<String> written = new HashSet<>();
        for (Path file : List.of(manifest, discovered, mergedManifest)) {
            List<TestRecord> records = passesTheServerReader(file);
            List<CaseLine> cases = records.stream().filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
            assertThat(cases).as("cases of %s", file.getFileName()).hasSize(3);
            cases.forEach(c -> written.add(c.caseKind()));
        }
        assertThat(written).as("kinds the producers wrote").containsExactlyInAnyOrder("INT", "SEC", "E2E");
        assertThat(catalog).as("seed catalog").containsAll(written);

        for (Path file : List.of(results, mergedResults)) {
            List<ResultLine> ran = passesTheServerReader(file).stream().filter(ResultLine.class::isInstance)
                    .map(ResultLine.class::cast).toList();
            assertThat(ran).as("results of %s", file.getFileName()).hasSize(3)
                    .extracting(r -> r.outcome().name()).containsExactlyInAnyOrder("PASS", "PASS", "FAIL");
        }
    }

    /** The records of {@code file}, which the server reader takes and its writer writes back byte for byte. */
    private static List<TestRecord> passesTheServerReader(Path file) throws IOException {
        List<TestRecord> records = VeridgerTestExecutionListenerTest.parseWithVeridger(file);
        assertThat(records.getFirst()).isInstanceOfSatisfying(Header.class,
                h -> assertThat(h.toolVersion()).isEqualTo(ManifestFormat.DEFAULT_TOOL_VERSION));
        assertThat(VeridgerTestExecutionListenerTest.canonicalRoundTrip(records)).as("round trip of %s", file.getFileName())
                .isEqualTo(Files.readString(file, StandardCharsets.UTF_8));
        return records;
    }

    /** The codes of the code group {@code TEST_CASE_KIND} that the schema migrations insert. */
    private static Set<String> seededKinds() throws IOException {
        Path migrations = RepoRoot.path().resolve("ledger-database/src/main/resources/db");
        Set<String> kinds = new HashSet<>();
        try (Stream<Path> files = Files.list(migrations)) {
            for (Path file : files.filter(f -> f.getFileName().toString().endsWith(".sql")).sorted().toList()) {
                Matcher match = SEEDED_KIND.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (match.find()) {
                    kinds.add(match.group(1));
                }
            }
        }
        return kinds.stream().collect(Collectors.toUnmodifiableSet());
    }
}
