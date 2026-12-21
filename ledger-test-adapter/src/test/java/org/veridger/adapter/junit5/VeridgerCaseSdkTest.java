// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

class VeridgerCaseSdkTest {

    /** The test task runs classes in parallel; a nested launch runs its fixture classes one after another (a shared clock). */
    private static final String PARALLEL_ENABLED = "junit.jupiter.execution.parallel.enabled";

    @Tag("veridger-fixture")
    @VeridgerCase(kind = "SEC", tags = {"suite-sdk", "core"})
    static class AnnotatedSampleSuite {

        @Test
        @Tag("junit-tag")
        @VeridgerCase(
                testRef = "auth.login.stable_ref",
                title = "Stable login contract (PRJ-S-0001)",
                purpose = "Verify login contract for PRJ-S-0001",
                preconditions = "Active user account",
                steps = "1. Submit credentials",
                expectedResult = "Session issued",
                priority = "P1",
                tags = {"security", "core"})
        void renamedMethodKeepsKey() {
            assertThat(1 + 1).isEqualTo(2);
        }

        @ParameterizedTest
        @ValueSource(strings = {"alpha", "beta"})
        @VeridgerCase(kind = "INT", testRef = "auth.token.matrix", tags = {"matrix"})
        void parameterizedWithCustomKey(String value) {
            assertThat(value).isNotBlank();
        }
    }

    static final class InvalidKeyHolder {

        @VeridgerCase(testRef = "PRJ-I-0001")
        void forbiddenLedgerIdKey() {
            // intentionally not annotated with @Test so package discovery does not scan an invalid fixture
        }

        @VeridgerCase(testRef = "PRJ-TC-UNIT-0001")
        void forbiddenKindCodedTcKey() {
            // intentionally not annotated with @Test so package discovery does not scan an invalid fixture
        }
    }

    @Test
    @DisplayName("@VeridgerCase emits v2 QA metadata, inherits class kind/tags, and runs identically in discovery and execution")
    void sdkAnnotationWorksInDiscoveryAndExecution(@TempDir Path tempDir) throws Exception {
        java.nio.file.Files.writeString(tempDir.resolve(TestKindMap.FILE_NAME), "** = UNIT\n",
                java.nio.charset.StandardCharsets.UTF_8);
        Launcher launcher = LauncherFactory.create();
        LauncherDiscoveryRequest req = LauncherDiscoveryRequestBuilder.request().configurationParameter(PARALLEL_ENABLED, "false")
                .selectors(DiscoverySelectors.selectMethod(AnnotatedSampleSuite.class, "renamedMethodKeepsKey"),
                        DiscoverySelectors.selectMethod(AnnotatedSampleSuite.class, "parameterizedWithCustomKey",
                                String.class.getName()))
                .build();

        Path manifestFile = tempDir.resolve("manifest.ndjson");
        Path resultsFile = tempDir.resolve("results.ndjson");
        VeridgerTestExecutionListener.Config config = new VeridgerTestExecutionListener.Config(
                manifestFile.toString(), resultsFile.toString(), tempDir, "junit", "test-tool",
                ManifestFormat.DEFAULT_TOOL_VERSION, List.of());
        VeridgerTestExecutionListener listener = new VeridgerTestExecutionListener(config, System::nanoTime);
        launcher.registerTestExecutionListeners(listener);
        launcher.execute(req);

        List<String> manifestLines = Files.readAllLines(manifestFile, StandardCharsets.UTF_8);
        List<String> resultLines = Files.readAllLines(resultsFile, StandardCharsets.UTF_8);

        assertThat(manifestLines).anySatisfy(line -> assertThat(line)
                .contains("\"format_version\":2")
                .contains("\"case_kind\":\"SEC\"")
                .contains("\"test_ref\":\"auth.login.stable_ref\"")
                .contains("\"title\":\"Stable login contract (PRJ-S-0001)\"")
                .contains("\"purpose\":\"Verify login contract for PRJ-S-0001\"")
                .contains("\"preconditions\":\"Active user account\"")
                .contains("\"steps\":\"1. Submit credentials\"")
                .contains("\"expected_result\":\"Session issued\"")
                .contains("\"priority\":\"P1\"")
                .contains("\"tags\":[\"core\",\"junit-tag\",\"security\",\"suite-sdk\",\"veridger-fixture\"]"));
        assertThat(manifestLines).anySatisfy(line -> assertThat(line)
                .contains("\"case_kind\":\"INT\"")
                .contains("\"test_ref\":\"auth.token.matrix\"")
                .contains("\"tags\":[\"core\",\"matrix\",\"suite-sdk\",\"veridger-fixture\"]"));
        assertThat(manifestLines).noneMatch(line -> line.contains("[#1]") || line.contains("[#2]"));
        assertThat(resultLines).anySatisfy(line -> assertThat(line)
                .contains("\"format_version\":2")
                .contains("\"test_ref\":\"auth.login.stable_ref\"")
                .contains("\"outcome\":\"PASS\""));
        assertThat(resultLines).anySatisfy(line -> assertThat(line)
                .contains("\"test_ref\":\"auth.token.matrix\"")
                .contains("\"outcome\":\"PASS\"")
                .contains("\"attempts\":2"));
        assertThat(resultLines).noneMatch(line -> line.contains("[#1]") || line.contains("[#2]"));

        // Discovery manifest produces the exact same test_ref set as execution results
        Path discoveredManifest = tempDir.resolve("discovered.ndjson");
        int discoveredCount = VeridgerJUnitDiscovery.run(new String[] {
                "--out=" + discoveredManifest,
                "--root=" + tempDir,
                "--select-class=" + AnnotatedSampleSuite.class.getName()
        });
        assertThat(discoveredCount).isEqualTo(2);
        List<String> discoveredLines = Files.readAllLines(discoveredManifest, StandardCharsets.UTF_8);
        assertThat(discoveredLines).anyMatch(l -> l.contains("\"test_ref\":\"auth.login.stable_ref\""));
        assertThat(discoveredLines).anyMatch(l -> l.contains("\"test_ref\":\"auth.token.matrix\""));
    }

    @Test
    @DisplayName("@VeridgerCase rejects record and TC-<KIND>-<NNNN> ledger IDs embedded in testRef")
    void rejectsLedgerIdInCustomKey() throws Exception {
        JUnitKeyBuilder builder = new JUnitKeyBuilder(null, List.of(), TestKindMap.parse(""));
        for (String methodName : List.of("forbiddenLedgerIdKey", "forbiddenKindCodedTcKey")) {
            var method = InvalidKeyHolder.class.getDeclaredMethod(methodName);
            var descriptor = new org.junit.platform.engine.support.descriptor.AbstractTestDescriptor(
                    org.junit.platform.engine.UniqueId.forEngine("junit-jupiter"),
                    "forbidden",
                    org.junit.platform.engine.support.descriptor.MethodSource.from(InvalidKeyHolder.class, method)) {
                @Override
                public Type getType() {
                    return Type.TEST;
                }
            };
            TestIdentifier leaf = TestIdentifier.from(descriptor);
            assertThatThrownBy(() -> builder.keyOf(leaf))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("ledger ID");
        }
    }
}
