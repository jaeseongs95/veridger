// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.PatternSyntaxException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.attachment.TestUploadClient;
import org.veridger.client.support.CliExtension;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.NewTarget;
import org.veridger.commandline.UsageException;
import org.veridger.commandline.testing.Calls;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.TransferTestServer;
import org.veridger.commandline.testing.TransferTestServer.Reply;
import org.veridger.domain.value.Sha256;
import org.veridger.testformat.XmlCaseMerger;
import tools.jackson.databind.json.JsonMapper;

@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class TestsCliCommandsBoundaryTest {

    private static final String HEADER =
            "{\"format_version\":3,\"kind\":\"header\",\"tool\":\"runner\",\"suite\":\"backend\"}\n";
    private static final String NO_RESULT = "there is no result of a test case; in JUnit XML the number of a test case stands in "
            + "the property veridger.case_id of its testcase element";
    private static final String VALID_ID = UUID.randomUUID().toString();
    private static final String VALID_SHA = Sha256.ofText("payload").hex();
    private static final String VALID_TICKET = "ticket-body.signature";

    @TempDir
    Path tmp;

    private final JsonMapper json = JsonMapper.builder().build();

    private static CliMessages cliMessages() {
        CliMessages mock = Mockito.mock(CliMessages.class);
        Mockito.when(mock.get(Mockito.anyString())).thenAnswer(inv -> inv.getArgument(0));
        return mock;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9313")
    @Test
    void testStagingFileRejectsMalformedPathsSizesJsonShapesAndFields() throws Exception {
        // InvalidPathException via NUL char (portable across OSes).
        assertThatThrownBy(() -> TestStagingFile.read(Calls.silent(), "bad\0staging.json", json))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ClientErrorCode.TESTS_STAGING_INVALID));

        // Directory and oversized file (> 65536 bytes).
        assertThatThrownBy(() -> TestStagingFile.read(Calls.silent(), tmp.toString(), json))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ClientErrorCode.TESTS_STAGING_INVALID));
        Path huge = Files.write(tmp.resolve("huge.json"), new byte[65_537]);
        assertThatThrownBy(() -> TestStagingFile.read(Calls.silent(), huge.toString(), json))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ClientErrorCode.TESTS_STAGING_INVALID));

        // Broken JSON syntax.
        Path broken = Files.writeString(tmp.resolve("broken.json"), "{not-json", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> TestStagingFile.read(Calls.silent(), broken.toString(), json))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ClientErrorCode.TESTS_STAGING_INVALID));

        // Non-object root JSON (array).
        Path arrayRoot = Files.writeString(tmp.resolve("array.json"), "[1,2]", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> TestStagingFile.read(Calls.silent(), arrayRoot.toString(), json))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ClientErrorCode.TESTS_STAGING_INVALID));

        // BOM-prefixed top-level {"upload": {...}} object parses cleanly.
        String validUploadJson = "{\"ingest_id\":\"" + VALID_ID + "\",\"sha256\":\"" + VALID_SHA
                + "\",\"ticket\":\"" + VALID_TICKET + "\",\"size\":42,\"transfer_url\":\"http://127.0.0.1:8080\"}";
        Path bomTopUpload = Files.writeString(tmp.resolve("bom-upload.json"),
                "\uFEFF{\"upload\":" + validUploadJson + "}", StandardCharsets.UTF_8);
        TestUploadClient.Staging parsedBom = TestStagingFile.read(Calls.silent(), bomTopUpload.toString(), json);
        assertThat(parsedBom.ingestId()).isEqualTo(VALID_ID);
        assertThat(parsedBom.size()).isEqualTo(42L);
        assertThat(parsedBom.transferUrl()).isEqualTo("http://127.0.0.1:8080");

        // Direct flat root object (with non-object upload and non-object data fields ignored).
        Path flatRoot = Files.writeString(tmp.resolve("flat.json"),
                "{\"upload\":\"ignored\",\"data\":\"ignored\",\"ingest_id\":\"" + VALID_ID
                        + "\",\"sha256\":\"" + VALID_SHA + "\",\"ticket\":\"" + VALID_TICKET + "\",\"size\":7}",
                StandardCharsets.UTF_8);
        assertThat(TestStagingFile.read(Calls.silent(), flatRoot.toString(), json).size()).isEqualTo(7L);

        // data is object but data.upload is non-object -> falls back to root (which misses fields -> invalid).
        Path badNestedUpload = Files.writeString(tmp.resolve("bad-nested.json"),
                "{\"data\":{\"upload\":\"nope\"}}", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> TestStagingFile.read(Calls.silent(), badNestedUpload.toString(), json))
                .isInstanceOfSatisfying(UsageException.class, e -> {
                    assertThat(e.code()).isEqualTo(ClientErrorCode.TESTS_STAGING_INVALID);
                    assertThat(e.arguments()).containsExactly(badNestedUpload.toString());
                });

        // Field-level rejections: non-string ingest_id, bad UUID, null/bad sha256, oversized/malformed ticket, bad sizes.
        List<String> invalidPayloads = List.of(
                "{\"ingest_id\":123,\"sha256\":\"" + VALID_SHA + "\",\"ticket\":\"" + VALID_TICKET + "\",\"size\":10}",
                "{\"ingest_id\":\"not-a-uuid\",\"sha256\":\"" + VALID_SHA + "\",\"ticket\":\"" + VALID_TICKET + "\",\"size\":10}",
                "{\"ingest_id\":\"" + VALID_ID + "\",\"ticket\":\"" + VALID_TICKET + "\",\"size\":10}",
                "{\"ingest_id\":\"" + VALID_ID + "\",\"sha256\":\"short\",\"ticket\":\"" + VALID_TICKET + "\",\"size\":10}",
                "{\"ingest_id\":\"" + VALID_ID + "\",\"sha256\":\"" + VALID_SHA + "\",\"ticket\":\"no-dot-here\",\"size\":10}",
                "{\"ingest_id\":\"" + VALID_ID + "\",\"sha256\":\"" + VALID_SHA + "\",\"ticket\":\"" + "a".repeat(2040) + ".bbbbbbbbbb\",\"size\":10}",
                "{\"ingest_id\":\"" + VALID_ID + "\",\"sha256\":\"" + VALID_SHA + "\",\"ticket\":\"" + VALID_TICKET + "\"}",
                "{\"ingest_id\":\"" + VALID_ID + "\",\"sha256\":\"" + VALID_SHA + "\",\"ticket\":\"" + VALID_TICKET + "\",\"size\":\"ten\"}",
                "{\"ingest_id\":\"" + VALID_ID + "\",\"sha256\":\"" + VALID_SHA + "\",\"ticket\":\"" + VALID_TICKET + "\",\"size\":0}");
        int idx = 0;
        for (String body : invalidPayloads) {
            Path p = Files.writeString(tmp.resolve("inv-" + (idx++) + ".json"), body, StandardCharsets.UTF_8);
            assertThatThrownBy(() -> TestStagingFile.read(Calls.silent(), p.toString(), json))
                    .as("payload: %s", body)
                    .isInstanceOfSatisfying(UsageException.class,
                            e -> assertThat(e.code()).isEqualTo(ClientErrorCode.TESTS_STAGING_INVALID));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9314")
    @Test
    void testFileSetHandlesSingleMissingWildcardsInvalidGlobsAndRecursivePatterns() throws Exception {
        Path sub = Files.createDirectories(tmp.resolve("sub/deep"));
        Path f1 = Files.writeString(tmp.resolve("a1.xml"), "<testsuite/>", StandardCharsets.UTF_8);
        Path f2 = Files.writeString(sub.resolve("b2.xml"), "<testsuite/>", StandardCharsets.UTF_8);

        String base = tmp.toString();
        assertThat(TestFileSet.expand(Calls.silent(), List.of(base + "/a?.xml"))).containsExactly(f1);
        assertThat(TestFileSet.expand(Calls.silent(), List.of(base + "/[ab]1.xml"))).containsExactly(f1);
        assertThat(TestFileSet.expand(Calls.silent(), List.of(base + "/{a1,c1}.xml"))).containsExactly(f1);
        assertThat(TestFileSet.expand(Calls.silent(), List.of(base + "/**/*.xml"))).containsExactly(f2);
        assertThat(TestFileSet.expand(Calls.silent(), List.of(base + "/**.xml"))).containsExactly(f1, f2);

        // A missing file, a folder, a broken glob, a text that is no path and a glob without a match: each names the operand.
        for (String operand : List.of(tmp.resolve("missing.xml").toString(), base, base + "/[unclosed", "bad\0path.xml",
                "*.veridger-nonexistent-glob-xyz")) {
            assertThatThrownBy(() -> TestFileSet.expand(Calls.silent(), List.of(operand))).as(operand)
                    .isInstanceOfSatisfying(UsageException.class, e -> {
                        assertThat(e.code()).isEqualTo(ClientErrorCode.TESTS_NO_FILES);
                        assertThat(e.arguments()).containsExactly(operand);
                    });
        }
        assertThatThrownBy(() -> TestFileSet.expand(Calls.silent(), List.of(base + "/[unclosed")))
                .hasCauseInstanceOf(PatternSyntaxException.class);
        assertThatThrownBy(() -> TestFileSet.expand(Calls.silent(), List.of("bad\0path.xml")))
                .hasCauseInstanceOf(InvalidPathException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9729")
    @Test
    @DisplayName("a glob with many wildcards that matches nothing is answered at once")
    void aGlobWithManyWildcardsIsAnsweredAtOnce() throws Exception {
        Files.writeString(tmp.resolve("a".repeat(100) + "c"), "", StandardCharsets.UTF_8);
        String glob = tmp + "/" + "*a".repeat(40) + "b";

        assertThatThrownBy(() -> TestFileSet.expand(Calls.silent(), List.of(glob))).isInstanceOfSatisfying(UsageException.class, e -> {
            assertThat(e.code()).isEqualTo(ClientErrorCode.TESTS_NO_FILES);
            assertThat(e.arguments()).containsExactly(glob);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9315")
    @Test
    void testsConvertCommandRefusesUnreadableInvalidTargetsAndUnwritableOutput() {
        CliMessages messages = cliMessages();
        XmlCaseMerger merger = new XmlCaseMerger();
        assertThatThrownBy(() -> TestsConvertCommand.read(tmp.resolve("missing.xml"), merger, messages))
                .isInstanceOfSatisfying(FailureException.class,
                        e -> {
                            assertThat(e.code()).isEqualTo(ClientErrorCode.TESTS_FILE_INVALID);
                            assertThat(e.arguments()).containsExactly(tmp.resolve("missing.xml").toString(),
                                    "tests.problem.UNREADABLE", "0");
                            assertThat(e.getCause()).isInstanceOf(IOException.class);
                        });

        assertThatThrownBy(() -> NewTarget.checked(Calls.silent(), "bad\0out.ndjson"))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> {
                            assertThat(e.code()).isEqualTo(ErrorCode.TESTS_OUT_INVALID);
                            assertThat(e.getCause()).isInstanceOf(InvalidPathException.class);
                        });
        assertThatThrownBy(() -> NewTarget.checked(Calls.silent(), tmp.toAbsolutePath().getRoot().toString()))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_OUT_INVALID));
        assertThatThrownBy(() -> NewTarget.checked(Calls.silent(), tmp.resolve("no-such-dir/out.ndjson").toString()))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_OUT_INVALID));

        // Write into a non-existent directory raises TESTS_OUT_FAILED.
        assertThatThrownBy(() -> TestsConvertCommand.write(tmp.resolve("no-such-dir/out.ndjson"), "junit", null, List.of()))
                .isInstanceOfSatisfying(FailureException.class,
                        e -> {
                            assertThat(e.code()).isEqualTo(ErrorCode.TESTS_OUT_FAILED);
                            assertThat(e.arguments()).startsWith(tmp.resolve("no-such-dir/out.ndjson").toString());
                            assertThat(e.getCause()).isInstanceOf(IOException.class);
                        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9316")
    @Test
    void testsUploadSyncAndStatusRejectInvalidOperandsOptionsAndManifestContent(OpenCli program) throws Exception {
        Path xml = Files.writeString(tmp.resolve("TEST-one.xml"),
                "<testsuite name=\"acme.OneTest\"><testcase classname=\"acme.OneTest\" name=\"adds\"><properties>"
                        + "<property name=\"veridger.case_id\" value=\"ACME-TC-UNIT-0001\"/></properties></testcase></testsuite>",
                StandardCharsets.UTF_8);
        Path emptyXml = Files.writeString(tmp.resolve("TEST-empty.xml"),
                "<testsuite name=\"acme.Empty\"/>", StandardCharsets.UTF_8);
        Path manifestWithResult = Files.writeString(tmp.resolve("res-as-manifest.ndjson"),
                HEADER + "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"ACME-TC-UNIT-0001\",\"outcome\":\"PASS\"}\n",
                StandardCharsets.UTF_8);
        Path emptyManifest = Files.writeString(tmp.resolve("empty-manifest.ndjson"), HEADER, StandardCharsets.UTF_8);

        // tests-upload non-CI operand errors: missing mode, send with 0 files, send with 2 files.
        assertThat(program.run(new RecordingOutput(), "tests-upload").code())
                .contains(ErrorCode.MISSING_ARGUMENT);
        assertThat(program.run(new RecordingOutput(), "tests-upload", "send", "--staging=x").code())
                .contains(ErrorCode.MISSING_ARGUMENT);
        assertThat(program.run(new RecordingOutput(), "tests-upload", "send",
                xml.toString(), emptyXml.toString(), "--staging=x").code())
                .contains(ErrorCode.TOO_MANY_ARGUMENTS);

        // tests-upload plan with single XML + --out merges to --out; empty XML merge fails with NO_RESULTS.
        Path mergedSingle = tmp.resolve("merged-single.ndjson");
        assertThat(program.run(new RecordingOutput(), "tests-upload", "plan",
                xml.toString(), "--out=" + mergedSingle).exitCode()).isZero();
        assertThat(mergedSingle).exists();
        Outcome emptyMerge = program.run(new RecordingOutput(), "tests-upload", "plan",
                emptyXml.toString(), "--out=" + tmp.resolve("empty-out.ndjson"));
        assertThat(emptyMerge.code()).contains(ClientErrorCode.TESTS_FILE_INVALID);
        assertThat(emptyMerge.refusal().orElseThrow().arguments())
                .containsExactly(emptyXml.toString(), NO_RESULT, "0");
        assertThat(tmp.resolve("empty-out.ndjson")).doesNotExist();

        // tests-upload --ci validation errors: --sync + (--run-key | --environment | --out),
        // --sync with XML (WRONG_FORMAT), --sync with result line (NOT_MANIFEST), --sync with empty header (NO_CASES),
        // --sync with missing file (UNREADABLE), and --ci single file with --out.
        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.json(401, "{\"code\":\"DENIED\"}"))) {
            String url = "--url=" + server.url();
            String oidc = "--oidc-token-file=" + Files.writeString(tmp.resolve("oidc.jwt"), "jwt.part.sig");
            for (String conflictingOpt : List.of("--run-key=rk", "--environment=ci", "--out=" + tmp.resolve("o.ndjson"))) {
                Outcome badSync = program.run(new RecordingOutput(), "tests-upload", "--ci", "--sync", xml.toString(),
                        "--project=demo", conflictingOpt, url, "--oidc", oidc, "--operation-key=sync-run-1");
                assertThat(badSync.exitCode()).isEqualTo(ExitStatus.USAGE.code());
                assertThat(badSync.code()).contains(ErrorCode.INVALID_OPTION_VALUE);
            }
            Map<Path, List<String>> expectedProblems = Map.of(
                    xml, List.of("the file is not written in the format that was declared for it", "1"),
                    manifestWithResult, List.of("a line of a manifest is a result, not a test", "2"),
                    emptyManifest, List.of("there is no test", "0"),
                    tmp.resolve("does-not-exist.ndjson"), List.of("the file cannot be read", "0"));
            for (Map.Entry<Path, List<String>> entry : expectedProblems.entrySet()) {
                Outcome bad = program.run(new RecordingOutput(), "tests-upload", "--ci", "--sync", entry.getKey().toString(),
                        "--project=demo", url, "--oidc", oidc, "--operation-key=sync-run-2");
                assertThat(bad.code()).contains(ClientErrorCode.TESTS_FILE_INVALID);
                assertThat(bad.refusal().orElseThrow().arguments()).containsExactly(entry.getKey().toString(),
                        entry.getValue().getFirst(), entry.getValue().getLast());
            }

            // --ci with single XML and explicit --out merges to --out before upload attempt (401 -> ATTACHMENTS_TRANSFER_FAILED).
            Path ciOut = tmp.resolve("ci-out.ndjson");
            Outcome ciWithOut = program.run(new RecordingOutput(), "tests-upload", "--ci", xml.toString(), "--project=demo",
                    "--out=" + ciOut, url, "--oidc", oidc, "--operation-key=ci-run-1");
            assertThat(ciOut).exists();
            assertThat(ciWithOut.code()).contains(ClientErrorCode.ATTACHMENTS_TRANSFER_REFUSED);
        }

        // tests-sync operand/option/unreadable boundaries.
        assertThat(program.run(new RecordingOutput(), "tests-sync").code())
                .contains(ErrorCode.MISSING_ARGUMENT);
        assertThat(program.run(new RecordingOutput(), "tests-sync", "plan").code())
                .contains(ErrorCode.MISSING_ARGUMENT);
        assertThat(program.run(new RecordingOutput(), "tests-sync", "plan",
                xml.toString(), emptyXml.toString()).code())
                .contains(ErrorCode.TOO_MANY_ARGUMENTS);
        assertThat(program.run(new RecordingOutput(), "tests-sync", "plan",
                xml.toString(), "--url=http://127.0.0.1:8080").code())
                .contains(ErrorCode.INVALID_OPTION_VALUE);
        Outcome missingManifest = program.run(new RecordingOutput(), "tests-sync", "plan",
                tmp.resolve("missing.ndjson").toString());
        assertThat(missingManifest.code()).contains(ClientErrorCode.TESTS_FILE_INVALID);
        assertThat(missingManifest.refusal().orElseThrow().arguments())
                .containsExactly(tmp.resolve("missing.ndjson").toString(), "the file cannot be read", "0");

        // tests-status rejects extra positional operands.
        assertThat(program.run(new RecordingOutput(), "tests-status", "unexpected").code())
                .contains(ErrorCode.TOO_MANY_ARGUMENTS);
    }
}
