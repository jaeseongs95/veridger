// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIOException;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.TagFilter;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherConfig;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.veridger.adapter.junit5.ClassTemplateTests.TemplateTest;
import org.veridger.adapter.junit5.VeridgerTestExecutionListener.Config;
import org.veridger.testformat.TestRecord;
import org.veridger.testformat.TestRecord.TestLine;
import org.veridger.testing.DirectoryLinks;

@VeridgerKind("UNIT")
class VeridgerJUnitDiscoveryTest {

    private static final AtomicInteger EXECUTION_COUNT = new AtomicInteger();

    @TempDir
    Path tmp;

    @Tag("veridger-fixture")
    @Tag("unit")
    static class DiscoverableTestCase {

        @Test
        @Tag("smoke")
        @VeridgerCase("SHOP-TC-UNIT-0201")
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
        void parameterizedTemplate(String value) {
            assertThat(EXECUTION_COUNT.incrementAndGet() + value).isNotBlank();
        }
    }

    @Tag("veridger-fixture")
    @ParameterizedClass
    @ValueSource(strings = { "x", "y" })
    record ParameterizedTestCase(String value) {

        @Test
        @VeridgerCase("SHOP-TC-UNIT-0203")
        void ofEveryRow() {
            assertThat(EXECUTION_COUNT.incrementAndGet() + value).isNotBlank();
        }

        @Test
        @Tag("smoke")
        @Disabled("turned off in source")
        void turnedOff() {
            assertThat(EXECUTION_COUNT.incrementAndGet()).isPositive();
        }

        @Nested
        class Inside {
            @ParameterizedTest
            @ValueSource(ints = { 1, 2 })
            @VeridgerCase("SHOP-TC-UNIT-0204")
            void rows(int row) {
                assertThat(EXECUTION_COUNT.incrementAndGet() + row).isPositive();
            }
        }
    }

    @Tag("veridger-fixture")
    static class NestedParameterizedTestCase {

        @Nested
        @ParameterizedClass
        @ValueSource(ints = { 1, 2 })
        class Rows {
            @Parameter
            int row;

            @Test
            @VeridgerCase("SHOP-TC-UNIT-0205")
            void ofEveryRow() {
                assertThat(EXECUTION_COUNT.incrementAndGet() + row).isPositive();
            }
        }
    }

    abstract static class SharedCases {
        @Test
        @VeridgerCase("SHOP-TC-UNIT-0202")
        void isShared() {
            assertThat(EXECUTION_COUNT.incrementAndGet()).isPositive();
        }
    }

    @Tag("veridger-fixture")
    static class ActiveTestCase extends SharedCases {
    }

    @Tag("veridger-fixture")
    @Disabled("turned off in source")
    static class DisabledTestCase extends SharedCases {
    }

    private int discover(Path out, String... args) throws IOException {
        List<String> all = new ArrayList<>(List.of("--out=" + out, "--root=" + RepoRoot.path(),
                "--source-roots=" + RepoRoot.TEST_SOURCES));
        all.addAll(List.of(args));
        return VeridgerJUnitDiscovery.run(all.toArray(String[]::new));
    }

    private static String select(Class<?> type) {
        return "--select-class=" + type.getName();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7351")
    @Test
    @DisplayName("Active, disabled and parameterized tests are found without running any of them")
    void discoversTestsWithoutRunningThem() throws IOException {
        EXECUTION_COUNT.set(0);
        Path out = tmp.resolve("manifest.ndjson");

        int count = discover(out, "--framework=junit6", "--suite=backend", "--tool=own-discovery", "--tool-version=1.2",
                select(DiscoverableTestCase.class));

        assertThat(EXECUTION_COUNT.get()).isZero();
        assertThat(count).isEqualTo(3);
        assertThat(ManifestFiles.header(out)).satisfies(header -> {
            assertThat(header.tool()).isEqualTo("own-discovery");
            assertThat(header.toolVersion()).isEqualTo("1.2");
            assertThat(header.suite()).isEqualTo("backend");
            assertThat(header.variant()).isNull();
        });
        Map<String, TestLine> tests = ManifestFiles.tests(out);
        String prefix = DiscoverableTestCase.class.getName() + ".";
        assertThat(tests.get(prefix + "activeTest()")).satisfies(test -> {
            assertThat(test.caseKind()).isEqualTo("UNIT");
            assertThat(test.caseIds()).containsExactly("SHOP-TC-UNIT-0201");
            assertThat(test.framework()).isEqualTo("junit6");
            assertThat(test.path()).isEqualTo(RepoRoot.TEST_SOURCES + "/org/veridger/adapter/junit5/VeridgerJUnitDiscoveryTest.java");
            assertThat(test.disabled()).isFalse();
        });
        assertThat(tests.get(prefix + "disabledTest()").disabled()).isTrue();
        assertThat(tests.get(prefix + "parameterizedTemplate(String)").disabled()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8015")
    @Test
    @DisplayName("The tests of a parameterized class, top-level or nested, and of the classes nested in it are found without running it, and the tag filters select them")
    void discoversTheTestsOfAParameterizedClass() throws IOException {
        EXECUTION_COUNT.set(0);
        Path out = tmp.resolve("manifest.ndjson");
        String type = select(ParameterizedTestCase.class);
        String name = ParameterizedTestCase.class.getName();

        discover(out, type);

        Map<String, TestLine> tests = ManifestFiles.tests(out);
        assertThat(tests).containsOnlyKeys(name + ".ofEveryRow()", name + ".turnedOff()", name + "$Inside.rows(int)");
        assertThat(tests.get(name + ".ofEveryRow()")).satisfies(test -> {
            assertThat(test.caseKind()).isEqualTo("UNIT");
            assertThat(test.caseIds()).containsExactly("SHOP-TC-UNIT-0203");
            assertThat(test.path()).isEqualTo(RepoRoot.TEST_SOURCES + "/org/veridger/adapter/junit5/VeridgerJUnitDiscoveryTest.java");
            assertThat(test.disabled()).isFalse();
        });
        assertThat(tests.get(name + ".turnedOff()").disabled()).isTrue();
        assertThat(tests.get(name + "$Inside.rows(int)").caseIds()).containsExactly("SHOP-TC-UNIT-0204");

        discover(out, type, "--exclude-tag=smoke");
        assertThat(ManifestFiles.tests(out)).containsOnlyKeys(name + ".ofEveryRow()", name + "$Inside.rows(int)");
        discover(out, type, "--include-tag=smoke");
        assertThat(ManifestFiles.tests(out)).containsOnlyKeys(name + ".turnedOff()");

        discover(out, select(NestedParameterizedTestCase.class));
        assertThat(ManifestFiles.tests(out).values()).singleElement().satisfies(test -> {
            assertThat(test.name()).isEqualTo(NestedParameterizedTestCase.class.getName() + "$Rows.ofEveryRow()");
            assertThat(test.caseIds()).containsExactly("SHOP-TC-UNIT-0205");
        });
        assertThat(EXECUTION_COUNT.get()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8137")
    @Test
    @DisplayName("Two threads that discover the same parameterized class with other filters get the tests of their own plan each")
    void discoveriesOfTwoThreadsDoNotMix() {
        Launcher launcher = LauncherFactory.create(LauncherConfig.builder().addPostDiscoveryFilters(new ClassTemplateTests()).build());
        TestPlan own = launcher.discover(parameterizedClass().build());

        List<TemplateTest> ofTheOther = CompletableFuture.supplyAsync(() -> ClassTemplateTests.of(
                launcher.discover(parameterizedClass().filters(TagFilter.excludeTags("smoke")).build()))).join();

        assertThat(ofTheOther).extracting(test -> test.method().getMethodName()).containsOnly("ofEveryRow", "rows");
        assertThat(ClassTemplateTests.of(own)).extracting(test -> test.method().getMethodName())
                .containsOnly("ofEveryRow", "turnedOff", "rows");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8146")
    @Test
    @DisplayName("Of several plans that one thread discovers, each has its own tests once, also when the launcher has the filter twice and another thread asks")
    void everyPlanKeepsItsOwnTests() {
        Launcher launcher = LauncherFactory.create(LauncherConfig.builder()
                .addPostDiscoveryFilters(new ClassTemplateTests(), new ClassTemplateTests()).build());
        TestPlan all = launcher.discover(parameterizedClass().build());
        TestPlan filtered = launcher.discover(parameterizedClass().filters(TagFilter.excludeTags("smoke")).build());

        assertThat(methodsOf(all)).containsExactlyInAnyOrder("ofEveryRow", "turnedOff", "rows");
        assertThat(methodsOf(filtered)).containsExactlyInAnyOrder("ofEveryRow", "rows");
        assertThat(CompletableFuture.supplyAsync(() -> methodsOf(all)).join())
                .containsExactlyInAnyOrder("ofEveryRow", "turnedOff", "rows");
    }

    private static List<String> methodsOf(TestPlan plan) {
        return ClassTemplateTests.of(plan).stream().map(test -> test.method().getMethodName()).toList();
    }

    private static LauncherDiscoveryRequestBuilder parameterizedClass() {
        return LauncherDiscoveryRequestBuilder.request().selectors(DiscoverySelectors.selectClass(ParameterizedTestCase.class));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7352")
    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    @DisplayName("A test that one class runs and another switches off is not disabled in the discovery, the listener and the merger, whichever comes first")
    void aTestIsDisabledOnlyWhereItNeverRuns(boolean activeFirst) throws IOException {
        Class<?> first = activeFirst ? ActiveTestCase.class : DisabledTestCase.class;
        Class<?> second = activeFirst ? DisabledTestCase.class : ActiveTestCase.class;
        Path discovered = tmp.resolve("discovered.ndjson");
        discover(discovered, select(first), select(second));
        Path listened = tmp.resolve("listened.ndjson");
        ListenerRuns.run(Map.of(VeridgerTestExecutionListener.PROP_MANIFEST_OUT, listened.toString(),
                VeridgerTestExecutionListener.PROP_PROJECT_ROOT, tmp.toString()), first, second);
        Path one = tmp.resolve("one.ndjson");
        Path two = tmp.resolve("two.ndjson");
        discover(one, select(first));
        discover(two, select(second));
        Path merged = tmp.resolve("merged.ndjson");
        VeridgerNdjsonMerger.run(new String[] { "--mode=manifest", "--out=" + merged, one.toString(), two.toString() });

        for (Path file : List.of(discovered, listened, merged)) {
            assertThat(ManifestFiles.tests(file).values()).as(file.getFileName().toString()).singleElement().satisfies(test -> {
                assertThat(test.name()).isEqualTo(SharedCases.class.getName() + ".isShared()");
                assertThat(test.disabled()).isFalse();
            });
        }
        assertThat(ManifestFiles.tests(activeFirst ? two : one).values()).singleElement()
                .satisfies(test -> assertThat(test.disabled()).isTrue());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7353")
    @Test
    @DisplayName("Packages, class path roots and the class path itself select the tests of this module, whose fixtures share no number")
    void selectors() throws IOException, URISyntaxException {
        Path packageOut = tmp.resolve("package.ndjson");
        VeridgerJUnitDiscovery.main(new String[] { "--out=" + packageOut, "--root=" + RepoRoot.path(),
                "--select-package=org.veridger.adapter.junit5" });
        assertThat(ManifestFiles.header(packageOut).suite()).isEqualTo("junit5");
        assertThat(ManifestFiles.tests(packageOut)).containsKey(DiscoverableTestCase.class.getName() + ".activeTest()");

        Path classes = Path.of(VeridgerJUnitDiscoveryTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        int inRoot = discover(tmp.resolve("root.ndjson"), "--classpath-root=" + classes);
        int inClasspath = discover(tmp.resolve("classpath.ndjson"));
        assertThat(inRoot).isEqualTo(ManifestFiles.tests(packageOut).size());
        assertThat(inClasspath).isGreaterThanOrEqualTo(inRoot);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7354")
    @Test
    @DisplayName("Missing, blank and unknown options are refused")
    void refusesArguments() {
        for (String[] args : new String[][] { { "--select-class=foo.Bar" }, { "--out= " }, { "--out=x.ndjson", "--unknown=1" },
                { "--out=x.ndjson", "--exclude-tag= " }, { "--out=x.ndjson", "--include-tag=" },
                { "--out=x.ndjson", "--suite=back end" } }) {
            assertThatIllegalArgumentException().as(String.join(" ", args)).isThrownBy(() -> VeridgerJUnitDiscovery.run(args));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7355")
    @Test
    @DisplayName("A project root or a class path root that steps back out of a link is refused, in the options and in the settings")
    void refusesARootBehindALink() throws IOException {
        Path link = tmp.resolve("link");
        DirectoryLinks.createDirectoryLink(link, Files.createDirectory(tmp.resolve("real")));
        String behind = link + "/..";
        Path out = tmp.resolve("out.ndjson");

        for (String option : List.of("--root=", "--classpath-root=")) {
            assertThatIOException().as(option)
                    .isThrownBy(() -> VeridgerJUnitDiscovery.run(new String[] { "--out=" + out, option + behind }))
                    .withMessageContaining("step back out of a symlink");
        }
        assertThatIllegalArgumentException().isThrownBy(() -> Config.from(ListenerRuns.request(
                        Map.of(VeridgerTestExecutionListener.PROP_PROJECT_ROOT, behind), ActiveTestCase.class)
                        .getConfigurationParameters()))
                .withMessageContaining(behind);
        assertThat(out).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7356")
    @Test
    @DisplayName("The tag filters of the build select the tests; a list that arrives empty filters nothing")
    void tags() throws IOException {
        Path out = tmp.resolve("filtered.ndjson");
        String type = select(DiscoverableTestCase.class);

        assertThat(discover(out, type, "--include-tag=smoke")).isEqualTo(1);
        assertThat(ManifestFiles.tests(out)).containsOnlyKeys(DiscoverableTestCase.class.getName() + ".activeTest()");
        assertThat(discover(out, type, "--include-tags=smoke, nonexistent-tag", "--exclude-tags=slow")).isEqualTo(1);
        assertThat(discover(out, type, "--exclude-tag=smoke")).isEqualTo(2);
        assertThat(discover(out, type, "--include-tags=", "--exclude-tags=")).isEqualTo(3);

        List<String> tags = new ArrayList<>();
        VeridgerJUnitDiscovery.addSplitTags(null, tags);
        VeridgerJUnitDiscovery.addSplitTags("(fast & !slow), ui , (sec | mig)", tags);
        assertThat(tags).containsExactly("(fast & !slow)", "ui", "(sec | mig)");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7357")
    @Test
    @DisplayName("The files of the listener, the discovery and the merger pass the server reader and come back from its writer unchanged")
    void theServerTakesTheFiles() throws IOException {
        Path manifest = tmp.resolve("manifest.ndjson");
        Path results = tmp.resolve("results.ndjson");
        ListenerRuns.run(Map.of(VeridgerTestExecutionListener.PROP_MANIFEST_OUT, manifest.toString(),
                VeridgerTestExecutionListener.PROP_RESULTS_OUT, results.toString(),
                VeridgerTestExecutionListener.PROP_PROJECT_ROOT, RepoRoot.path().toString(),
                VeridgerTestExecutionListener.PROP_VARIANT, "ubuntu",
                VeridgerTestExecutionListener.PROP_SOURCE_ROOTS, RepoRoot.TEST_SOURCES),
                DiscoverableTestCase.class, ActiveTestCase.class);
        Path discovered = tmp.resolve("discovered.ndjson");
        discover(discovered, select(DiscoverableTestCase.class), select(ActiveTestCase.class));
        Path mergedManifest = tmp.resolve("merged-manifest.ndjson");
        VeridgerNdjsonMerger.run(new String[] { "--mode=manifest", "--out=" + mergedManifest, manifest.toString(),
                discovered.toString() });
        Path mergedResults = tmp.resolve("merged-results.ndjson");
        VeridgerNdjsonMerger.run(new String[] { "--mode=results", "--out=" + mergedResults, results.toString() });

        for (Path file : List.of(manifest, results, discovered, mergedManifest, mergedResults)) {
            List<TestRecord> records = ManifestFiles.read(file);
            assertThat(records).as(file.getFileName().toString()).hasSizeGreaterThan(1);
            assertThat(ManifestFiles.written(records)).as(file.getFileName().toString()).isEqualTo(Files.readString(file));
        }
        assertThat(ManifestFiles.tests(mergedManifest).keySet()).isEqualTo(ManifestFiles.tests(discovered).keySet());
        assertThat(ManifestFiles.results(mergedResults)).isEqualTo(ManifestFiles.results(results));
    }
}
