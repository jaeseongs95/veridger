// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.support.CliExtension;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;

/** {@code tests-join} on the real wiring of the command line tool, with the part files of two builds in the folders of two tasks. */
@VeridgerKind("CLI")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class TestsJoinCommandTest {

    private static final String OLDER = "20261228T090000000Z-0a0b0c0d";
    private static final String NEWER = "20261229T090000000Z-01020304";
    private static final String HEADER = "{\"format_version\":3,\"kind\":\"header\",\"tool\":\"veridger-gradle-adapter\","
            + "\"suite\":\"java\"}";

    @TempDir
    Path tmp;

    private Path write(String name, String line) throws IOException {
        Path file = tmp.resolve(name);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, HEADER + "\n" + line + "\n", StandardCharsets.UTF_8);
    }

    private static String test(String name, String caseId) {
        return "{\"format_version\":3,\"kind\":\"test\",\"name\":\"" + name + "\",\"case_kind\":\"UNIT\",\"case_ids\":[\""
                + caseId + "\"]}";
    }

    private static String result(String caseId) {
        return "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"" + caseId + "\",\"outcome\":\"PASS\"}";
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1723")
    @Test
    @DisplayName("tests-join joins the newest run of every parts folder into the files asked for, replaces an earlier file and names the older run that it leaves out")
    void theNewestRunIsJoined(OpenCli program) throws Exception {
        write("a/parts/test/" + NEWER + "~jvm-1.manifest.ndjson", test("CartTest.totals()", "SHOP-TC-UNIT-0001"));
        write("a/parts/test/" + NEWER + "~jvm-1.results.ndjson", result("SHOP-TC-UNIT-0001"));
        write("b/parts/" + NEWER + "~jvm-2.manifest.ndjson", test("CartTest.empty()", "SHOP-TC-UNIT-0002"));
        write("b/parts/" + NEWER + "~jvm-2.results.ndjson", result("SHOP-TC-UNIT-0002"));
        write("b/parts/old/" + OLDER + "~jvm-3.results.ndjson", result("SHOP-TC-UNIT-0009"));
        Path manifest = tmp.resolve("manifest.ndjson");
        Path results = Files.writeString(tmp.resolve("results.ndjson"), "earlier\n", StandardCharsets.UTF_8);

        RecordingOutput printed = new RecordingOutput();
        Outcome done = program.run(printed, "tests-join", "--parts=" + tmp.resolve("a/parts"), "--parts=" + tmp.resolve("b/parts"),
                "--manifest-out=" + manifest, "--results-out=" + results);

        assertThat(done.exitCode()).isZero();
        assertThat(printed.info()).contains("\"runId\":\"" + NEWER + "\"", "\"tests\":2", "\"results\":2", "old");
        assertThat(Files.readString(manifest)).contains("CartTest.totals()", "CartTest.empty()");
        assertThat(Files.readString(results)).contains("SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0002")
                .doesNotContain("SHOP-TC-UNIT-0009", "earlier");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1724")
    @Test
    @DisplayName("tests-join without --parts or without an output is a usage error and writes nothing")
    void partsAndAnOutputAreRequired(OpenCli program) throws Exception {
        write("parts/" + NEWER + "~jvm-1.results.ndjson", result("SHOP-TC-UNIT-0001"));
        Path results = tmp.resolve("results.ndjson");

        assertThat(program.run(new RecordingOutput(), "tests-join", "--results-out=" + results).exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(program.run(new RecordingOutput(), "tests-join", "--parts=" + tmp.resolve("parts")).exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(results).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1725")
    @Test
    @DisplayName("tests-join of a folder that holds no part fails with a non-zero exit code and writes nothing")
    void aJoinWithoutAPartFails(OpenCli program) throws Exception {
        Path parts = Files.createDirectory(tmp.resolve("parts"));
        Path results = tmp.resolve("results.ndjson");

        Outcome refused = program.run(new RecordingOutput(), "tests-join", "--parts=" + parts, "--results-out=" + results);

        assertThat(refused.exitCode()).isNotZero();
        assertThat(refused.code()).contains(ClientErrorCode.TESTS_JOIN_FAILED);
        assertThat(results).doesNotExist();
    }
}
