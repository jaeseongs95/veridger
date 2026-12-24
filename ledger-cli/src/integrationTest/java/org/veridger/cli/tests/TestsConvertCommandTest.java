// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.PatternSyntaxException;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.support.StaticMessageSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.tests.ingest.IngestFormatException;
import org.veridger.application.tests.ingest.IngestProblem;
import org.veridger.cli.CliException;
import org.veridger.cli.CliMessages;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.ExitStatus;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.CliExtension.Outcome;
import org.veridger.cli.support.EnglishMessages;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.application.tests.ingest.XmlCaseMerger;
import org.veridger.cli.support.CliExtension.OpenCli;
import org.veridger.cli.support.SwappedFile;
import org.veridger.testing.DirectoryLinks;

/**
 * {@code tests-convert} on the real wiring of the command line tool: JUnit XML of four reporters in, one file of the Veridger test
 * manifest v3 out, with no server, no database and no project.
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class TestsConvertCommandTest {

    private static final String SECRET = "s3cr3t-content-marker";

    @TempDir
    Path tmp;

    private Outcome run(Cli cli, RecordingOutput output, String... args) {
        return cli.run(tmp.resolve("secrets"), null, output, args);
    }

    /** A further line, or one that is refused: it needs no start of the application of its own. */
    private static Outcome run(OpenCli program, RecordingOutput output, String... args) {
        return program.run(output, args);
    }

    private Path write(String name, String text) throws Exception {
        Path file = tmp.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }

    /** A test case element with the property that carries its numbers, and {@code inner} after it. */
    private static String numbered(String attributes, String numbers, String inner) {
        return "<testcase " + attributes + "><properties><property name=\"veridger.case_id\" value=\"" + numbers
                + "\"/></properties>" + inner + "</testcase>";
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9317")
    @Test
    @DisplayName("TCM-CLI-01 Surefire, Gradle, jest-junit and pytest XML (one of them gzip, found by a quoted glob) become one manifest file with a result line for each number, header first, with no other ledger id and no project")
    void convertsFourReporters(Cli cli) throws Exception {
        write("reports/surefire/TEST-org.example.CartTest.xml", """
                <testsuite name="org.example.CartTest">
                  %s
                  %s
                  <testcase name="hasNoNumber" classname="org.example.CartTest" time="0.1"/>
                </testsuite>
                """.formatted(
                numbered("name=\"addsItem\" classname=\"org.example.CartTest\" time=\"0.012\"",
                        "SHOP-TC-UNIT-0001, SHOP-TC-UNIT-0002", ""),
                numbered("name=\"removesItem\" classname=\"org.example.CartTest\" time=\"0.1\"", "SHOP-TC-UNIT-0003",
                        "<flakyFailure message=\"expected 1 but was 2\"><system-out>" + SECRET + "</system-out></flakyFailure>")));
        write("reports/gradle/TEST-org.example.OrderTest.xml", """
                <testsuite name="org.example.OrderTest">
                  %s
                </testsuite>
                """.formatted(numbered("name=\"places()\" classname=\"org.example.OrderTest\" time=\"0.2\"", "SHOP-TC-INT-0001",
                "<failure message=\"see ACME-I-0001\">trace</failure>")));
        write("reports/jest/junit.xml", """
                <testsuites><testsuite name="Cart">
                  %s
                  %s
                </testsuite></testsuites>
                """.formatted(numbered("classname=\"Cart\" name=\"totals 1\" time=\"0.01\"", "SHOP-TC-E2E-0001", ""),
                numbered("classname=\"Cart\" name=\"totals 2\" time=\"0.02\"", "SHOP-TC-E2E-0001", "<failure message=\"no\"/>")));
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(packed)) {
            gzip.write("""
                    <testsuites><testsuite name="pytest">
                      %s
                    </testsuite></testsuites>
                    """.formatted(numbered("classname=\"tests.test_cart\" name=\"test_skip\"", "SHOP-TC-INT-0002",
                    "<skipped message=\"no db\"/>")).getBytes(StandardCharsets.UTF_8));
        }
        Files.write(tmp.resolve("reports/pytest.xml.gz"), packed.toByteArray());
        Path out = tmp.resolve("results.ndjson");

        RecordingOutput output = new RecordingOutput();
        Outcome outcome = run(cli, output, "tests-convert", tmp.resolve("reports") + "/**/*.xml",
                tmp.resolve("reports/pytest.xml.gz").toString(), "--suite=shop", "--variant=ubuntu", "--out=" + out);

        assertThat(outcome.exitCode()).isZero();
        List<String> lines = Files.readAllLines(out, StandardCharsets.UTF_8);
        assertThat(lines).hasSize(7);
        assertThat(lines.getFirst()).startsWith("{\"format_version\":3,\"kind\":\"header\",\"tool\":\"ledger-cli tests-convert\"")
                .endsWith("\"suite\":\"shop\",\"variant\":\"ubuntu\"}");
        assertThat(lines.subList(1, 7)).containsExactlyInAnyOrder(
                "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"SHOP-TC-INT-0001\",\"outcome\":\"FAIL\",\"duration_ms\":200,\"message\":\"see [id]\"}",
                "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"SHOP-TC-E2E-0001\",\"outcome\":\"FAIL\",\"attempts\":2,\"duration_ms\":30,\"message\":\"no\",\"part_count\":2,\"parts\":["
                        + "{\"name\":\"Cart.totals 2\",\"outcome\":\"FAIL\",\"duration_ms\":20,\"message\":\"no\"},{\"name\":\"Cart.totals 1\",\"outcome\":\"PASS\",\"duration_ms\":10}]}",
                "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"SHOP-TC-UNIT-0001\",\"outcome\":\"PASS\",\"duration_ms\":12}",
                "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"SHOP-TC-UNIT-0002\",\"outcome\":\"PASS\",\"duration_ms\":12}",
                "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"SHOP-TC-UNIT-0003\",\"outcome\":\"PASS\",\"flaky\":true,\"attempts\":2,\"duration_ms\":100,\"message\":\"expected 1 but was 2\"}",
                "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"SHOP-TC-INT-0002\",\"outcome\":\"SKIP\",\"message\":\"no db\"}");
        String written = Files.readString(out);
        assertThat(written).doesNotContain(SECRET, "ACME", "project");
        assertThat(output.info()).contains("\"files\":4", "\"tests\":7", "\"unnumbered\":1", "\"cases\":6", "\"pass\":3",
                "\"fail\":2", "\"skip\":1", "\"flaky\":1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9730")
    @Test
    @DisplayName("TCM-CLI-02 the command writes results only, so --manifest, --framework and --default-kind are unknown; without --out nothing is written, and the first numbers and the count of tests without one are printed")
    void resultsOnlyAndPreview(OpenCli program) throws Exception {
        Path xml = write("junit.xml", """
                <testsuites><testsuite name="Cart">
                  %s
                  <testcase classname="Cart" name="has no number"/>
                </testsuite></testsuites>
                """.formatted(numbered("classname=\"Cart\" name=\"totals\"", "SHOP-TC-UNIT-0001", "")));
        for (String removed : List.of("--manifest", "--framework=jest", "--default-kind=E2E")) {
            Path out = tmp.resolve("removed.ndjson");
            assertThat(run(program, new RecordingOutput(), "tests-convert", xml.toString(), removed, "--out=" + out).exitCode())
                    .as(removed).isEqualTo(ExitStatus.USAGE.code());
            assertThat(out).doesNotExist();
        }

        RecordingOutput preview = new RecordingOutput();
        try (var before = Files.list(tmp)) {
            long files = before.count();
            assertThat(run(program, preview, "tests-convert", xml.toString()).exitCode()).isZero();
            try (var after = Files.list(tmp)) {
                assertThat(after.count()).isEqualTo(files);
            }
        }
        assertThat(preview.info()).contains("\"tests\":2", "\"unnumbered\":1", "\"firstCases\":[\"SHOP-TC-UNIT-0001\"]")
                .doesNotContain("\"out\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9731")
    @Test
    @DisplayName("a report without a number is counted, but there is nothing to write; a wrong number, suite or variant is refused")
    void reportsWithoutUsableNumbers(OpenCli program) throws Exception {
        Path none = write("none.xml", "<testsuite><testcase name=\"t\"/></testsuite>");
        Path wrong = write("wrong.xml", "<testsuite>" + numbered("name=\"t\"", "SHOP-TC-1", "") + "</testsuite>");
        Path out = tmp.resolve("out.ndjson");

        RecordingOutput counted = new RecordingOutput();
        assertThat(run(program, counted, "tests-convert", none.toString()).exitCode()).isZero();
        assertThat(counted.info()).contains("\"tests\":1", "\"unnumbered\":1", "\"cases\":0");
        Outcome nothing = run(program, new RecordingOutput(), "tests-convert", none.toString(), "--out=" + out);
        assertThat(nothing.code()).contains(ErrorCode.TESTS_FILE_INVALID);
        assertThat(nothing.refusal().orElseThrow().arguments().get(1)).contains("veridger.case_id");
        assertThat(run(program, new RecordingOutput(), "tests-convert", wrong.toString()).refusal().orElseThrow().arguments().get(1))
                .contains("test case number");
        for (String option : List.of("--suite=a b", "--variant=.x")) {
            assertThat(run(program, new RecordingOutput(), "tests-convert", none.toString(), option).code()).as(option)
                    .contains(ErrorCode.TESTS_SUITE_INVALID);
        }
        assertThat(out).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9318")
    @Test
    @DisplayName("TCM-CLI-03 a refused file names the problem and the line, never its text, and leaves no output; an existing output and no match are usage errors")
    void refusals(OpenCli program) throws Exception {
        Path xxe = write("xxe.xml", """
                <?xml version="1.0"?>
                <!DOCTYPE testsuite [<!ENTITY x SYSTEM "file:///etc/passwd">]>
                <testsuite><testcase name="%s &x;"/></testsuite>
                """.formatted(SECRET));
        Path out = tmp.resolve("out.ndjson");
        Outcome refused = run(program, new RecordingOutput(), "tests-convert", xxe.toString(), "--out=" + out);
        assertThat(refused.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(refused.failure()).isInstanceOfSatisfying(CliException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.TESTS_FILE_INVALID);
            assertThat(e.getCause()).isInstanceOf(IngestFormatException.class);
            assertThat(e.arguments().get(1)).contains("document type");
            assertThat(String.join(" ", e.arguments())).doesNotContain(SECRET, "passwd");
        });
        assertThat(out).doesNotExist();
        try (var left = Files.list(tmp)) {
            assertThat(left.map(p -> p.getFileName().toString())).noneMatch(name -> name.endsWith(".part"));
        }

        Path manifest = write("m.ndjson", "{\"format_version\":3,\"kind\":\"header\",\"suite\":\"junit5\"}\n");
        assertThat(run(program, new RecordingOutput(), "tests-convert", manifest.toString()).failure())
                .isInstanceOfSatisfying(CliException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_FILE_INVALID));

        Path good = write("good.xml", "<testsuite><testcase name=\"t\"/></testsuite>");
        Path existing = write("existing.ndjson", "keep");
        assertThat(run(program, new RecordingOutput(), "tests-convert", good.toString(), "--out=" + existing).failure())
                .isInstanceOfSatisfying(CliException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_OUT_INVALID));
        assertThat(Files.readString(existing)).isEqualTo("keep");
        assertThat(run(program, new RecordingOutput(), "tests-convert", tmp.resolve("none") + "/*.xml").failure())
                .isInstanceOfSatisfying(CliException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_NO_FILES));
        assertThat(run(program, new RecordingOutput(), "tests-convert").exitCode()).isEqualTo(ExitStatus.USAGE.code());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9319")
    @Test
    @DisplayName("TCM-CLI-04 every problem of a refused test file has a text in the default and the Korean bundle")
    void everyProblemHasAText() throws Exception {
        for (String bundle : List.of("messages.properties", "messages_ko.properties")) {
            Properties texts = new Properties();
            try (var in = new java.io.InputStreamReader(
                    new org.springframework.core.io.ClassPathResource(bundle).getInputStream(), StandardCharsets.UTF_8)) {
                texts.load(in);
            }
            for (IngestProblem problem : IngestProblem.values()) {
                assertThat(texts.getProperty("tests.problem." + problem.name())).as("%s in %s", problem, bundle).isNotBlank();
            }
            assertThat(texts.getProperty("tests.problem.NOT_XML")).isNotBlank();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9320")
    @Test
    @DisplayName("TestsConvertCommand and TestFileSet preserve underlying causes when wrapping I/O, path, and glob errors")
    void preservesExceptionCausesAcrossConvertAndFileSet() {
        StaticMessageSource source = new StaticMessageSource();
        source.addMessage("tests.problem.UNREADABLE", Locale.ENGLISH, "unreadable");
        CliMessages messages = new CliMessages(source);
        Path missingInput = tmp.resolve("does-not-exist.xml");
        assertThatThrownBy(() -> TestsConvertCommand.read(missingInput, new XmlCaseMerger(), messages))
                .isInstanceOfSatisfying(FailureException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.TESTS_FILE_INVALID);
                    assertThat(e.getCause()).isInstanceOf(IOException.class);
                });

        assertThatThrownBy(() -> TestsConvertCommand.target("bad\0out.ndjson"))
                .isInstanceOfSatisfying(UsageException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.TESTS_OUT_INVALID);
                    assertThat(e.getCause()).isInstanceOf(InvalidPathException.class);
                });

        Path missingDirTarget = tmp.resolve("no-such-dir").resolve("out.ndjson");
        assertThatThrownBy(() -> TestsConvertCommand.write(missingDirTarget, "junit", null, List.of()))
                .isInstanceOfSatisfying(FailureException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.TESTS_OUT_FAILED);
                    assertThat(e.getCause()).isInstanceOf(IOException.class);
                });

        assertThatThrownBy(() -> TestFileSet.expand(List.of(tmp.resolve("[unclosed").toString())))
                .isInstanceOfSatisfying(UsageException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.TESTS_NO_FILES);
                    assertThat(e.getCause()).isInstanceOf(PatternSyntaxException.class);
                });

        assertThatThrownBy(() -> TestFileSet.expand(List.of("bad\0file.xml")))
                .isInstanceOfSatisfying(UsageException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.TESTS_NO_FILES);
                    assertThat(e.getCause()).isInstanceOf(InvalidPathException.class);
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7411")
    @Test
    @DisplayName("tests-convert and tests-upload --out reject ancestor links/junctions, reserved device names, drive-relative paths, and UNC/device prefixes")
    void outRejectsUnsafeWindowsAndLinkPaths(OpenCli program) throws Exception {
        Path xml = write("good.xml", "<testsuite><testcase name=\"t\"/></testsuite>");
        for (String unsafe : List.of(
                tmp.resolve("NUL .ndjson").toString(),
                tmp.resolve("CON.ndjson").toString(),
                "C:drel.ndjson",
                "\\\\server\\share\\out.ndjson",
                "\\/server/share/out.ndjson",
                "\\\\?\\C:\\tmp\\out.ndjson")) {
            assertThat(run(program, new RecordingOutput(), "tests-convert", xml.toString(), "--out=" + unsafe).failure())
                    .as("tests-convert --out=%s", unsafe)
                    .isInstanceOfSatisfying(UsageException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_OUT_INVALID));
            assertThat(run(program, new RecordingOutput(), "tests-upload", "plan", xml.toString(), "--out=" + unsafe).failure())
                    .as("tests-upload plan --out=%s", unsafe)
                    .isInstanceOfSatisfying(UsageException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_OUT_INVALID));
        }

        // Ancestor symlink or Windows NTFS junction escape must be refused without creating outside files
        Path outside = Files.createDirectory(tmp.resolve("outside"));
        Path outsideSub = Files.createDirectory(outside.resolve("sub"));
        Path linkDir = tmp.resolve("link-dir");
        DirectoryLinks.createDirectoryLink(linkDir, outside);

        Path escapedConvert = linkDir.resolve("sub").resolve("escaped-convert.ndjson");
        assertThat(run(program, new RecordingOutput(), "tests-convert", xml.toString(), "--out=" + escapedConvert).failure())
                .isInstanceOfSatisfying(UsageException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_OUT_INVALID));
        assertThat(outsideSub.resolve("escaped-convert.ndjson")).doesNotExist();

        Path escapedUpload = linkDir.resolve("sub").resolve("escaped-upload.ndjson");
        assertThat(run(program, new RecordingOutput(), "tests-upload", "plan", xml.toString(), "--out=" + escapedUpload).failure())
                .isInstanceOfSatisfying(UsageException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_OUT_INVALID));
        assertThat(outsideSub.resolve("escaped-upload.ndjson")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9732")
    @Test
    @DisplayName("a named file under a link or junction, a glob that starts under one, and a glob whose walk meets one find nothing outside; device names, streams and drive-relative operands are refused")
    void operandsNeverReachThroughALinkOrJunction(OpenCli program) throws Exception {
        Path outside = Files.createDirectories(tmp.resolve("outside/reports"));
        Files.writeString(outside.resolve("TEST-outside.xml"), "<testsuite><testcase name=\"outside\"/></testsuite>");
        Path inside = Files.createDirectories(tmp.resolve("inside"));
        Files.createDirectories(inside.resolve("sub"));
        Files.writeString(inside.resolve("sub/TEST-inside.xml"), "<testsuite><testcase name=\"inside\"/></testsuite>");
        DirectoryLinks.createDirectoryLink(inside.resolve("linked"), tmp.resolve("outside"));

        for (String operand : List.of(inside.resolve("linked/reports/TEST-outside.xml").toString(),
                inside.resolve("linked/reports") + "/*.xml")) {
            assertThatThrownBy(() -> TestFileSet.expand(List.of(operand))).as(operand)
                    .isInstanceOfSatisfying(UsageException.class, e -> {
                        assertThat(e.code()).isEqualTo(ErrorCode.TESTS_NO_FILES);
                        assertThat(e.getCause()).isInstanceOf(IOException.class);
                    });
        }
        assertThat(TestFileSet.expand(List.of(inside + "/**/*.xml")))
                .containsExactly(inside.resolve("sub/TEST-inside.xml").toAbsolutePath().normalize());

        // built as text: Windows refuses to make a Path of a name with a colon at all ('/' separates on every system)
        for (String refused : List.of(tmp + "/CONIN$", tmp + "/report.xml:stream", tmp + "/COM¹.xml", "C:drive-relative.xml")) {
            assertThatThrownBy(() -> TestFileSet.expand(List.of(refused))).as(refused)
                    .isInstanceOfSatisfying(UsageException.class, e -> assertThat(e.getCause())
                            .isInstanceOf(InvalidPathException.class));
        }
        Outcome outcome = run(program, new RecordingOutput(), "tests-convert", inside.resolve("linked/reports/TEST-outside.xml")
                .toString());
        assertThat(outcome.failure()).isInstanceOfSatisfying(UsageException.class,
                e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_NO_FILES));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9733")
    @Test
    @DisplayName("another file that takes the path of the new output before it gets the name is never the output")
    void aSwappedOutputIsNeverPutIntoPlace() {
        SwappedFile.assertNeverInstalled(tmp,
                folder -> TestsConvertCommand.write(folder.resolve("out.ndjson"), "junit", null, List.of()),
                () -> assertThat(tmp.resolve("out.ndjson")).content().startsWith("{\"").contains("ledger-cli tests-convert"));
    }
}
