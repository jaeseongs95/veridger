// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.application.tests.ingest.TestRecord.Header;

class VeridgerJUnitDiscoveryTest {

    private static final AtomicInteger EXECUTION_COUNT = new AtomicInteger();

    @TempDir
    Path tmp;

    /** Every producer needs the kind map at the project root; these tests use the temporary folder as the root. */
    @org.junit.jupiter.api.BeforeEach
    void writeKindMap() throws java.io.IOException {
        java.nio.file.Files.writeString(tmp.resolve(TestKindMap.FILE_NAME), "** = UNIT\n",
                java.nio.charset.StandardCharsets.UTF_8);
    }

    @Tag("veridger-fixture")
    @Tag("unit")
    static class DiscoverableTestCase {

        @Test
        @Tag("smoke")
        void activeTest() {
            assertThat(EXECUTION_COUNT.incrementAndGet()).isPositive();
        }

        @Test
        @Disabled("turned off in source")
        void disabledTest() {
            assertThat(EXECUTION_COUNT.incrementAndGet()).isPositive();
        }

        @ParameterizedTest
        @ValueSource(strings = { "x", "y" })
        void parameterizedTemplate(String v) {
            EXECUTION_COUNT.incrementAndGet();
            assertThat(v).isNotBlank();
        }
    }

    @Tag("veridger-fixture")
    static class ActiveSharedRefTestCase {
        @Test
        @VeridgerCase(testRef = "shared.disabled.ref")
        void active() {
            assertThat(true).isTrue();
        }
    }

    @Tag("veridger-fixture")
    static class DisabledSharedRefTestCase {
        @Test
        @Disabled("turned off in source")
        @VeridgerCase(testRef = "shared.disabled.ref")
        void disabled() {
            assertThat(true).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    @DisplayName("A test_ref that one of its tests disables is disabled in the discovery, the listener and the merger, whichever test comes first")
    void aSharedRefIsDisabledInAnyOrder(boolean activeFirst) throws Exception {
        List<Class<?>> suites = activeFirst
                ? List.of(ActiveSharedRefTestCase.class, DisabledSharedRefTestCase.class)
                : List.of(DisabledSharedRefTestCase.class, ActiveSharedRefTestCase.class);
        String first = "--select-class=" + suites.getFirst().getName();
        String second = "--select-class=" + suites.getLast().getName();
        String root = "--root=" + tmp;

        Path discovered = tmp.resolve("discovered.ndjson");
        VeridgerJUnitDiscovery.run(new String[] { "--out=" + discovered, root, first, second });
        Path listened = tmp.resolve("listened.ndjson");
        LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request()
                .configurationParameter("junit.jupiter.execution.parallel.enabled", "false")
                .selectors(suites.stream().map(DiscoverySelectors::selectClass).toList()).build(),
                new VeridgerTestExecutionListener(new VeridgerTestExecutionListener.Config(listened.toString(), null, tmp,
                        null, null, null, List.of()), () -> 0L));
        Path part1 = tmp.resolve("part1.ndjson");
        Path part2 = tmp.resolve("part2.ndjson");
        VeridgerJUnitDiscovery.run(new String[] { "--out=" + part1, root, first });
        VeridgerJUnitDiscovery.run(new String[] { "--out=" + part2, root, second });
        Path merged = tmp.resolve("merged.ndjson");
        VeridgerNdjsonMerger.mergeManifests(List.of(part1, part2), merged.toString(), "t", ManifestFormat.DEFAULT_TOOL_VERSION);

        for (Path file : List.of(discovered, listened, merged)) {
            assertThat(VeridgerTestExecutionListenerTest.parseWithVeridger(file).stream().filter(CaseLine.class::isInstance)
                    .map(CaseLine.class::cast)).as(file.getFileName().toString()).singleElement().satisfies(c -> {
                        assertThat(c.testRef().value()).isEqualTo("shared.disabled.ref");
                        assertThat(c.disabled()).isTrue();
                    });
        }
    }

    @Test
    @DisplayName("Discovery CLI collects active, disabled, and parameterized tests without executing any test method")
    void discoversTestsWithoutExecutingThem() throws Exception {
        EXECUTION_COUNT.set(0);
        Path manifestOut = tmp.resolve("discovered-manifest.ndjson");

        int count = VeridgerJUnitDiscovery.run(new String[] {
                "--out=" + manifestOut,
                "--root=" + RepoRoot.path(),
                "--framework=junit5",
                "--tool=veridger-gradle-discovery",
                "--tool-version=" + ManifestFormat.DEFAULT_TOOL_VERSION,
                "--source-roots=" + RepoRoot.TEST_SOURCES,
                "--select-class=" + DiscoverableTestCase.class.getName()
        });

        assertThat(EXECUTION_COUNT.get()).as("discovery must never execute test bodies").isZero();
        assertThat(count).isEqualTo(3);

        List<TestRecord> parsed = VeridgerTestExecutionListenerTest.parseWithVeridger(manifestOut);
        assertThat(parsed.getFirst()).isInstanceOfSatisfying(Header.class, h -> {
            assertThat(h.tool()).isEqualTo("veridger-gradle-discovery");
            assertThat(h.toolVersion()).isEqualTo(ManifestFormat.DEFAULT_TOOL_VERSION);
        });

        Map<String, CaseLine> byRef = parsed.stream()
                .filter(CaseLine.class::isInstance)
                .map(CaseLine.class::cast)
                .collect(Collectors.toMap(c -> c.testRef().value(), Function.identity()));

        String prefix = DiscoverableTestCase.class.getName() + ".";
        assertThat(byRef.get(prefix + "activeTest()")).satisfies(c -> {
            assertThat(c.caseKind()).isEqualTo("UNIT"); // the kind map of the repository: a test source of src/test is UNIT
            assertThat(c.title()).isEqualTo("activeTest()");
            assertThat(c.purpose()).isEqualTo("activeTest()");
            assertThat(c.disabled()).isFalse();
            assertThat(c.tags()).containsExactly("smoke", "unit", "veridger-fixture");
            assertThat(c.path()).endsWith("VeridgerJUnitDiscoveryTest.java");
        });
        assertThat(byRef.get(prefix + "disabledTest()").disabled()).isTrue();
        assertThat(byRef.get(prefix + "parameterizedTemplate(String)").disabled()).isFalse();
    }

    @Test
    @DisplayName("Discovery CLI supports main(), --select-package, --classpath-root, and rejects missing --out or unknown options")
    void validatesCliArgumentsAndSelectors() throws Exception {
        Path outPkg = tmp.resolve("pkg-manifest.ndjson");
        VeridgerJUnitDiscovery.main(new String[] {
                "--out=" + outPkg,
                "--root=" + RepoRoot.path(),
                "--select-package=org.veridger.adapter.junit5"
        });
        assertThat(VeridgerTestExecutionListenerTest.parseWithVeridger(outPkg).size()).isGreaterThan(5);

        Path testClassesDir = Path.of(VeridgerJUnitDiscoveryTest.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        Path outRoot = tmp.resolve("cp-manifest.ndjson");
        int cpCount = VeridgerJUnitDiscovery.run(new String[] {
                "--out=" + outRoot,
                "--root=" + RepoRoot.path(),
                "--classpath-root=" + testClassesDir
        });
        assertThat(cpCount).isGreaterThan(5);

        Path outDefault = tmp.resolve("default-manifest.ndjson");
        int defaultCount = VeridgerJUnitDiscovery.run(new String[] { "--out=" + outDefault, "--root=" + RepoRoot.path() });
        assertThat(defaultCount).isGreaterThan(5);

        assertThatThrownBy(() -> VeridgerJUnitDiscovery.run(new String[] { "--select-class=foo.Bar" }))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VeridgerJUnitDiscovery.run(new String[] { "--out=x.ndjson", "--unknown=1" }))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VeridgerJUnitDiscovery.run(new String[] { "--out=x.ndjson", "--exclude-tag=  " }))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VeridgerJUnitDiscovery.run(new String[] { "--out=x.ndjson", "--include-tag=" }))
                .isInstanceOf(IllegalArgumentException.class);

        // The Maven profile passes the properties groups and excludedGroups as --include-tags/--exclude-tags lists; an
        // unset property arrives empty and filters nothing.
        Path listFilteredOut = tmp.resolve("list-filtered.ndjson");
        int listCount = VeridgerJUnitDiscovery.run(new String[] {
                "--out=" + listFilteredOut,
                "--root=" + RepoRoot.path(),
                "--select-class=" + DiscoverableTestCase.class.getName(),
                "--include-tags=smoke, nonexistent-tag",
                "--exclude-tags=slow"
        });
        assertThat(listCount).isEqualTo(1);
        List<TestRecord> listParsed = VeridgerTestExecutionListenerTest.parseWithVeridger(listFilteredOut);
        assertThat(listParsed.stream().filter(CaseLine.class::isInstance).map(c -> ((CaseLine) c).testRef().value()))
                .containsExactly(DiscoverableTestCase.class.getName() + ".activeTest()");

        Path unsetOut = tmp.resolve("unset-properties.ndjson");
        int unsetCount = VeridgerJUnitDiscovery.run(new String[] {
                "--out=" + unsetOut,
                "--root=" + RepoRoot.path(),
                "--select-class=" + DiscoverableTestCase.class.getName(),
                "--include-tags=",
                "--exclude-tags="
        });
        assertThat(unsetCount).isEqualTo(3);
    }

    @Test
    @DisplayName("Discovery CLI applies repeatable --exclude-tag and --include-tag filters cleanly")
    void filtersDiscoveryByIncludeAndExcludeTags() throws Exception {
        Path excludedOut = tmp.resolve("excluded-manifest.ndjson");
        int excludedCount = VeridgerJUnitDiscovery.run(new String[] {
                "--out=" + excludedOut,
                "--root=" + RepoRoot.path(),
                "--select-package=org.veridger.adapter.junit5",
                "--exclude-tag=veridger-fixture"
        });
        assertThat(excludedCount).isPositive();
        List<CaseLine> excludedCases = VeridgerTestExecutionListenerTest.parseWithVeridger(excludedOut).stream()
                .filter(CaseLine.class::isInstance)
                .map(CaseLine.class::cast)
                .toList();
        assertThat(excludedCases).allSatisfy(c -> assertThat(Objects.requireNonNullElse(c.tags(), List.of()))
                .doesNotContain("veridger-fixture"));

        Path includedOut = tmp.resolve("included-manifest.ndjson");
        int includedCount = VeridgerJUnitDiscovery.run(new String[] {
                "--out=" + includedOut,
                "--root=" + RepoRoot.path(),
                "--select-class=" + DiscoverableTestCase.class.getName(),
                "--include-tag=smoke"
        });
        assertThat(includedCount).isEqualTo(1);
        List<CaseLine> includedCases = VeridgerTestExecutionListenerTest.parseWithVeridger(includedOut).stream()
                .filter(CaseLine.class::isInstance)
                .map(CaseLine.class::cast)
                .toList();
        assertThat(includedCases).extracting(c -> c.testRef().value())
                .containsExactly(DiscoverableTestCase.class.getName() + ".activeTest()");
    }

    @Test
    @DisplayName("writeManifest writes atomically and returns the normalized destination path")
    void writeManifestReturnsNormalizedTargetPath() throws Exception {
        Path target = tmp.resolve("nested").resolve("..").resolve("direct-manifest.ndjson");
        List<ManifestFormat.CaseEntry> cases = List.of(new ManifestFormat.CaseEntry(
                "UNIT", "org.example.DirectTest.one()", "one", "Checks direct write",
                "junit5", "src/test/java/DirectTest.java", List.of("fast"), false));

        Path written = VeridgerJUnitDiscovery.writeManifest(
                target.toString(), "veridger-direct-discovery", ManifestFormat.DEFAULT_TOOL_VERSION, cases);

        assertThat(written).isEqualTo(target.toAbsolutePath().normalize()).isRegularFile();
        List<TestRecord> parsed = VeridgerTestExecutionListenerTest.parseWithVeridger(written);
        assertThat(parsed.getFirst()).isInstanceOfSatisfying(Header.class,
                h -> assertThat(h.tool()).isEqualTo("veridger-direct-discovery"));
        assertThat(parsed).hasSize(2);
    }
}
