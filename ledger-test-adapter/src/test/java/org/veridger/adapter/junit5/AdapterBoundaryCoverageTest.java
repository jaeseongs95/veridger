// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AdapterBoundaryCoverageTest {

    @TempDir
    Path tmp;

    /** Every producer needs the kind map at the project root; these tests use the temporary folder as the root. */
    @org.junit.jupiter.api.BeforeEach
    void writeKindMap() throws java.io.IOException {
        java.nio.file.Files.writeString(tmp.resolve(TestKindMap.FILE_NAME), "** = UNIT\n",
                java.nio.charset.StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("ResultFold folds sub-buckets across flaky PASS, SKIP, FAIL, ERROR, root failures, and duration saturation")
    void resultFoldSubBucketBoundaries() {
        // Flaky sub-bucket + SKIP sub-bucket -> flaky PASS preserving flaky message and duration sum
        ManifestFormat.ResultFold flakyAndSkip = new ManifestFormat.ResultFold("pkg.C.m(int)");
        flakyAndSkip.addInvocationAttempt("i1", ManifestFormat.Outcome.FAIL, 100L, "first fail");
        flakyAndSkip.addInvocationAttempt("i1", ManifestFormat.Outcome.PASS, 200L, null);
        flakyAndSkip.addInvocationAttempt("i2", ManifestFormat.Outcome.SKIP, 50L, "skipped sub");
        ManifestFormat.ResultEntry flakyEntry = flakyAndSkip.toResult();
        assertThat(flakyEntry.outcome()).isEqualTo(ManifestFormat.Outcome.PASS);
        assertThat(flakyEntry.flaky()).isTrue();
        assertThat(flakyEntry.attempts()).isEqualTo(3);
        assertThat(flakyEntry.durationMs()).isEqualTo(350L);
        assertThat(flakyEntry.message()).isEqualTo("first fail");

        // All SKIP sub-buckets -> SKIP with first skip message
        ManifestFormat.ResultFold allSkip = new ManifestFormat.ResultFold("pkg.C.skip(int)");
        allSkip.addInvocationAttempt("i1", ManifestFormat.Outcome.SKIP, null, "reason 1");
        allSkip.addInvocationAttempt("i2", ManifestFormat.Outcome.SKIP, null, "reason 2");
        ManifestFormat.ResultEntry skipEntry = allSkip.toResult();
        assertThat(skipEntry.outcome()).isEqualTo(ManifestFormat.Outcome.SKIP);
        assertThat(skipEntry.message()).isEqualTo("reason 1");

        // Sub FAIL + root ERROR -> ERROR beats FAIL; duration saturates at Long.MAX_VALUE
        ManifestFormat.ResultFold failAndRootError = new ManifestFormat.ResultFold("pkg.C.err(int)");
        failAndRootError.addInvocationAttempt("i1", ManifestFormat.Outcome.FAIL, Long.MAX_VALUE - 5L, null);
        failAndRootError.addInvocationAttempt("i2", ManifestFormat.Outcome.FAIL, 100L, "second fail");
        failAndRootError.addAttempt(ManifestFormat.Outcome.ERROR, 10L, "root boom");
        ManifestFormat.ResultEntry errEntry = failAndRootError.toResult();
        assertThat(errEntry.outcome()).isEqualTo(ManifestFormat.Outcome.ERROR);
        assertThat(errEntry.flaky()).isFalse();
        assertThat(errEntry.durationMs()).isEqualTo(Long.MAX_VALUE);
        assertThat(errEntry.message()).isEqualTo("root boom");

        // Sub FAIL with null message followed by sub FAIL with message picks message
        ManifestFormat.ResultFold nullThenMsg = new ManifestFormat.ResultFold("pkg.C.fail(int)");
        nullThenMsg.addInvocationAttempt("i1", ManifestFormat.Outcome.FAIL, 10L, null);
        nullThenMsg.addInvocationAttempt("i2", ManifestFormat.Outcome.FAIL, 20L, "real msg");
        ManifestFormat.ResultEntry failEntry = nullThenMsg.toResult();
        assertThat(failEntry.outcome()).isEqualTo(ManifestFormat.Outcome.FAIL);
        assertThat(failEntry.message()).isEqualTo("real msg");
    }

    @Test
    @DisplayName("VeridgerNdjsonMerger JSON parser handles valid surrogate pairs and rejects malformed escapes, surrogates, and numbers")
    void ndjsonMergerJsonParserBoundaries() throws IOException {
        Path good = tmp.resolve("good.ndjson");
        Path out = tmp.resolve("merged.ndjson");
        // Includes valid surrogate escape pair (\uD83D\uDE00), raw surrogate pair, fraction/exp numbers in metadata
        String emoji = "\uD83D\uDE00";
        Files.writeString(good,
                ManifestFormat.formatHeader("junit5", "17.0.0") + "\n"
                        + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"pkg.A.t1\",\"outcome\":\"FAIL\",\"attempts\":1,"
                        + "\"duration_ms\":5,\"message\":\"ok \\uD83D\\uDE00 " + emoji + " \\/ \\b \\f \\r \\t\"}\n",
                StandardCharsets.UTF_8);
        assertThat(VeridgerNdjsonMerger.run(new String[] { "--mode=results", "--out=" + out, good.toString() }))
                .isEqualTo(1);
        assertThat(Files.readString(out, StandardCharsets.UTF_8)).contains(emoji);

        assertThatThrownBy(() -> VeridgerNdjsonMerger.parseJsonObject("{\"x\":\"\uD83D\"}", 1L))
                .isInstanceOf(IllegalArgumentException.class);

        List<String> invalidLines = List.of(
                "{\"type\":\"header\",\"format_version\":2,\"kind\":\"results\",\"x\":\"\\uD83D\"}",
                "{\"type\":\"header\",\"format_version\":2,\"kind\":\"results\",\"x\":\"\\uD83D\\u0041\"}",
                "{\"type\":\"header\",\"format_version\":2,\"kind\":\"results\",\"x\":\"\\uDE00\"}",
                "{\"type\":\"header\",\"format_version\":2,\"kind\":\"results\",\"x\":\"\\u12\"}",
                "{\"type\":\"header\",\"format_version\":2,\"kind\":\"results\",\"x\":\"\\u12GZ\"}",
                "{\"type\":\"header\",\"format_version\":2,\"kind\":\"results\",\"x\":-}",
                "{\"type\":\"header\",\"format_version\":2,\"kind\":\"results\",\"x\":01}",
                "{\"type\":\"header\",\"format_version\":2,\"kind\":\"results\",\"x\":1.}",
                "{\"type\":\"header\",\"format_version\":2,\"kind\":\"results\",\"x\":1e+}",
                "{\"type\":\"header\",\"format_version\":2,\"kind\":\"results\",\"x\":1e999}",
                "{\"type\":\"header\",\"format_version\":2,\"kind\":\"results\",\"x\":-");
        int idx = 0;
        for (String badLine : invalidLines) {
            Path badFile = tmp.resolve("bad-" + (idx++) + ".ndjson");
            Files.writeString(badFile, badLine + "\n", StandardCharsets.UTF_8);
            assertThatThrownBy(() -> VeridgerNdjsonMerger.mergeResults(List.of(badFile),
                    tmp.resolve("o" + badFile.getFileName()).toString(), "test", "17.0.0"))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        // Duplicate manifest entries preserve existing non-null QA prose and fill nulls from later shards
        Path m1 = tmp.resolve("dup-a.ndjson");
        Path m2 = tmp.resolve("dup-b.ndjson");
        Path mOut = tmp.resolve("dup-merged.ndjson");
        String hdr = ManifestFormat.formatHeader("junit5", "17.0.0") + "\n";
        Files.writeString(m1, hdr
                + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"pkg.A.keep\","
                + "\"title\":\"Keep\",\"purpose\":\"P1\",\"preconditions\":\"Pre1\",\"steps\":\"S1\","
                + "\"expected_result\":\"E1\",\"priority\":\"P1\",\"framework\":\"junit5\",\"path\":\"A.java\"}\n"
                + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"pkg.A.fill\","
                + "\"title\":\"Fill\",\"purpose\":\"P2\"}\n", StandardCharsets.UTF_8);
        Files.writeString(m2, hdr
                + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"pkg.A.keep\","
                + "\"title\":\"Keep\",\"purpose\":\"P1\",\"preconditions\":\"Pre2\",\"steps\":\"S2\","
                + "\"expected_result\":\"E2\",\"priority\":\"P2\",\"framework\":\"junit4\",\"path\":\"B.java\"}\n"
                + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"pkg.A.fill\","
                + "\"title\":\"Fill\",\"purpose\":\"P2\",\"preconditions\":\"FillPre\",\"steps\":\"FillS\","
                + "\"expected_result\":\"FillE\",\"priority\":\"P3\",\"framework\":\"junit5\",\"path\":\"F.java\"}\n",
                StandardCharsets.UTF_8);
        assertThat(VeridgerNdjsonMerger.mergeManifests(List.of(m1, m2), mOut.toString(), "junit5", "17.0.0"))
                .isEqualTo(2);
        String mergedText = Files.readString(mOut, StandardCharsets.UTF_8);
        assertThat(mergedText).contains("\"preconditions\":\"Pre1\"", "\"priority\":\"P1\"",
                "\"preconditions\":\"FillPre\"", "\"priority\":\"P3\"");
    }

    @Test
    @DisplayName("VeridgerJUnitDiscovery splits nested tag expressions and reads Surefire tags from pom.xml safely")
    void discoveryTagSplittingAndPomParsing() throws IOException {
        List<String> tags = new ArrayList<>();
        VeridgerJUnitDiscovery.addSplitTags(null, tags);
        VeridgerJUnitDiscovery.addSplitTags("   ", tags);
        VeridgerJUnitDiscovery.addSplitTags("(fast & !slow), ui , (sec | mig)", tags);
        assertThat(tags).containsExactly("(fast & !slow)", "ui", "(sec | mig)");

        Path pom = tmp.resolve("pom.xml");
        Files.writeString(pom, """
                <project>
                  <build>
                    <plugins>
                      <plugin>
                        <artifactId>maven-compiler-plugin</artifactId>
                      </plugin>
                      <plugin>
                        <artifactId>maven-surefire-plugin</artifactId>
                      </plugin>
                      <plugin>
                        <artifactId>maven-surefire-plugin</artifactId>
                        <configuration>
                          <groups>unit, (fast &amp; smoke)</groups>
                          <excludedGroups>slow, ${skip.group}</excludedGroups>
                        </configuration>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """, StandardCharsets.UTF_8);
        List<String> inc = new ArrayList<>();
        List<String> exc = new ArrayList<>();
        VeridgerJUnitDiscovery.applySurefireTagsFromPom(pom, inc, exc);
        assertThat(inc).containsExactly("unit", "(fast & smoke)");
        assertThat(exc).isEmpty();

        // Already populated lists skip POM parsing
        List<String> presetInc = new ArrayList<>(List.of("a"));
        List<String> presetExc = new ArrayList<>(List.of("b"));
        VeridgerJUnitDiscovery.applySurefireTagsFromPom(pom, presetInc, presetExc);
        assertThat(presetInc).containsExactly("a");
        assertThat(presetExc).containsExactly("b");

        // Malformed POM (or DOCTYPE XXE attempt) fails with IOException
        Path badPom = tmp.resolve("bad-pom.xml");
        Files.writeString(badPom, "<!DOCTYPE foo [<!ENTITY x \"y\">]><project/>", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> VeridgerJUnitDiscovery.applySurefireTagsFromPom(badPom, new ArrayList<>(),
                new ArrayList<>())).isInstanceOf(IOException.class);
    }

    static final class ParamTitleSamples {
        @DisplayName("Custom param method display name")
        void withDisplayName(int x) {
            assertThat(x).isPositive();
        }

        void withoutDisplayName(String a, int b) {
            assertThat(a).isNotNull();
            assertThat(b).isNotNegative();
        }
    }

    @Test
    @DisplayName("JUnitKeyBuilder resolves parameterized method titles from @DisplayName or signature fallback and handles unresolvable methods")
    void keyBuilderParameterizedTitleAndUnresolvableMethodBoundaries() {
        JUnitKeyBuilder kb = new JUnitKeyBuilder(tmp, List.of(), TestKindMap.parse(""));

        org.junit.platform.engine.UniqueId uidWithDisp = org.junit.platform.engine.UniqueId.forEngine("junit-jupiter")
                .append("class", ParamTitleSamples.class.getName())
                .append("test-template", "withDisplayName(int)")
                .append("test-template-invocation", "#1");
        org.junit.platform.engine.support.descriptor.AbstractTestDescriptor descWithDisp =
                new org.junit.platform.engine.support.descriptor.AbstractTestDescriptor(
                        uidWithDisp, "[1] x=1",
                        org.junit.platform.engine.support.descriptor.MethodSource.from(
                                ParamTitleSamples.class.getName(), "withDisplayName", "int")) {
                    @Override
                    public Type getType() {
                        return Type.TEST;
                    }
                };
        org.junit.platform.launcher.TestIdentifier idWithDisp = org.junit.platform.launcher.TestIdentifier.from(descWithDisp);
        assertThat(kb.titleOf(idWithDisp)).isEqualTo("Custom param method display name");
        assertThat(kb.invocationBucket(idWithDisp)).isEqualTo("#1");

        org.junit.platform.engine.UniqueId uidNoDisp = org.junit.platform.engine.UniqueId.forEngine("junit-jupiter")
                .append("class", ParamTitleSamples.class.getName())
                .append("test-template", "withoutDisplayName(java.lang.String, int)")
                .append("test-template-invocation", "#2");
        org.junit.platform.engine.support.descriptor.AbstractTestDescriptor descNoDisp =
                new org.junit.platform.engine.support.descriptor.AbstractTestDescriptor(
                        uidNoDisp, "[2] a=hi, b=1",
                        org.junit.platform.engine.support.descriptor.MethodSource.from(
                                ParamTitleSamples.class.getName(), "withoutDisplayName", "java.lang.String, int")) {
                    @Override
                    public Type getType() {
                        return Type.TEST;
                    }
                };
        assertThat(kb.titleOf(org.junit.platform.launcher.TestIdentifier.from(descNoDisp)))
                .isEqualTo("withoutDisplayName(String, int)");

        org.junit.platform.engine.UniqueId uidMissing = org.junit.platform.engine.UniqueId.forEngine("junit-jupiter")
                .append("class", "org.veridger.nonexistent.GhostTest")
                .append("test-template", "ghost(int)")
                .append("test-template-invocation", "#1");
        org.junit.platform.engine.support.descriptor.AbstractTestDescriptor descMissing =
                new org.junit.platform.engine.support.descriptor.AbstractTestDescriptor(
                        uidMissing, "[1] 1",
                        org.junit.platform.engine.support.descriptor.MethodSource.from(
                                "org.veridger.nonexistent.GhostTest", "ghost", "int")) {
                    @Override
                    public Type getType() {
                        return Type.TEST;
                    }
                };
        org.junit.platform.launcher.TestIdentifier idMissing = org.junit.platform.launcher.TestIdentifier.from(descMissing);
        assertThat(kb.titleOf(idMissing)).isEqualTo("ghost(int)");
        assertThat(kb.keyOf(idMissing)).isEqualTo("org.veridger.nonexistent.GhostTest.ghost(int)");
    }

    @Test
    @DisplayName("VeridgerTestExecutionListener handles disabled config, fatal dynamic/skip/finish cap errors, aborted method containers, and blank paths")
    void listenerDisabledFatalAndMethodContainerBoundaries() throws IOException {
        org.junit.platform.engine.support.descriptor.EngineDescriptor engine =
                new org.junit.platform.engine.support.descriptor.EngineDescriptor(
                        org.junit.platform.engine.UniqueId.forEngine("junit-jupiter"), "JUnit Jupiter");
        org.junit.platform.engine.support.descriptor.AbstractTestDescriptor methodContainer =
                new org.junit.platform.engine.support.descriptor.AbstractTestDescriptor(
                        engine.getUniqueId().append("test-template", "m()"), "m()",
                        org.junit.platform.engine.support.descriptor.MethodSource.from(
                                ParamTitleSamples.class.getName(), "withDisplayName", "int")) {
                    @Override
                    public Type getType() {
                        return Type.CONTAINER;
                    }
                };
        engine.addChild(methodContainer);
        org.junit.platform.engine.OutputDirectoryCreator noopOutput =
                new org.junit.platform.engine.OutputDirectoryCreator() {
                    @Override
                    public Path getRootDirectory() {
                        return tmp;
                    }

                    @Override
                    public Path createOutputDirectory(org.junit.platform.engine.TestDescriptor td) {
                        return tmp;
                    }
                };
        org.junit.platform.launcher.TestPlan plan = org.junit.platform.launcher.TestPlan.from(
                true, List.of(engine), new org.junit.platform.engine.ConfigurationParameters() {
                    @Override
                    public java.util.Optional<String> get(String key) {
                        return java.util.Optional.empty();
                    }

                    @Override
                    public java.util.Optional<Boolean> getBoolean(String key) {
                        return java.util.Optional.empty();
                    }

                    @Override
                    public java.util.Set<String> keySet() {
                        return java.util.Set.of();
                    }
                }, noopOutput);

        // 1. Disabled config (both outputs null) stays dormant across lifecycle callbacks
        VeridgerTestExecutionListener.Config disabledCfg = new VeridgerTestExecutionListener.Config(
                null, null, tmp, "junit5", "t", "17.0.0", List.of());
        VeridgerTestExecutionListener disabled = new VeridgerTestExecutionListener(disabledCfg, () -> 1_000_000L);
        disabled.testPlanExecutionStarted(plan);
        org.junit.platform.launcher.TestIdentifier containerId = org.junit.platform.launcher.TestIdentifier.from(methodContainer);
        disabled.dynamicTestRegistered(containerId);
        disabled.executionStarted(containerId);
        disabled.executionSkipped(containerId, "off");
        disabled.executionFinished(containerId, org.junit.platform.engine.TestExecutionResult.successful());
        disabled.testPlanExecutionFinished(plan);
        assertThat(Files.list(tmp).filter(p -> p.getFileName().toString().endsWith(".ndjson"))).isEmpty();

        // 2. Method-sourced container aborted records SKIP; blank manifestOut exercises blank-path cleanup branch
        Path resOnly = tmp.resolve("container-abort-results.ndjson");
        VeridgerTestExecutionListener.Config resOnlyCfg = new VeridgerTestExecutionListener.Config(
                "  ", resOnly.toString(), tmp, "junit5", "t", "17.0.0", List.of());
        VeridgerTestExecutionListener containerListener = new VeridgerTestExecutionListener(resOnlyCfg, () -> 1_000_000L);
        containerListener.testPlanExecutionStarted(plan);
        containerListener.executionFinished(containerId,
                org.junit.platform.engine.TestExecutionResult.aborted(new RuntimeException("assumption failed")));
        containerListener.testPlanExecutionFinished(plan);
        assertThat(Files.readString(resOnly, StandardCharsets.UTF_8)).contains("\"outcome\":\"SKIP\"");

        // 3. maxCases=1 triggers fatal error on dynamicTestRegistered, executionSkipped, and executionFinished
        org.junit.platform.engine.support.descriptor.AbstractTestDescriptor extraTest =
                new org.junit.platform.engine.support.descriptor.AbstractTestDescriptor(
                        engine.getUniqueId().append("method", "withoutDisplayName(java.lang.String, int)"), "t2",
                        org.junit.platform.engine.support.descriptor.MethodSource.from(
                                ParamTitleSamples.class.getName(), "withoutDisplayName", "java.lang.String, int")) {
                    @Override
                    public Type getType() {
                        return Type.TEST;
                    }
                };
        org.junit.platform.launcher.TestIdentifier extraId = org.junit.platform.launcher.TestIdentifier.from(extraTest);
        for (int mode = 0; mode < 3; mode++) {
            Path rOut = tmp.resolve("cap-" + mode + ".ndjson");
            VeridgerTestExecutionListener capped = new VeridgerTestExecutionListener(
                    new VeridgerTestExecutionListener.Config(null, rOut.toString(), tmp, "junit5", "t", "17.0.0", List.of()),
                    () -> 1_000_000L, 1);
            capped.testPlanExecutionStarted(plan);
            int m = mode;
            assertThatThrownBy(() -> {
                if (m == 0) {
                    capped.dynamicTestRegistered(extraId);
                } else if (m == 1) {
                    capped.executionSkipped(extraId, "skip");
                } else {
                    capped.executionFinished(extraId, org.junit.platform.engine.TestExecutionResult.successful());
                }
            }).isInstanceOf(IllegalStateException.class);
        }
        // Write failure against a directory target exercises clearOutputsAttachingSuppressed IOException path
        Path blockingDir = tmp.resolve("blocking-out-dir");
        Files.createDirectories(blockingDir);
        VeridgerTestExecutionListener.Config dirCfg = new VeridgerTestExecutionListener.Config(
                blockingDir.toString(), "", tmp, "junit5", "t", "17.0.0", List.of());
        VeridgerTestExecutionListener dirListener = new VeridgerTestExecutionListener(dirCfg, () -> 1_000_000L, 10);
        dirListener.testPlanExecutionStarted(plan);
        assertThatThrownBy(() -> dirListener.testPlanExecutionFinished(plan))
                .isInstanceOf(java.io.UncheckedIOException.class);
        assertThat(blockingDir).isDirectory();
    }
}
