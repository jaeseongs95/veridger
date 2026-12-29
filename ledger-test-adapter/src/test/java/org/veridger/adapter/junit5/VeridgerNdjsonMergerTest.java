// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIOException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.testformat.TestRecord.TestLine;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.testing.DirectoryLinks;

@VeridgerKind("UNIT")
class VeridgerNdjsonMergerTest {

    private static final String TEST = "{\"format_version\":3,\"kind\":\"test\",";
    private static final String RESULT = "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"SHOP-TC-UNIT-0001\",";

    @TempDir
    Path tmp;

    private int merge(String mode, Path... inputs) throws IOException {
        List<String> args = new ArrayList<>(List.of("--mode=" + mode, "--out=" + out()));
        for (Path input : inputs) {
            args.add(input.toString());
        }
        return VeridgerNdjsonMerger.run(args.toArray(String[]::new));
    }

    private Path out() {
        return tmp.resolve("merged.ndjson");
    }

    private Path file(String name, String... lines) throws IOException {
        return ManifestFiles.write(tmp.resolve(name), lines);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7358")
    @Test
    @DisplayName("A test of several files is one: a field one file leaves out comes from another, and it is disabled only when all say so")
    void joinsManifests() throws IOException {
        Path first = file("first.ndjson",
                TEST + "\"name\":\"a\",\"case_kind\":\"UNIT\",\"case_ids\":[\"SHOP-TC-UNIT-0001\"],\"disabled\":true}\n",
                TEST + "\"name\":\"b\",\"case_kind\":\"UNIT\",\"case_ids\":[],\"framework\":\"junit5\",\"path\":\"B.java\","
                        + "\"disabled\":true}\n");
        Path second = file("second.ndjson",
                TEST + "\"name\":\"b\",\"case_kind\":\"UNIT\",\"case_ids\":[],\"path\":\"Other.java\",\"disabled\":true}\n",
                TEST + "\"name\":\"a\",\"case_kind\":\"UNIT\",\"case_ids\":[\"SHOP-TC-UNIT-0001\"],\"framework\":\"junit5\","
                        + "\"path\":\"A.java\"}\n",
                TEST + "\"name\":\"c\",\"case_kind\":\"INT\"}\n");

        assertThat(merge("manifest", first, second)).isEqualTo(3);

        Map<String, TestLine> tests = ManifestFiles.tests(out());
        assertThat(tests.keySet()).containsExactly("a", "b", "c");
        assertThat(tests.get("a")).satisfies(test -> {
            assertThat(test.disabled()).isFalse();
            assertThat(test.framework()).isEqualTo("junit5");
            assertThat(test.path()).isEqualTo("A.java");
        });
        assertThat(tests.get("b").disabled()).isTrue();
        assertThat(tests.get("b").path()).as("the first file wins").isEqualTo("B.java");
        assertThat(ManifestFiles.header(out())).satisfies(header -> {
            assertThat(header.suite()).isEqualTo("backend");
            assertThat(header.tool()).isEqualTo(VeridgerNdjsonMerger.DEFAULT_TOOL_NAME);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7359")
    @Test
    @DisplayName("Files that contradict each other are refused with every problem, and nothing is written")
    void refusesContradictions() throws IOException {
        Path first = file("first.ndjson",
                TEST + "\"name\":\"a\",\"case_kind\":\"UNIT\",\"case_ids\":[\"SHOP-TC-UNIT-0001\"]}\n",
                TEST + "\"name\":\"b\",\"case_kind\":\"UNIT\",\"case_ids\":[]}\n",
                TEST + "\"name\":\"c\",\"case_kind\":\"UNIT\",\"case_ids\":[\"SHOP-TC-UNIT-0003\"]}\n");
        Path second = file("second.ndjson",
                TEST + "\"name\":\"other\",\"case_kind\":\"UNIT\",\"case_ids\":[\"SHOP-TC-UNIT-0001\"]}\n",
                TEST + "\"name\":\"b\",\"case_kind\":\"INT\",\"case_ids\":[]}\n",
                TEST + "\"name\":\"c\",\"case_kind\":\"UNIT\",\"case_ids\":[]}\n",
                TEST + "\"name\":\"d\",\"case_kind\":\"UNIT\",\"case_ids\":[\"SHOP-TC-INT-0004\"]}\n");

        assertThatIllegalStateException().isThrownBy(() -> merge("manifest", first, second))
                .withMessageContainingAll("SHOP-TC-UNIT-0001 is on two tests", "a and other",
                        "b runs in classes of different kinds, UNIT and INT",
                        "two tests with different test case numbers have the name c",
                        "d: the number SHOP-TC-INT-0004 is of the kind INT, but the test is of the kind UNIT");
        assertThat(out()).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7360")
    @Test
    @DisplayName("Each file is a run of its own: the pass of one never makes the failure of another a flaky pass")
    void joinsResults() throws IOException {
        Path failed = file("failed.ndjson", RESULT + "\"outcome\":\"FAIL\",\"duration_ms\":5,\"message\":\"wrong\"}\n");
        Path flaky = file("flaky.ndjson", RESULT + "\"outcome\":\"PASS\",\"flaky\":true,\"message\":\"slow\"}\n",
                RESULT.replace("0001", "0002") + "\"outcome\":\"PASS\",\"flaky\":true,\"message\":\"slow\"}\n");

        assertThat(merge("results", failed, flaky)).isEqualTo(2);

        Map<String, TestCaseResult> results = ManifestFiles.results(out());
        assertThat(results.get("SHOP-TC-UNIT-0001")).satisfies(result -> {
            assertThat(result.outcome()).isEqualTo(TestOutcome.FAIL);
            assertThat(result.flaky()).isFalse();
            assertThat(result.attempts()).isEqualTo(3);
            assertThat(result.durationMs()).isEqualTo(5);
            assertThat(result.message()).isEqualTo("wrong");
            assertThat(result.partCount()).isEqualTo(1);
        });
        assertThat(results.get("SHOP-TC-UNIT-0002")).satisfies(result -> {
            assertThat(result.flaky()).isTrue();
            assertThat(result.attempts()).isEqualTo(2);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7361")
    @Test
    @DisplayName("Files of several environments are joined under a header without one, and every part keeps its own")
    void joinsVariants() throws IOException {
        Path ubuntu = tmp.resolve("ubuntu.ndjson");
        Path windows = tmp.resolve("windows.ndjson");
        Files.writeString(ubuntu, ManifestFormat.formatHeader("t", null, "backend", "ubuntu") + "\n"
                + RESULT + "\"outcome\":\"PASS\",\"part_count\":2,\"parts\":[{\"name\":\"one\",\"outcome\":\"PASS\"},"
                + "{\"name\":\"two\",\"outcome\":\"SKIP\"}]}\n");
        Files.writeString(windows, ManifestFormat.formatHeader("t", null, "backend", "windows") + "\n"
                + RESULT + "\"outcome\":\"FAIL\"}\n" + RESULT.replace("0001", "0002") + "\"outcome\":\"PASS\"}\n");

        merge("results", ubuntu, windows);

        assertThat(ManifestFiles.header(out()).variant()).isNull();
        Map<String, TestCaseResult> results = ManifestFiles.results(out());
        assertThat(results.get("SHOP-TC-UNIT-0001").parts())
                .extracting(part -> part.variant() + " " + part.name() + " " + part.outcome())
                .containsExactlyInAnyOrder("windows null FAIL", "ubuntu one PASS", "ubuntu two SKIP");
        assertThat(results.get("SHOP-TC-UNIT-0002").parts()).singleElement()
                .satisfies(part -> assertThat(part.variant()).isEqualTo("windows"));

        Path again = Files.copy(out(), tmp.resolve("again.ndjson"));
        merge("results", again);
        assertThat(ManifestFiles.results(out())).as("a joined file can be joined again").isEqualTo(results);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7362")
    @Test
    @DisplayName("A joined result lists as many parts as the server reads in one line, and counts all of them")
    void aJoinedResultStaysWithinALine() throws IOException {
        String text = "m".repeat(StrictNdjson.MAX_JSON_STRING);
        String parts = IntStream.range(0, 10).mapToObj(i -> "{\"name\":\"%d\",\"outcome\":\"FAIL\",\"message\":\"%s\"}"
                .formatted(i, text)).collect(Collectors.joining(","));
        List<Path> inputs = new ArrayList<>();
        for (String variant : List.of("ubuntu", "windows")) {
            inputs.add(Files.writeString(tmp.resolve(variant), ManifestFormat.formatHeader("t", null, "backend", variant) + "\n"
                    + RESULT + "\"outcome\":\"FAIL\",\"part_count\":10,\"parts\":[" + parts + "]}\n"));
        }

        assertThat(merge("results", inputs.getFirst())).isEqualTo(1);
        assertThat(merge("results", inputs.toArray(Path[]::new))).isEqualTo(1);
        assertThat(ManifestFiles.results(out()).get("SHOP-TC-UNIT-0001")).satisfies(joined -> {
            assertThat(joined.partCount()).isEqualTo(20);
            assertThat(joined.parts()).hasSizeBetween(11, 19);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7363")
    @Test
    @DisplayName("Files of several suites need the name of the suite of the output")
    void suites() throws IOException {
        Path backend = file("backend.ndjson");
        Path web = tmp.resolve("web.ndjson");
        Files.writeString(web, ManifestFormat.formatHeader(null, null, "web", null) + "\n");

        assertThatIllegalArgumentException().isThrownBy(() -> merge("manifest", backend, web))
                .withMessageContainingAll("backend, web", "--suite=");

        VeridgerNdjsonMerger.main(new String[] { "--mode=manifest", "--out=" + out(), "--suite=all", "--tool=own",
                "--tool-version=1.2", backend.toString(), web.toString() });
        assertThat(ManifestFiles.header(out())).satisfies(header -> {
            assertThat(header.suite()).isEqualTo("all");
            assertThat(header.tool()).isEqualTo("own");
            assertThat(header.toolVersion()).isEqualTo("1.2");
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7364")
    @Test
    @DisplayName("Wrong arguments and inputs that are no files are refused")
    void arguments() throws IOException {
        Path input = file("input.ndjson");
        for (String[] args : new String[][] { { "--mode=manifest", input.toString() }, { "--mode=manifest", "--out= ", "x" },
                { "--mode=manifest", "--out=" + out() }, { "--mode=other", "--out=" + out(), input.toString() },
                { "--mode=manifest", "--out=" + out(), "--unknown=1", input.toString() } }) {
            assertThatIllegalArgumentException().as(String.join(" ", args)).isThrownBy(() -> VeridgerNdjsonMerger.run(args));
        }
        assertThatIOException().isThrownBy(() -> merge("manifest", tmp));
        Path link = tmp.resolve("link");
        DirectoryLinks.createDirectoryLink(link, Files.createDirectory(tmp.resolve("real")));
        assertThatIOException().isThrownBy(() -> merge("manifest", link));
        assertThatIOException().as("the normalized path holds no link")
                .isThrownBy(() -> merge("manifest", Path.of(link + "/../input.ndjson")))
                .withMessageContaining("step back out of a symlink");
        ManifestFiles.write(tmp.resolve("real/input.ndjson"));
        assertThatIOException().as("a file below a link").isThrownBy(() -> merge("manifest", link.resolve("input.ndjson")))
                .withMessageContaining("refusing to traverse symlink");
        assertThatIOException().as("the rules of an output hold for an input").isThrownBy(() -> VeridgerNdjsonMerger.run(
                        new String[] { "--mode=manifest", "--out=" + out(), "//host.invalid/share/input.ndjson" }))
                .withMessageContaining("UNC and device paths");
        assertThat(out()).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7365")
    @Test
    @DisplayName("A file of another format version is refused with the version to install, and a file must start with one header")
    void headers() throws IOException {
        Path old = Files.writeString(tmp.resolve("old.ndjson"), "{\"format_version\":2,\"kind\":\"header\"}\n");
        assertThatIllegalArgumentException().isThrownBy(() -> merge("manifest", old))
                .withMessageContainingAll("format_version at line 1", "18.0.0");

        Path empty = Files.writeString(tmp.resolve("empty.ndjson"), "\n");
        assertThatIllegalArgumentException().isThrownBy(() -> merge("manifest", empty)).withMessageContaining("missing header");
        Path twice = file("twice.ndjson", ManifestFiles.HEADER);
        assertThatIllegalArgumentException().isThrownBy(() -> merge("manifest", twice)).withMessageContaining("duplicate header");
        Path late = Files.writeString(tmp.resolve("late.ndjson"), RESULT + "\"outcome\":\"PASS\"}\n" + ManifestFiles.HEADER);
        assertThatIllegalArgumentException().isThrownBy(() -> merge("results", late)).withMessageContaining("missing header");
        Path results = file("results.ndjson", RESULT + "\"outcome\":\"PASS\"}\n");
        assertThatIllegalArgumentException().isThrownBy(() -> merge("manifest", results))
                .withMessageContaining("result line found in a merge of manifests");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7366")
    @Test
    @DisplayName("Surrogate pairs, escapes and numbers of every form are read as JSON has them")
    void readsJson() {
        String emoji = Character.toString(0x1F600);
        Map<String, @Nullable Object> fields = StrictNdjson.parseJsonObject("{\"text\":\"\\uD83D\\uDE00 " + emoji
                + " \\/ \\b\\f\\r\\t\",\"neg\":-5,\"exp\":1E+2,\"frac\":1.5,\"none\":null,\"list\":[ ],\"yes\":true}", 1);
        assertThat(fields).containsEntry("text", emoji + " " + emoji + " / \b\f\r\t").containsEntry("neg", -5L)
                .containsEntry("exp", 100.0).containsEntry("frac", 1.5).containsEntry("none", null)
                .containsEntry("list", List.of()).containsEntry("yes", true);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7367")
    @ParameterizedTest
    @ValueSource(strings = { "{\"x\":\"\\uD83D\"}", "{\"x\":\"\\uD83D\\u0041\"}", "{\"x\":\"\\uDE00\"}", "{\"x\":\"\\u12\"}",
            "{\"x\":\"\\u12GZ\"}", "{\"x\":\"\\q\"}", "{\"x\":-}", "{\"x\":01}", "{\"x\":1.}", "{\"x\":1e+}", "{\"x\":-",
            "{\"x\":   ", "{", "{\"x\":123", "{\"x\":1} 2", "{\"x\":1,\"x\":2}", "{\"x\":[1 2]}", "{\"x\":1 \"y\":2}",
            "{\"x\":tru}", "{\"x\":?}", "{\"x\":\"a", "{\"x\":\"a\tb\"}", "{\"project_id\":\"P\"}" })
    @DisplayName("A line that is not one strict JSON object is refused with its number")
    void refusesOtherJson(String line) {
        assertThatIllegalArgumentException().isThrownBy(() -> StrictNdjson.parseJsonObject(line, 7))
                .withMessageContaining("line 7");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7368")
    @Test
    @DisplayName("A line longer than the server reads is refused")
    void refusesLongLines() throws IOException {
        Path input = tmp.resolve("long.ndjson");
        Files.writeString(input, "{\"x\":\"" + "a".repeat(StrictNdjson.MAX_LINE_BYTES) + "\"}\n", StandardCharsets.US_ASCII);
        assertThatIllegalArgumentException().isThrownBy(() -> merge("manifest", input)).withMessageContaining("line longer than");
    }
}
