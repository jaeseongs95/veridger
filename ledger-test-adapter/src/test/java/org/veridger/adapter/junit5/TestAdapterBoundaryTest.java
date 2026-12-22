// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.Serial;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.engine.ConfigurationParameters;
import org.junit.platform.engine.OutputDirectoryCreator;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.EngineDescriptor;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.veridger.testing.DirectoryLinks;

class TestAdapterBoundaryTest {

    /** The test task runs classes in parallel; a nested launch runs its fixture classes one after another (a shared clock). */
    private static final String PARALLEL_ENABLED = "junit.jupiter.execution.parallel.enabled";

    private static final String VERSION = ManifestFormat.DEFAULT_TOOL_VERSION;

    @TempDir
    Path tmp;

    /** Every producer needs the kind map at the project root; these tests use the temporary folder as the root. */
    @org.junit.jupiter.api.BeforeEach
    void writeKindMap() throws java.io.IOException {
        java.nio.file.Files.writeString(tmp.resolve(TestKindMap.FILE_NAME), "** = UNIT\n",
                java.nio.charset.StandardCharsets.UTF_8);
    }

    @Tag("veridger-fixture")
    static class MixedDisabledTestCase {

        @Test
        void activeCase() {
            assertThat(MixedDisabledTestCase.class.getSimpleName()).isEqualTo("MixedDisabledTestCase");
        }

        @Test
        @Disabled("method disabled")
        void disabledCase() {
            assertThat(MixedDisabledTestCase.class.getSimpleName()).isEqualTo("MixedDisabledTestCase");
        }
    }

    @Tag("veridger-fixture")
    @Disabled("enclosing disabled")
    static class DisabledParentTestCase {
        @Test
        void childCase() {
            assertThat(DisabledParentTestCase.class.getSimpleName()).isEqualTo("DisabledParentTestCase");
        }
    }

    private static final class CustomTestSource implements TestSource {
        @Serial
        private static final long serialVersionUID = 1L;
    }

    private static final ConfigurationParameters EMPTY_CONFIG = new ConfigurationParameters() {
        @Override
        public Optional<String> get(String key) {
            return Optional.empty();
        }

        @Override
        public Optional<Boolean> getBoolean(String key) {
            return Optional.empty();
        }

        @Override
        public Set<String> keySet() {
            return Set.of();
        }
    };

    private static final OutputDirectoryCreator NOOP_OUTPUT = new OutputDirectoryCreator() {
        @Override
        public Path getRootDirectory() {
            return Path.of(".");
        }

        @Override
        public Path createOutputDirectory(TestDescriptor testDescriptor) {
            return Path.of(".");
        }
    };

    private static final class SimpleDescriptor extends AbstractTestDescriptor {
        private final Type type;

        SimpleDescriptor(UniqueId id, String displayName, Type type, @Nullable TestSource source) {
            super(id, displayName, source);
            this.type = type;
        }

        @Override
        public Type getType() {
            return type;
        }
    }

    @Test
    void manifestFormatCoversResultFoldTieBreaksSanitizersAndAllControlCategories() {
        // Empty fold defaults to SKIP with 1 attempt.
        ManifestFormat.ResultFold emptyFold = new ManifestFormat.ResultFold("pkg.Empty.case()");
        ManifestFormat.ResultEntry emptyRes = emptyFold.toResult();
        assertThat(emptyRes.outcome()).isEqualTo(ManifestFormat.Outcome.SKIP);
        assertThat(emptyRes.attempts()).isEqualTo(1);

        // Non-pass tie-break: first FAIL has null message, second FAIL fills worstMessage; third FAIL keeps first non-null.
        ManifestFormat.ResultFold failFold = new ManifestFormat.ResultFold("pkg.Fail.case()");
        failFold.addAttempt(ManifestFormat.Outcome.FAIL, -5L, null);
        failFold.addAttempt(ManifestFormat.Outcome.FAIL, null, "first failure message");
        failFold.addAttempt(ManifestFormat.Outcome.FAIL, 10L, "second failure message");
        failFold.addAttempt(ManifestFormat.Outcome.SKIP, 5L, "lower rank");
        ManifestFormat.ResultEntry failRes = failFold.toResult();
        assertThat(failRes.outcome()).isEqualTo(ManifestFormat.Outcome.FAIL);
        assertThat(failRes.message()).isEqualTo("first failure message");
        assertThat(failRes.durationMs()).isEqualTo(15L);

        // sanitizePath drops control-only paths and paths > MAX_PATH_CHARS.
        assertThat(ManifestFormat.sanitizePath("\u0007")).isNull();
        assertThat(ManifestFormat.sanitizePath("a".repeat(ManifestFormat.MAX_PATH_CHARS + 1))).isNull();

        // normalizeTags rejects null, empty, and blank elements matching the server contract.
        assertThat(ManifestFormat.normalizeTags(List.of("smoke", "unit")))
                .containsExactly("smoke", "unit");
        assertThatThrownBy(() -> ManifestFormat.normalizeTags(Arrays.asList(null, "smoke")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeTags(List.of("", "smoke")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeTags(List.of("  ", "smoke")))
                .isInstanceOf(IllegalArgumentException.class);

        // firstNonBlankLine handles CRLF, leading empty lines, and >64 leading blank lines returning null.
        assertThat(ManifestFormat.sanitizeMessage("\r\n\r\nhello\r\nsecond")).isEqualTo("hello");
        assertThat(ManifestFormat.sanitizeMessage("\n".repeat(70) + "too deep")).isNull();

        // All 7 disallowed Unicode categories rejected by checkIdentifierText.
        for (String bad : List.of(
                "x\u0007y", "x\u202Ey", "x\uD800y", "x\u0378y", "x\uE000y", "x\u2028y", "x\u2029y")) {
            assertThatThrownBy(() -> ManifestFormat.checkIdentifierText(bad, "test_ref"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "   ")
    void safeFileWriterRejectsAMissingOrBlankPath(@Nullable String path) {
        assertThatThrownBy(() -> SafeFileWriter.validateOutputPath(path)).isInstanceOf(IOException.class);
    }

    @Test
    void safeFileWriterRejectsRootPathJunctionTargetAndValidatesHelpers() throws Exception {
        // Root directory has no parent on every OS.
        String rootStr = tmp.toAbsolutePath().getRoot().toString();
        assertThatThrownBy(() -> SafeFileWriter.validateOutputPath(rootStr))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("parent");

        // Helper boundary checks (unc/device and drive-relative).
        assertThat(SafeFileWriter.isUncOrDevicePath("a")).isFalse();
        assertThat(SafeFileWriter.isUncOrDevicePath("\\a")).isFalse();
        assertThat(SafeFileWriter.isUncOrDevicePath("/a")).isFalse();
        assertThat(SafeFileWriter.isUncOrDevicePath("a\\")).isFalse();
        assertThat(SafeFileWriter.isUncOrDevicePath("\\\\host\\share")).isTrue();
        assertThat(SafeFileWriter.isUncOrDevicePath("\\/host/share")).isTrue();
        assertThat(SafeFileWriter.isUncOrDevicePath("/\\host/share")).isTrue();

        assertThat(SafeFileWriter.isDriveRelativePath("a")).isFalse();
        assertThat(SafeFileWriter.isDriveRelativePath("ab")).isFalse();
        assertThat(SafeFileWriter.isDriveRelativePath("1:foo")).isFalse();
        assertThat(SafeFileWriter.isDriveRelativePath("{:foo")).isFalse();
        assertThat(SafeFileWriter.isDriveRelativePath("C:")).isTrue();
        assertThat(SafeFileWriter.isDriveRelativePath("C:rel")).isTrue();
        assertThat(SafeFileWriter.isDriveRelativePath("C:\\abs")).isFalse();
        assertThat(SafeFileWriter.isDriveRelativePath("C:/abs")).isFalse();
        assertThat(SafeFileWriter.isReservedWindowsName("NUL .ndjson")).isTrue();
        assertThat(SafeFileWriter.isReservedWindowsName("CON .txt")).isTrue();
        assertThat(SafeFileWriter.isReservedWindowsName("LPT1.")).isTrue();
        assertThat(SafeFileWriter.isReservedWindowsName("normal.ndjson")).isFalse();

        // Junction target and junction ancestor are refused.
        Path realDir = Files.createDirectory(tmp.resolve("real-target"));
        Path linkTarget = tmp.resolve("link-target");
        DirectoryLinks.createDirectoryLink(linkTarget, realDir);
        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(linkTarget.toString(), List.of("{}")))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(linkTarget.resolve("out.ndjson").toString(), List.of("{}")))
                .isInstanceOf(IOException.class);
    }

    @Test
    void ndjsonMergerCoversErrorPathsMergingDefaultsAndStrictJsonParsing() throws Exception {
        Path out = tmp.resolve("merged.ndjson");
        assertThatThrownBy(() -> VeridgerNdjsonMerger.run(new String[] { "--mode=manifest", "--out=   ", out.toString() }))
                .isInstanceOf(IllegalArgumentException.class);

        // Wrong format_version type (string) and value (1).
        Path badVerStr = tmp.resolve("bad-ver-str.ndjson");
        Files.writeString(badVerStr, "{\"format_version\":\"2\",\"kind\":\"header\"}\n", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> VeridgerNdjsonMerger.mergeManifests(List.of(badVerStr), out.toString(), "t", VERSION))
                .isInstanceOf(IllegalArgumentException.class);

        Path badVerNum = tmp.resolve("bad-ver-num.ndjson");
        Files.writeString(badVerNum, "{\"format_version\":1,\"kind\":\"header\"}\n", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> VeridgerNdjsonMerger.mergeManifests(List.of(badVerNum), out.toString(), "t", VERSION))
                .isInstanceOf(IllegalArgumentException.class);

        // Merge manifests filling null optional QA fields/path from second file and combining disabled flags both ways.
        Path m1 = tmp.resolve("m1.ndjson");
        Path m2 = tmp.resolve("m2.ndjson");
        Files.writeString(m1,
                """
                {"format_version":2,"kind":"header"}
                {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"pkg.A.t1()","title":"T1","purpose":"P1","tags":["a"]}
                {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"pkg.A.t2()","title":"T2","purpose":"P2","disabled":true}
                """,
                StandardCharsets.UTF_8);
        Files.writeString(m2,
                """
                {"format_version":2,"kind":"header"}
                {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"pkg.A.t1()","title":"T1","purpose":"P1","preconditions":"Ready","steps":"1. Go","expected_result":"OK","priority":"P2","path":"src/A.java","disabled":true}
                {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"pkg.A.t2()","title":"T2","purpose":"P2","disabled":false}
                """,
                StandardCharsets.UTF_8);
        int mergedCount = VeridgerNdjsonMerger.mergeManifests(List.of(m1, m2), out.toString(), "t", VERSION);
        assertThat(mergedCount).isEqualTo(2);
        String mergedText = Files.readString(out, StandardCharsets.UTF_8);
        assertThat(mergedText)
                .contains("\"preconditions\":\"Ready\"")
                .contains("\"steps\":\"1. Go\"")
                .contains("\"expected_result\":\"OK\"")
                .contains("\"priority\":\"P2\"")
                .contains("\"path\":\"src/A.java\"");
        List<org.veridger.application.tests.ingest.TestRecord.CaseLine> mergedCases = VeridgerTestExecutionListenerTest
                .parseWithVeridger(out).stream()
                .filter(org.veridger.application.tests.ingest.TestRecord.CaseLine.class::isInstance)
                .map(org.veridger.application.tests.ingest.TestRecord.CaseLine.class::cast)
                .toList();
        assertThat(mergedCases).allSatisfy(c -> assertThat(c.disabled())
                .as("disabled flag for %s must remain true in both merge directions", c.testRef().value())
                .isTrue());

        // Merge results with flaky=true and omitted attempts (defaults to 2).
        Path r1 = tmp.resolve("r1.ndjson");
        Files.writeString(r1,
                """
                {"format_version":2,"kind":"header"}
                {"format_version":2,"kind":"result","test_ref":"pkg.A.t1()","outcome":"PASS","flaky":true}
                """,
                StandardCharsets.UTF_8);
        Path outRes = tmp.resolve("merged-res.ndjson");
        assertThat(VeridgerNdjsonMerger.mergeResults(List.of(r1), outRes.toString(), "t", VERSION)).isEqualTo(1);
        assertThat(Files.readString(outRes, StandardCharsets.UTF_8)).contains("\"attempts\":2");

        // Strict JSON parser boundaries: truncated value, short Unicode escape, scientific notation, EOF expect.
        assertThatThrownBy(() -> VeridgerNdjsonMerger.parseJsonObject("{\"a\":   ", 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VeridgerNdjsonMerger.parseJsonObject("{\"a\":\"\\u12\"}", 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VeridgerNdjsonMerger.parseJsonObject("{", 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VeridgerNdjsonMerger.parseJsonObject("{\"a\":123", 1))
                .isInstanceOf(IllegalArgumentException.class);
        Map<String, @Nullable Object> parsedNums = VeridgerNdjsonMerger.parseJsonObject(
                "{\"neg\":-5,\"exp1\":1e2,\"exp2\":1E+2,\"frac\":1.5}", 1);
        assertThat(parsedNums.get("neg")).isEqualTo(-5L);
        assertThat(parsedNums.get("exp1")).isEqualTo(100.0);
        assertThat(parsedNums.get("exp2")).isEqualTo(100.0);
        assertThat(parsedNums.get("frac")).isEqualTo(1.5);
    }

    @Test
    void keyBuilderHandlesCustomTestSourceUnresolvableMethodParentDisabledAndSourceRootBoundaries() throws Exception {
        Path externalFile = tmp.resolve("outside.java");
        Files.writeString(externalFile, "// outside", StandardCharsets.UTF_8);
        Path subRoot = Files.createDirectory(tmp.resolve("project"));

        // Unknown TestSource falls back to uniqueId for keyOf and null for pathOf.
        EngineDescriptor engine = new EngineDescriptor(UniqueId.forEngine("custom"), "Custom Engine");
        SimpleDescriptor disabledParent = new SimpleDescriptor(
                engine.getUniqueId().append("class", "DisabledParentTestCase"),
                "DisabledParentTestCase",
                TestDescriptor.Type.CONTAINER,
                ClassSource.from(DisabledParentTestCase.class));
        SimpleDescriptor customLeaf = new SimpleDescriptor(
                disabledParent.getUniqueId().append("test", "leaf"),
                "leaf",
                TestDescriptor.Type.TEST,
                new CustomTestSource());
        disabledParent.addChild(customLeaf);
        engine.addChild(disabledParent);
        TestPlan plan = TestPlan.from(false, Set.of(engine), EMPTY_CONFIG, NOOP_OUTPUT);

        TestIdentifier leafId = plan.getTestIdentifier(customLeaf.getUniqueId());
        JUnitKeyBuilder builderWithTraversalRoot = new JUnitKeyBuilder(subRoot, List.of("../escape"), TestKindMap.parse(""));
        assertThat(builderWithTraversalRoot.keyOf(leafId)).isEqualTo(customLeaf.getUniqueId().toString());
        assertThat(builderWithTraversalRoot.pathOf(leafId)).isNull();
        // Parent ClassSource carries @Disabled while leaf has CustomTestSource -> walks parent chain.
        assertThat(builderWithTraversalRoot.isDisabledInSource(leafId, plan)).isTrue();
        assertThat(builderWithTraversalRoot.isDisabledInSource(leafId, null)).isFalse();

        // Unresolvable MethodSource returns false for isRetryTemplateMethod.
        assertThat(builderWithTraversalRoot.isRetryTemplateMethod(
                MethodSource.from("no.such.MissingClass", "missingMethod"))).isFalse();

        // Null projectRoot and file outside projectRoot fall back cleanly.
        JUnitKeyBuilder noRootBuilder = new JUnitKeyBuilder(null, null, TestKindMap.parse(""));
        TestIdentifier parentId = plan.getTestIdentifier(disabledParent.getUniqueId());
        assertThat(noRootBuilder.pathOf(parentId)).endsWith("TestAdapterBoundaryTest.java");

        assertThat(JUnitKeyBuilder.simpleParameterList(null)).isEmpty();
        assertThat(JUnitKeyBuilder.simpleParameterList("   ")).isEmpty();
        assertThat(JUnitKeyBuilder.parseSourceRoots(null)).isNotEmpty();
        assertThat(JUnitKeyBuilder.parseSourceRoots("   ")).isNotEmpty();
        assertThat(JUnitKeyBuilder.parseSourceRoots(" , , ")).isNotEmpty();
    }

    @Test
    void listenerAndDiscoveryCoverConfigEdgeCasesNullThrowableNonPositiveClockAndContainerPaths() throws Exception {
        // Config edge cases: null root, blank strings.
        VeridgerTestExecutionListener.Config c1 = new VeridgerTestExecutionListener.Config(
                "   ", tmp.resolve("r.ndjson").toString(), null, "   ", "   ", "   ", null);
        assertThat(c1.manifestOut()).isNull();
        assertThat(c1.projectRoot()).isNotNull();

        // Synthetic TestPlan to cover container skip (non-disabled parent with disabled child, already recorded child,
        // empty container without MethodSource), dynamic container registration, null throwable FAIL, and zero/negative elapsed time.
        EngineDescriptor engine = new EngineDescriptor(UniqueId.forEngine("custom"), "Custom Engine");
        SimpleDescriptor emptyContainer = new SimpleDescriptor(
                engine.getUniqueId().append("suite", "empty"),
                "Empty",
                TestDescriptor.Type.CONTAINER,
                null);
        SimpleDescriptor dynamicContainer = new SimpleDescriptor(
                engine.getUniqueId().append("suite", "dyn"),
                "Dyn",
                TestDescriptor.Type.CONTAINER,
                null);
        SimpleDescriptor mixedClass = new SimpleDescriptor(
                engine.getUniqueId().append("class", "Mixed"),
                "Mixed",
                TestDescriptor.Type.CONTAINER,
                ClassSource.from(MixedDisabledTestCase.class));
        SimpleDescriptor activeLeaf = new SimpleDescriptor(
                mixedClass.getUniqueId().append("method", "active"),
                "activeCase()",
                TestDescriptor.Type.TEST,
                MethodSource.from(MixedDisabledTestCase.class.getName(), "activeCase"));
        SimpleDescriptor disabledLeaf = new SimpleDescriptor(
                mixedClass.getUniqueId().append("method", "disabled"),
                "disabledCase()",
                TestDescriptor.Type.TEST,
                MethodSource.from(MixedDisabledTestCase.class.getName(), "disabledCase"));
        SimpleDescriptor nestedSubContainer = new SimpleDescriptor(
                mixedClass.getUniqueId().append("nested", "sub"),
                "Sub",
                TestDescriptor.Type.CONTAINER,
                null);
        mixedClass.addChild(activeLeaf);
        mixedClass.addChild(disabledLeaf);
        mixedClass.addChild(nestedSubContainer);
        engine.addChild(emptyContainer);
        engine.addChild(mixedClass);
        TestPlan plan = TestPlan.from(false, Set.of(engine), EMPTY_CONFIG, NOOP_OUTPUT);

        Path manifestOnly = tmp.resolve("manifest-only.ndjson");
        Path resultsOut = tmp.resolve("results-edge.ndjson");
        AtomicLong nonIncreasingClock = new AtomicLong(1000L);
        VeridgerTestExecutionListener listener = new VeridgerTestExecutionListener(
                new VeridgerTestExecutionListener.Config(manifestOnly.toString(), resultsOut.toString(),
                        RepoRoot.path(), "junit5", "t", VERSION, List.of(RepoRoot.TEST_SOURCES)),
                () -> nonIncreasingClock.getAndAdd(-5L));

        listener.testPlanExecutionStarted(plan);
        // Dynamic container (not test) is ignored by dynamicTestRegistered.
        listener.dynamicTestRegistered(TestIdentifier.from(dynamicContainer));
        // Execute activeLeaf with zero/negative elapsed delta and null Throwable on FAILED -> FAIL with null message.
        TestIdentifier activeId = plan.getTestIdentifier(activeLeaf.getUniqueId());
        listener.executionStarted(activeId);
        listener.executionFinished(activeId, TestExecutionResult.failed(null));
        // Skip empty container (no descendants, no MethodSource) and mixedClass container (active already recorded, disabled unrecorded).
        listener.executionSkipped(plan.getTestIdentifier(emptyContainer.getUniqueId()), "empty");
        listener.executionSkipped(plan.getTestIdentifier(mixedClass.getUniqueId()), "skipped class");
        listener.testPlanExecutionFinished(plan);
        // Post-finish calls when currentPlan is null do not crash.
        listener.executionSkipped(plan.getTestIdentifier(emptyContainer.getUniqueId()), "after");

        String resultsText = Files.readString(resultsOut, StandardCharsets.UTF_8);
        assertThat(resultsText).contains("\"outcome\":\"FAIL\"").contains("\"duration_ms\":0");

        // A failed container with a nested non-test container: its error outranks the failure that its test has already, and
        // the test that the source disables stays skipped.
        Path failedContainerOut = tmp.resolve("results-failed-container.ndjson");
        VeridgerTestExecutionListener failedContainer = new VeridgerTestExecutionListener(
                new VeridgerTestExecutionListener.Config(null, failedContainerOut.toString(),
                        RepoRoot.path(), "junit5", "t", VERSION, List.of(RepoRoot.TEST_SOURCES)),
                () -> 0L);
        failedContainer.testPlanExecutionStarted(plan);
        failedContainer.executionFinished(activeId, TestExecutionResult.failed(null));
        failedContainer.executionSkipped(plan.getTestIdentifier(disabledLeaf.getUniqueId()), "disabled");
        failedContainer.executionFinished(plan.getTestIdentifier(mixedClass.getUniqueId()),
                TestExecutionResult.failed(new RuntimeException("boom")));
        failedContainer.testPlanExecutionFinished(plan);
        assertThat(Files.readAllLines(failedContainerOut, StandardCharsets.UTF_8))
                .filteredOn(line -> line.contains("activeCase")).singleElement().asString()
                .contains("\"outcome\":\"ERROR\"", "\"message\":\"boom\"");
        assertThat(Files.readAllLines(failedContainerOut, StandardCharsets.UTF_8))
                .filteredOn(line -> line.contains("disabledCase")).singleElement().asString()
                .contains("\"outcome\":\"SKIP\"");

        // Manifest-only output (resultsOut == null) writes only manifest.
        Path onlyManifestFile = tmp.resolve("only-manifest.ndjson");
        VeridgerTestExecutionListener manifestListener = new VeridgerTestExecutionListener(
                new VeridgerTestExecutionListener.Config(onlyManifestFile.toString(), null,
                        RepoRoot.path(), "junit5", "t", VERSION, List.of(RepoRoot.TEST_SOURCES)),
                () -> 0L);
        manifestListener.testPlanExecutionStarted(plan);
        manifestListener.testPlanExecutionFinished(plan);
        assertThat(onlyManifestFile).exists();

        // VeridgerJUnitDiscovery boundary: blank --out rejected; null/blank framework defaults cleanly.
        assertThatThrownBy(() -> VeridgerJUnitDiscovery.run(new String[] { "--out=   " }))
                .isInstanceOf(IllegalArgumentException.class);
        LauncherDiscoveryRequest req = LauncherDiscoveryRequestBuilder.request().configurationParameter(PARALLEL_ENABLED, "false")
                .selectors(DiscoverySelectors.selectClass(MixedDisabledTestCase.class))
                .build();
        List<ManifestFormat.CaseEntry> discoveredNullFw = VeridgerJUnitDiscovery.discover(
                req, RepoRoot.path(), null, Collections.emptyList());
        List<ManifestFormat.CaseEntry> discoveredBlankFw = VeridgerJUnitDiscovery.discover(
                req, RepoRoot.path(), "   ", List.of(RepoRoot.TEST_SOURCES));
        assertThat(discoveredNullFw).hasSize(2).allSatisfy(e -> assertThat(e.framework()).isEqualTo("junit5"));
        assertThat(discoveredBlankFw).hasSize(2).allSatisfy(e -> assertThat(e.framework()).isEqualTo("junit5"));
    }
}
