// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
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
    static class DiscoverableSuite {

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
                "--tool-version=17.0.0",
                "--source-roots=" + RepoRoot.TEST_SOURCES,
                "--select-class=" + DiscoverableSuite.class.getName()
        });

        assertThat(EXECUTION_COUNT.get()).as("discovery must never execute test bodies").isZero();
        assertThat(count).isEqualTo(3);

        List<TestRecord> parsed = VeridgerTestExecutionListenerTest.parseWithVeridger(manifestOut);
        assertThat(parsed.getFirst()).isInstanceOfSatisfying(Header.class, h -> {
            assertThat(h.tool()).isEqualTo("veridger-gradle-discovery");
            assertThat(h.toolVersion()).isEqualTo("17.0.0");
        });

        Map<String, CaseLine> byRef = parsed.stream()
                .filter(CaseLine.class::isInstance)
                .map(CaseLine.class::cast)
                .collect(Collectors.toMap(c -> c.testRef().value(), Function.identity()));

        String prefix = DiscoverableSuite.class.getName() + ".";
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

        // --maven-pom reads Surefire <groups> and <excludedGroups>, and CLI --include-tags/--exclude-tags override them
        Path pom = tmp.resolve("pom.xml");
        java.nio.file.Files.writeString(pom, """
                <project>
                  <build>
                    <plugins>
                      <plugin>
                        <groupId>org.apache.maven.plugins</groupId>
                        <artifactId>maven-surefire-plugin</artifactId>
                        <configuration>
                          <groups>smoke</groups>
                          <excludedGroups>slow</excludedGroups>
                        </configuration>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """, java.nio.charset.StandardCharsets.UTF_8);
        Path pomFilteredOut = tmp.resolve("pom-filtered.ndjson");
        int pomCount = VeridgerJUnitDiscovery.run(new String[] {
                "--out=" + pomFilteredOut,
                "--root=" + RepoRoot.path(),
                "--select-class=" + DiscoverableSuite.class.getName(),
                "--include-tags=",
                "--exclude-tags=",
                "--maven-pom=" + pom
        });
        assertThat(pomCount).isEqualTo(1);
        List<TestRecord> pomParsed = VeridgerTestExecutionListenerTest.parseWithVeridger(pomFilteredOut);
        assertThat(pomParsed.stream().filter(CaseLine.class::isInstance).map(c -> ((CaseLine) c).testRef().value()))
                .containsExactly(DiscoverableSuite.class.getName() + ".activeTest()");

        // CLI --include-tags overrides pom <groups>
        Path cliOverrideOut = tmp.resolve("cli-override.ndjson");
        int cliCount = VeridgerJUnitDiscovery.run(new String[] {
                "--out=" + cliOverrideOut,
                "--root=" + RepoRoot.path(),
                "--select-class=" + DiscoverableSuite.class.getName(),
                "--include-tags=nonexistent-tag",
                "--maven-pom=" + pom
        });
        assertThat(cliCount).isZero();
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
        assertThat(excludedCases).noneMatch(c -> c.tags().contains("veridger-fixture"));

        Path includedOut = tmp.resolve("included-manifest.ndjson");
        int includedCount = VeridgerJUnitDiscovery.run(new String[] {
                "--out=" + includedOut,
                "--root=" + RepoRoot.path(),
                "--select-class=" + DiscoverableSuite.class.getName(),
                "--include-tag=smoke"
        });
        assertThat(includedCount).isEqualTo(1);
        List<CaseLine> includedCases = VeridgerTestExecutionListenerTest.parseWithVeridger(includedOut).stream()
                .filter(CaseLine.class::isInstance)
                .map(CaseLine.class::cast)
                .toList();
        assertThat(includedCases).extracting(c -> c.testRef().value())
                .containsExactly(DiscoverableSuite.class.getName() + ".activeTest()");
    }
}
