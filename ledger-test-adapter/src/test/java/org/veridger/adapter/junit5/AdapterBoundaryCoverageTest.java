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
                "{\"type\":\"header\",\"format_version\":2,\"kind\":\"results\",\"x\":1e999}");
        int idx = 0;
        for (String badLine : invalidLines) {
            Path badFile = tmp.resolve("bad-" + (idx++) + ".ndjson");
            Files.writeString(badFile, badLine + "\n", StandardCharsets.UTF_8);
            assertThatThrownBy(() -> VeridgerNdjsonMerger.mergeResults(List.of(badFile),
                    tmp.resolve("o" + badFile.getFileName()).toString(), "test", "17.0.0"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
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
}
