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
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

class VeridgerCaseSdkTest {

    @Tag("veridger-fixture")
    @VeridgerCase(tags = {"suite-sdk", "core"})
    static class AnnotatedSampleSuite {

        @Test
        @Tag("junit-tag")
        @VeridgerCase(key = "auth.login.stable_key", name = "Stable login contract", tags = {"security", "core"})
        void renamedMethodKeepsKey() {
            assertThat(1 + 1).isEqualTo(2);
        }

        @ParameterizedTest
        @ValueSource(strings = {"alpha", "beta"})
        @VeridgerCase(key = "auth.token.matrix", tags = {"matrix"})
        void parameterizedWithCustomKey(String value) {
            assertThat(value).isNotBlank();
        }
    }

    static final class InvalidKeyHolder {

        @VeridgerCase(key = "PRJ-I-0001")
        void forbiddenLedgerIdKey() {
            // intentionally not annotated with @Test so package discovery does not scan an invalid fixture
        }
    }

    @Test
    @DisplayName("@VeridgerCase overrides key and display name, merges class/method tags with @Tag, and runs identically in discovery and execution")
    void sdkAnnotationWorksInDiscoveryAndExecution(@TempDir Path tempDir) throws Exception {
        Launcher launcher = LauncherFactory.create();
        LauncherDiscoveryRequest req = LauncherDiscoveryRequestBuilder.request()
                .selectors(DiscoverySelectors.selectMethod(AnnotatedSampleSuite.class, "renamedMethodKeepsKey"),
                        DiscoverySelectors.selectMethod(AnnotatedSampleSuite.class, "parameterizedWithCustomKey",
                                String.class.getName()))
                .build();

        Path manifestFile = tempDir.resolve("manifest.ndjson");
        Path resultsFile = tempDir.resolve("results.ndjson");
        VeridgerTestExecutionListener.Config config = new VeridgerTestExecutionListener.Config(
                manifestFile.toString(), resultsFile.toString(), tempDir, "junit", "test-tool", "16.1.0", List.of());
        VeridgerTestExecutionListener listener = new VeridgerTestExecutionListener(config, System::nanoTime);
        launcher.registerTestExecutionListeners(listener);
        launcher.execute(req);

        List<String> manifestLines = Files.readAllLines(manifestFile, StandardCharsets.UTF_8);
        List<String> resultLines = Files.readAllLines(resultsFile, StandardCharsets.UTF_8);

        assertThat(manifestLines).anySatisfy(line -> assertThat(line)
                .contains("\"key\":\"auth.login.stable_key\"")
                .contains("\"name\":\"Stable login contract\"")
                .contains("\"tags\":[\"core\",\"junit-tag\",\"security\",\"suite-sdk\",\"veridger-fixture\"]"));
        assertThat(manifestLines).anySatisfy(line -> assertThat(line)
                .contains("\"key\":\"auth.token.matrix[#1]\"")
                .contains("\"tags\":[\"core\",\"matrix\",\"suite-sdk\",\"veridger-fixture\"]"));
        assertThat(manifestLines).anySatisfy(line -> assertThat(line)
                .contains("\"key\":\"auth.token.matrix[#2]\""));
        assertThat(resultLines).anySatisfy(line -> assertThat(line)
                .contains("\"key\":\"auth.login.stable_key\"")
                .contains("\"outcome\":\"PASS\""));
        assertThat(resultLines).anySatisfy(line -> assertThat(line)
                .contains("\"key\":\"auth.token.matrix[#1]\"")
                .contains("\"outcome\":\"PASS\""));
    }

    @Test
    @DisplayName("@VeridgerCase rejects ledger IDs embedded in custom key")
    void rejectsLedgerIdInCustomKey() throws Exception {
        var method = InvalidKeyHolder.class.getDeclaredMethod("forbiddenLedgerIdKey");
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
        JUnitKeyBuilder builder = new JUnitKeyBuilder(null, List.of());
        assertThatThrownBy(() -> builder.keyOf(leaf))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ledger ID");
    }
}
