// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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

/** {@code tests-coverage} on the real wiring of the command line tool, with reports of two packages in the folders that make them. */
@VeridgerKind("CLI")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class TestsCoverageCommandTest {

    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";
    private static final String LCOV = "SF:src/index.js\nDA:1,1\nDA:2,0\nend_of_record\n";
    private static final String HEADER = "{\"format_version\":3,\"kind\":\"header\",\"tool\":\"acme\",\"suite\":\"web\"}";
    private static final String RESULT = "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"SHOP-TC-UNIT-0001\",\"outcome\":\"PASS\"}";

    @TempDir
    Path tmp;

    private Path write(String name, String text) throws IOException {
        Path file = tmp.resolve(name);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1697")
    @Test
    @DisplayName("tests-coverage adds up the reports and prints the numbers; with --results it writes the results with the numbers and the commit and without a name of a source; a broken report, results without their --out and a short commit write nothing")
    void theNumbersTravelWithTheResults(OpenCli program) throws Exception {
        for (String name : List.of("one", "two")) {
            write(name + "/src/index.js", "");
            write(name + "/coverage/lcov.info", LCOV);
        }
        Path results = write("results.ndjson", HEADER + "\n" + RESULT + "\n");
        Path out = tmp.resolve("with-coverage.ndjson");
        String reports = tmp + "/*/coverage/lcov.info";

        RecordingOutput printed = new RecordingOutput();
        Outcome done = program.run(printed, "tests-coverage", reports, "--commit=" + COMMIT, "--results=" + results, "--out=" + out);

        assertThat(done.exitCode()).isZero();
        assertThat(printed.info()).contains("\"reports\":2", "\"sources\":2", "\"linesTotal\":4", "\"linesCovered\":2",
                "\"branchesTotal\":0");
        assertThat(Files.readAllLines(out)).containsExactly(HEADER, RESULT, "{\"format_version\":3,\"kind\":\"coverage\",\"commit\":\""
                + COMMIT + "\",\"lines_total\":4,\"lines_covered\":2,\"branches_total\":0,\"branches_covered\":0}");

        Path never = tmp.resolve("never.ndjson");
        Path broken = write("broken.info", "SF:a.js\nDA:one,1\nend_of_record\n");
        Outcome refused = program.run(new RecordingOutput(), "tests-coverage", reports, broken.toString(), "--commit=" + COMMIT,
                "--results=" + results, "--out=" + never);
        assertThat(refused.code()).contains(ClientErrorCode.TESTS_FILE_INVALID);
        assertThat(refused.refusal().orElseThrow().arguments()).startsWith(broken.toString()).endsWith("2");
        Outcome again = program.run(new RecordingOutput(), "tests-coverage", reports, "--commit=" + COMMIT, "--results=" + out,
                "--out=" + never);
        assertThat(again.code()).as("a file that has a coverage").contains(ClientErrorCode.TESTS_FILE_INVALID);
        assertThat(program.run(new RecordingOutput(), "tests-coverage", reports, "--commit=" + COMMIT, "--results=" + results)
                .exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(program.run(new RecordingOutput(), "tests-coverage", reports, "--commit=0123456").exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(never).doesNotExist();
    }
}
