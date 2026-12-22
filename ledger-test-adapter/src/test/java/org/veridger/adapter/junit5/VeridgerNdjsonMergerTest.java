// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestOutcome;

class VeridgerNdjsonMergerTest {

    private static final String VERSION = ManifestFormat.DEFAULT_TOOL_VERSION;

    @TempDir
    Path tmp;

    @Test
    @DisplayName("Merger combines multi-fork v2 manifests deduplicating test_refs, merging QA fields/tags, and preserving disabled=true")
    void mergesManifestShards() throws Exception {
        Path shard1 = tmp.resolve("m1.ndjson");
        Path shard2 = tmp.resolve("m2.ndjson");
        Files.writeString(shard1,
                """
                {"format_version":2,"kind":"header","tool":"veridger-gradle-adapter"}
                {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"org.example.A.t1()","title":"t1()","purpose":"t1()","framework":"junit5","tags":["fast"],"disabled":true}
                {"format_version":2,"kind":"case","case_kind":"INT","test_ref":"org.example.A.t2()","title":"t2()","purpose":"t2()"}
                """,
                StandardCharsets.UTF_8);
        Files.writeString(shard2,
                """
                {"format_version":2,"kind":"header","tool":"veridger-gradle-adapter"}
                {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"org.example.A.t1()","title":"t1()","purpose":"t1()","priority":"P1","framework":"junit5","tags":["unit"],"disabled":false}
                {"format_version":2,"kind":"case","case_kind":"INT","test_ref":"org.example.A.t2()","title":"t2()","purpose":"t2()","framework":"junit5","path":"src/test/java/A.java","disabled":true}
                {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"org.example.B.t3()","title":"t3()","purpose":"t3()","framework":"junit5"}
                """,
                StandardCharsets.UTF_8);
        Path out = tmp.resolve("merged-manifest.ndjson");

        int merged = VeridgerNdjsonMerger.run(new String[] {
                "--mode=manifest",
                "--out=" + out,
                "--tool=veridger-gradle-adapter",
                shard1.toString(),
                shard2.toString()
        });

        assertThat(merged).isEqualTo(3);
        List<TestRecord> parsed = VeridgerTestExecutionListenerTest.parseWithVeridger(out);
        Map<String, CaseLine> byRef = parsed.stream()
                .filter(CaseLine.class::isInstance)
                .map(CaseLine.class::cast)
                .collect(Collectors.toMap(c -> c.testRef().value(), Function.identity()));
        assertThat(byRef.get("org.example.A.t1()").tags()).containsExactly("fast", "unit");
        assertThat(byRef.get("org.example.A.t1()").priority()).isEqualTo(TestCasePriority.P1);
        assertThat(byRef.get("org.example.A.t1()").disabled()).as("disabled true->false preserves true").isTrue();
        assertThat(byRef.get("org.example.A.t2()").disabled()).as("disabled false->true preserves true").isTrue();
        assertThat(byRef.get("org.example.A.t2()").caseKind()).isEqualTo("INT");
        assertThat(byRef).containsKey("org.example.B.t3()");
    }

    @Test
    @DisplayName("Merger takes the results of one test_ref in several files as distinct runs: a file that failed it is never folded with one that passed it into a flaky PASS, while a file's own flaky PASS stays flaky")
    void mergesResultShardsAsDistinctRuns() throws Exception {
        Path fork1 = tmp.resolve("r1.ndjson");
        Path fork2 = tmp.resolve("r2.ndjson");
        Files.writeString(fork1,
                """
                {"format_version":2,"kind":"header","tool":"veridger-maven-adapter"}
                {"format_version":2,"kind":"result","test_ref":"org.example.A.split()","outcome":"FAIL","duration_ms":40,"message":"timed out ACME-I-0005"}
                {"format_version":2,"kind":"result","test_ref":"org.example.A.flaky()","outcome":"PASS","flaky":true,"attempts":2,"duration_ms":30,"message":"first try failed"}
                {"format_version":2,"kind":"result","test_ref":"org.example.A.ok()","outcome":"PASS","duration_ms":10}
                """,
                StandardCharsets.UTF_8);
        Files.writeString(fork2,
                """
                {"format_version":2,"kind":"header","tool":"veridger-maven-adapter"}
                {"format_version":2,"kind":"result","test_ref":"org.example.A.split()","outcome":"PASS","duration_ms":15}
                {"format_version":2,"kind":"result","test_ref":"org.example.A.flaky()","outcome":"PASS","duration_ms":15}
                """,
                StandardCharsets.UTF_8);
        Path out = tmp.resolve("merged-results.ndjson");

        int merged = VeridgerNdjsonMerger.run(new String[] {
                "--mode=results",
                "--out=" + out,
                "--tool=veridger-maven-adapter",
                fork1.toString(),
                fork2.toString()
        });

        assertThat(merged).isEqualTo(3);
        List<TestRecord> parsed = VeridgerTestExecutionListenerTest.parseWithVeridger(out);
        Map<String, ResultLine> byRef = parsed.stream()
                .filter(ResultLine.class::isInstance)
                .map(ResultLine.class::cast)
                .collect(Collectors.toMap(r -> Objects.requireNonNull(r.testRef()).value(), Function.identity()));
        assertThat(byRef.get("org.example.A.split()")).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.FAIL);
            assertThat(r.flaky()).isFalse();
            assertThat(r.attempts()).isEqualTo(2);
            assertThat(r.durationMs()).isEqualTo(55L);
            assertThat(r.message()).isEqualTo("timed out [id]");
        });
        assertThat(byRef.get("org.example.A.flaky()")).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.PASS);
            assertThat(r.flaky()).isTrue();
            assertThat(r.attempts()).isEqualTo(3);
            assertThat(r.message()).isEqualTo("first try failed");
        });
        assertThat(byRef.get("org.example.A.ok()").outcome()).isEqualTo(TestOutcome.PASS);

        Path reversed = tmp.resolve("merged-reversed.ndjson");
        VeridgerNdjsonMerger.mergeResults(List.of(fork2, fork1), reversed.toString(), "t", VERSION);
        assertThat(VeridgerTestExecutionListenerTest.parseWithVeridger(reversed).stream()
                .filter(ResultLine.class::isInstance).map(ResultLine.class::cast)
                .filter(r -> Objects.requireNonNull(r.testRef()).value().equals("org.example.A.split()")))
                .as("the order of the files does not change the outcome")
                .singleElement().satisfies(r -> assertThat(r.outcome()).isEqualTo(TestOutcome.FAIL));
    }

    @Test
    @DisplayName("Merger refuses project fields, missing/unknown format_version, duplicate JSON keys, and mismatched record kinds")
    void refusesInvalidInputs() throws Exception {
        Path badProject = tmp.resolve("proj.ndjson");
        Files.writeString(badProject,
                "{\"format_version\":2,\"kind\":\"header\",\"project_id\":\"P\"}\n", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> VeridgerNdjsonMerger.mergeManifests(
                List.of(badProject), tmp.resolve("out1.ndjson").toString(), "t", VERSION))
                .isInstanceOf(IllegalArgumentException.class);

        Path badVersion = tmp.resolve("ver.ndjson");
        Files.writeString(badVersion,
                "{\"format_version\":1,\"kind\":\"header\"}\n", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> VeridgerNdjsonMerger.mergeManifests(
                List.of(badVersion), tmp.resolve("out2.ndjson").toString(), "t", VERSION))
                .isInstanceOf(IllegalArgumentException.class);

        Path dupField = tmp.resolve("dup.ndjson");
        Files.writeString(dupField,
                "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"a\",\"tool\":\"b\"}\n", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> VeridgerNdjsonMerger.mergeManifests(
                List.of(dupField), tmp.resolve("out3.ndjson").toString(), "t", VERSION))
                .isInstanceOf(IllegalArgumentException.class);

        Path wrongKind = tmp.resolve("wrong.ndjson");
        Files.writeString(wrongKind,
                """
                {"format_version":2,"kind":"header"}
                {"format_version":2,"kind":"result","test_ref":"k","outcome":"PASS"}
                """,
                StandardCharsets.UTF_8);
        assertThatThrownBy(() -> VeridgerNdjsonMerger.mergeManifests(
                List.of(wrongKind), tmp.resolve("out4.ndjson").toString(), "t", VERSION))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> VeridgerNdjsonMerger.run(new String[] { "--mode=invalid", "--out=x", badProject.toString() }))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VeridgerNdjsonMerger.run(new String[] { "--mode=manifest" }))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VeridgerNdjsonMerger.run(new String[] { "--mode=manifest", "--out=x" }))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VeridgerNdjsonMerger.run(new String[] { "--bad-flag=1" }))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VeridgerNdjsonMerger.mergeManifests(
                List.of(tmp.resolve("missing.ndjson")), tmp.resolve("o.ndjson").toString(), "t", VERSION))
                .isInstanceOf(java.io.IOException.class);

        List<String> invalidInputs = List.of(
                "",
                "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"k\",\"title\":\"t\",\"purpose\":\"p\"}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"header\"}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"unknown\"}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":123,\"title\":\"t\",\"purpose\":\"p\"}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"k\",\"title\":\"t\",\"purpose\":\"p\",\"framework\":123}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"k\",\"title\":\"t\",\"purpose\":\"p\",\"disabled\":\"yes\"}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"k\",\"title\":\"t\",\"purpose\":\"p\",\"tags\":\"not-array\"}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"k\",\"title\":\"t\",\"purpose\":\"p\",\"tags\":[123]}\n");
        int n = 0;
        for (String content : invalidInputs) {
            Path f = tmp.resolve("bad-m-" + (n++) + ".ndjson");
            Files.writeString(f, content, StandardCharsets.UTF_8);
            assertThatThrownBy(() -> VeridgerNdjsonMerger.mergeManifests(
                    List.of(f), tmp.resolve("om-" + f.getFileName()).toString(), "t", VERSION))
                    .as("manifest refusal for %s", content)
                    .isInstanceOf(IllegalArgumentException.class);
        }

        List<String> invalidResults = List.of(
                "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"k\",\"outcome\":\"PASS\"}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"k\",\"title\":\"t\",\"purpose\":\"p\"}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"k\",\"outcome\":\"BOGUS\"}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"k\",\"outcome\":\"FAIL\",\"flaky\":true}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"k\",\"outcome\":\"PASS\",\"flaky\":true,\"attempts\":1}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"k\",\"outcome\":\"PASS\",\"attempts\":101}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"k\",\"outcome\":\"PASS\",\"duration_ms\":-5}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"k\",\"outcome\":\"PASS\",\"duration_ms\":\"10\"}\n");
        for (String content : invalidResults) {
            Path f = tmp.resolve("bad-r-" + (n++) + ".ndjson");
            Files.writeString(f, content, StandardCharsets.UTF_8);
            assertThatThrownBy(() -> VeridgerNdjsonMerger.mergeResults(
                    List.of(f), tmp.resolve("or-" + f.getFileName()).toString(), "t", VERSION))
                    .as("results refusal for %s", content)
                    .isInstanceOf(IllegalArgumentException.class);
        }

        // Strict RFC 8259 JSON parser parity with server TestNdjsonReader:
        // leading zeros, integer overflow (never coerced to String), malformed numbers, signed/bad escapes, lone surrogates
        List<String> strictJsonRejections = List.of(
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":99999999999999999999999999,\"title\":\"t\",\"purpose\":\"p\"}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":02,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"k\",\"title\":\"t\",\"purpose\":\"p\"}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"\\u+041\",\"title\":\"t\",\"purpose\":\"p\"}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"\\u-041\",\"title\":\"t\",\"purpose\":\"p\"}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"\\u123g\",\"title\":\"t\",\"purpose\":\"p\"}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"\\uD800\",\"title\":\"t\",\"purpose\":\"p\"}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"\\uDC00\",\"title\":\"t\",\"purpose\":\"p\"}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"k\",\"title\":\"t\",\"purpose\":\"p\",\"x\":1.}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"k\",\"title\":\"t\",\"purpose\":\"p\",\"x\":1e+}\n",
                "{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"k\",\"title\":\"t\",\"purpose\":\"p\",\"x\":-01}\n");
        for (String content : strictJsonRejections) {
            Path f = tmp.resolve("bad-rfc-" + (n++) + ".ndjson");
            Files.writeString(f, content, StandardCharsets.UTF_8);
            assertThatThrownBy(() -> VeridgerNdjsonMerger.mergeManifests(
                    List.of(f), tmp.resolve("orfc-" + f.getFileName()).toString(), "t", VERSION))
                    .as("strict RFC 8259 refusal for %s", content)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("line 2");
        }
    }

    @Test
    @DisplayName("Merger counts the tags of a case in several files after equal ones are made one, and refuses more than the limit")
    void countsTheTagsOfSeveralFilesOnce() throws Exception {
        String hundred = IntStream.range(0, ManifestFormat.MAX_TAG_COUNT).mapToObj(i -> "\"t" + i + "\"")
                .collect(Collectors.joining(","));
        Path first = manifestOf("first.ndjson", "\"tags\":[" + hundred + "]");
        Path same = manifestOf("same.ndjson", "\"tags\":[" + hundred + "]");
        Path more = manifestOf("more.ndjson", "\"tags\":[\"one more\"]");
        Path out = tmp.resolve("tags-out.ndjson");

        assertThat(VeridgerNdjsonMerger.mergeManifests(List.of(first, same), out.toString(), "t", VERSION)).isEqualTo(1);
        assertThat(VeridgerTestExecutionListenerTest.parseWithVeridger(out).stream().filter(CaseLine.class::isInstance)
                .map(CaseLine.class::cast)).singleElement()
                .satisfies(c -> assertThat(c.tags()).hasSize(ManifestFormat.MAX_TAG_COUNT));

        assertThatThrownBy(() -> VeridgerNdjsonMerger.mergeManifests(List.of(first, more), out.toString(), "t", VERSION))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("line 2");
    }

    @Test
    @DisplayName("Merger refuses a control or format character in the path, the framework and the QA texts, and names the line")
    void refusesControlCharactersInEveryText() throws Exception {
        for (String field : List.of("path", "framework", "preconditions", "steps", "expected_result")) {
            for (String text : List.of("\\u0007a", "a\\u202Eb", "a\\uFEFF")) {
                Path input = manifestOf("control.ndjson", "\"" + field + "\":\"" + text + "\"");
                assertThatThrownBy(() -> VeridgerNdjsonMerger.mergeManifests(List.of(input),
                        tmp.resolve("control-out.ndjson").toString(), "t", VERSION)).as("%s: %s", field, text)
                        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("line 2");
            }
        }
    }

    @Test
    @DisplayName("Merger keeps an empty list of tags, which clears the tags of the case, apart from a line without tags, which keeps them")
    void keepsAnEmptyListOfTagsApartFromNone() throws Exception {
        Path none = manifestOf("none.ndjson", "\"disabled\":false");
        Path empty = manifestOf("empty.ndjson", "\"tags\":[]");
        Path one = manifestOf("one.ndjson", "\"tags\":[\"smoke\"]");

        assertThat(mergedTags(none, none)).isNull();
        assertThat(mergedTags(none, empty)).isEmpty();
        assertThat(mergedTags(empty, none)).isEmpty();
        assertThat(mergedTags(empty, one)).containsExactly("smoke");
        assertThat(mergedTags(one, none)).containsExactly("smoke");
    }

    private @Nullable List<String> mergedTags(Path first, Path second) throws IOException {
        Path out = tmp.resolve("merged-tags.ndjson");
        VeridgerNdjsonMerger.mergeManifests(List.of(first, second), out.toString(), "t", VERSION);
        return VeridgerTestExecutionListenerTest.parseWithVeridger(out).stream().filter(CaseLine.class::isInstance)
                .map(CaseLine.class::cast).findFirst().orElseThrow().tags();
    }

    /** A manifest of one case with {@code member} besides the required fields. */
    private Path manifestOf(String name, String member) throws IOException {
        return Files.writeString(tmp.resolve(name), """
                {"format_version":2,"kind":"header"}
                {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"k","title":"t","purpose":"p",%s}
                """.formatted(member), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("JSON cursor handles BOM, escapes, empty containers, nested forward-compatible fields, and rejects malformed JSON")
    void jsonCursorEdgeCasesAndBom() throws Exception {
        Path rich = tmp.resolve("rich.ndjson");
        Files.writeString(rich,
                """
                \uFEFF{"format_version":2,"kind":"header","tool":"t","extra":{},"arr":[],"f":false,"n":null,"num":-1.5e+2,"big":99999999999999999999999}

                {"format_version":2,"kind":"result","test_ref":"a","outcome":"FAIL","message":"q\\"\\\\\\/\\b\\f\
                \\r\\t\\u00e9","nested":{"ok":true,"nums":[1,2]}}
                """,
                StandardCharsets.UTF_8);
        Path out = tmp.resolve("rich-out.ndjson");
        VeridgerNdjsonMerger.main(new String[] { "--mode=results", "--out=" + out, "--tool-version=" + VERSION, rich.toString() });
        List<TestRecord> parsed = VeridgerTestExecutionListenerTest.parseWithVeridger(out);
        assertThat(parsed).hasSize(2);

        List<String> malformed = List.of(
                "",
                "{",
                "{} trailing",
                "{\"a\":1 \"b\":2}",
                "{\"a\":\"unterminated}",
                "{\"a\":\"\\x\"}",
                "{\"a\":\"\\u12\"}",
                "{\"a\":\"raw\nctrl\"}",
                "{\"a\":\"\\",
                "{\"a\":tru}",
                "{\"a\":@}",
                "{\"a\":[1 2]}",
                "{\"a\":}",
                "{\"a\":" + "[".repeat(20) + "]".repeat(20) + "}",
                "{\"a\":" + "{\"x\":".repeat(20) + "1" + "}".repeat(20) + "}");
        for (String badJson : malformed) {
            assertThatThrownBy(() -> VeridgerNdjsonMerger.parseJsonObject(badJson, 1L))
                    .as("malformed JSON: %s", badJson)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
