// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.ProductVersion;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.attachment.CiUploadClient;
import org.veridger.client.support.CliExtension;
import org.veridger.client.support.CliExtension.Cli;
import org.veridger.commandline.CliException;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.TransferTestServer;
import org.veridger.commandline.testing.TransferTestServer.Reply;
import org.veridger.commandline.testing.TransferTestServer.Request;
import org.veridger.testformat.TestNdjsonReader;
import org.veridger.testformat.TestRecord;
import org.veridger.testformat.TestRecord.Header;
import org.veridger.testformat.TestRecord.TestLine;
import org.veridger.testing.DirectoryLinks;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code tests-scan} on the real wiring of the command line tool: the tests of Java, JS/TS and Python sources in one manifest, the
 * list of tests without a number, what is refused, the safety of the paths, and the direct sync of a CI run.
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class TestsScanCommandTest {

    private static final String JAVA = """
            package org.example;

            import org.junit.jupiter.api.*;
            import org.veridger.adapter.junit5.*;

            // @Test void commentedOut() {}
            @VeridgerKind("UNIT")
            class OrderTest {
                @Test
                @DisplayName("Creates an order")
                void creates() {
                    String fake = "@Test void inText() {}";
                }

                @Test
                @VeridgerCase({"SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0002"})
                @Disabled("later")
                void cancels(java.util.List<String> reasons) { }
            }
            """;
    private static final String TYPESCRIPT = """
            import { describe, it } from 'vitest';
            import { veridgerCase, veridgerKind } from './veridger-sdk.js';

            veridgerKind('INT');
            describe('Cart', () => {
              it('adds an item', veridgerCase('SHOP-TC-INT-0001', () => {}));
              it.skip('removes an item', () => {});
            });
            """;
    private static final String PYTHON = """
            from veridger_sdk import veridger_case, veridger_kind

            @veridger_kind("E2E")
            class TestCheckout:
                @veridger_case("SHOP-TC-E2E-0001")
                def test_pays(self):
                    pass
            """;

    @TempDir
    Path tmp;

    private final JsonMapper mapper = JsonMapper.builder().build();

    private Outcome run(Cli cli, RecordingOutput output, String... args) {
        List<String> all = new ArrayList<>(List.of("tests-scan"));
        all.addAll(List.of(args));
        return cli.run(tmp.resolve("secrets"), output, all.toArray(String[]::new));
    }

    /** A further line, or one that is refused: it needs no start of the application of its own. */
    private static Outcome run(OpenCli program, RecordingOutput output, String... args) {
        List<String> all = new ArrayList<>(List.of("tests-scan"));
        all.addAll(List.of(args));
        return program.run(output, all.toArray(String[]::new));
    }

    private Path write(String relativePath, CharSequence content) throws IOException {
        Path file = tmp.resolve(relativePath);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    /** A folder with the sources of three languages, and files that a walk leaves out. */
    private Path sources() throws IOException {
        write("repo/src/test/java/org/example/OrderTest.java", JAVA);
        write("repo/web/cart.test.ts", TYPESCRIPT);
        write("repo/tests/test_checkout.py", PYTHON);
        write("repo/node_modules/pkg/dep.test.js", "test('of a dependency', () => {});");
        write("repo/web/helper.ts", "test('in no test file', () => {});");
        return tmp.resolve("repo");
    }

    private static List<TestRecord> records(byte[] manifest) throws IOException {
        List<TestRecord> records = new ArrayList<>();
        TestNdjsonReader.read(new ByteArrayInputStream(manifest), records::add);
        return records;
    }

    private static List<TestLine> tests(Path manifest) throws IOException {
        return records(Files.readAllBytes(manifest)).stream().filter(TestLine.class::isInstance).map(TestLine.class::cast).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9922")
    @Test
    @DisplayName("TSCAN-01 the tests of Java, TypeScript and Python stand in one manifest v3 with their kinds, numbers, frameworks, "
            + "paths and disabled state")
    void oneManifestOfThreeLanguages(Cli cli) throws Exception {
        Path repo = sources();
        Path out = tmp.resolve("manifest.ndjson");
        RecordingOutput output = new RecordingOutput();

        assertThat(run(cli, output, repo.toString(), "--root=" + repo, "--suite=shop", "--out=" + out).exitCode()).isZero();

        assertThat(records(Files.readAllBytes(out)).getFirst())
                .isEqualTo(new Header("ledger-cli tests-scan", ProductVersion.current().text(), "shop", null, 1));
        String java = "src/test/java/org/example/OrderTest.java";
        assertThat(tests(out)).containsExactly(
                new TestLine("org.example.OrderTest.creates()", "UNIT", List.of(), "junit5", java, false, 2),
                new TestLine("org.example.OrderTest.cancels(List)", "UNIT", List.of("SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0002"),
                        "junit5", java, true, 3),
                new TestLine("web/cart.test.ts > Cart > adds an item", "INT", List.of("SHOP-TC-INT-0001"), "vitest",
                        "web/cart.test.ts", false, 4),
                new TestLine("web/cart.test.ts > Cart > removes an item", "INT", List.of(), "vitest", "web/cart.test.ts", true, 5),
                new TestLine("tests.test_checkout.TestCheckout.test_pays", "E2E", List.of("SHOP-TC-E2E-0001"), "pytest",
                        "tests/test_checkout.py", false, 6));
        JsonNode summary = mapper.readTree(output.info());
        assertThat(summary.path("files").asInt()).isEqualTo(3);
        assertThat(summary.path("tests").asInt()).isEqualTo(5);
        assertThat(summary.path("cases").asInt()).isEqualTo(4);
        assertThat(summary.path("unnumbered").asInt()).isEqualTo(2);
        assertThat(summary.path("disabled").asInt()).isEqualTo(2);
        assertThat(summary.path("byLanguage").toString()).isEqualTo("{\"java\":2,\"js\":2,\"python\":1}");
        assertThat(summary.path("suite").asString()).isEqualTo("shop");
        assertThat(summary.path("out").asString()).isEqualTo(out.toString());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9923")
    @Test
    @DisplayName("TSCAN-02 --unnumbered lists every test without a number with its display name, kind and path, and writes nothing")
    void unnumberedTests(OpenCli program) throws Exception {
        Path repo = sources();
        RecordingOutput output = new RecordingOutput();

        assertThat(run(program, output, repo.toString(), "--root=" + repo, "--unnumbered").exitCode()).isZero();

        assertThat(output.info()).isEqualTo("{\"files\":3,\"skippedLargeFiles\":0,\"tests\":5,\"unnumbered\":["
                + "{\"name\":\"org.example.OrderTest.creates()\",\"displayName\":\"Creates an order\",\"kind\":\"UNIT\","
                + "\"path\":\"src/test/java/org/example/OrderTest.java\"},"
                + "{\"name\":\"web/cart.test.ts > Cart > removes an item\",\"kind\":\"INT\",\"path\":\"web/cart.test.ts\"}]}");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9924")
    @Test
    @DisplayName("TSCAN-03 the suite is the framework when there is one; several need --suite to write, but not to look")
    void theSuite(OpenCli program) throws Exception {
        Path repo = sources();
        Path out = tmp.resolve("manifest.ndjson");

        Outcome several = run(program, new RecordingOutput(), repo.toString(), "--root=" + repo, "--out=" + out);
        assertThat(several.code()).contains(ClientErrorCode.TESTS_SUITE_REQUIRED);
        assertThat(several.refusal().orElseThrow().arguments()).containsExactly("junit5, pytest, vitest");
        assertThat(out).doesNotExist();
        RecordingOutput preview = new RecordingOutput();
        assertThat(run(program, preview, repo.toString(), "--root=" + repo).exitCode()).isZero();
        assertThat(mapper.readTree(preview.info()).has("suite")).isFalse();
        assertThat(run(program, new RecordingOutput(), repo.toString(), "--root=" + repo, "--suite=a/b").code())
                .contains(ClientErrorCode.TESTS_SUITE_INVALID);

        assertThat(run(program, new RecordingOutput(), repo.toString(), "--root=" + repo, "--lang=java", "--out=" + out).exitCode())
                .isZero();
        assertThat(records(Files.readAllBytes(out)).getFirst()).isInstanceOfSatisfying(Header.class,
                header -> assertThat(header.suite()).isEqualTo("junit5"));
        Path named = tmp.resolve("named.ndjson");
        assertThat(run(program, new RecordingOutput(), repo.toString(), "--root=" + repo, "--framework=spock", "--out=" + named)
                .exitCode()).isZero();
        assertThat(records(Files.readAllBytes(named)).getFirst()).isInstanceOfSatisfying(Header.class,
                header -> assertThat(header.suite()).isEqualTo("spock"));
        assertThat(tests(named)).extracting(TestLine::framework).containsOnly("spock");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9925")
    @Test
    @DisplayName("TSCAN-04 the problems of all languages are told at once, and nothing is written")
    void everyProblemAtOnce(OpenCli program) throws Exception {
        write("bad/ATest.java", "class ATest { @Test void a() {} }");
        write("bad/BTest.java", "@VeridgerKind(\"UNIT\") class BTest { @Test @VeridgerCase(\"SHOP-TC-INT-0001\") void b() {} }");
        write("bad/c.test.js", "test('c', () => {});");
        write("bad/test_d.py", "def test_d():\n    pass\n");
        Path out = tmp.resolve("manifest.ndjson");

        Outcome refused = run(program, new RecordingOutput(), tmp.resolve("bad").toString(), "--root=" + tmp.resolve("bad"),
                "--suite=shop", "--out=" + out);

        assertThat(refused.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(refused.code()).contains(ClientErrorCode.TESTS_DECLARATIONS_REFUSED);
        assertThat(refused.refusal().orElseThrow().arguments().getFirst())
                .contains("ATest: the kind", "BTest.b(): the number SHOP-TC-INT-0001", "c.test.js", "test_d");
        assertThat(out).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9926")
    @Test
    @DisplayName("TSCAN-05 a number on a Java test and on a JS test is on two tests")
    void oneNumberInTwoLanguages(OpenCli program) throws Exception {
        write("two/ATest.java", "@VeridgerKind(\"UNIT\") class ATest { @Test @VeridgerCase(\"SHOP-TC-UNIT-0001\") void a() {} }");
        write("two/b.test.js", "veridgerKind('UNIT');\ntest('b', veridgerCase('SHOP-TC-UNIT-0001', () => {}));\n");

        Outcome refused = run(program, new RecordingOutput(), tmp.resolve("two").toString(), "--root=" + tmp.resolve("two"));

        assertThat(refused.code()).contains(ClientErrorCode.TESTS_DECLARATIONS_REFUSED);
        assertThat(refused.refusal().orElseThrow().arguments().getFirst())
                .contains("SHOP-TC-UNIT-0001", "ATest.a()", "b.test.js > b");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9927")
    @Test
    @DisplayName("TSCAN-06 a source that is no UTF-8, too deep a folder and no test at all are refused; a file over 2 MiB is counted "
            + "and left out; a file outside the root has its name alone")
    void filesThatCannotBeRead(OpenCli program) throws Exception {
        Path latin = write("latin/LatinTest.java", "");
        Files.write(latin, new byte[] {'c', 'l', 'a', 's', 's', ' ', 'X', (byte) 0xC3, (byte) 0x28, ' ', '{', '}'});
        assertThat(run(program, new RecordingOutput(), latin.toString()).failure()).isInstanceOfSatisfying(CliException.class, e -> {
            assertThat(e.code()).isEqualTo(ClientErrorCode.TESTS_FILE_INVALID);
            assertThat(e.arguments().get(1)).isEqualTo("the bytes are not valid UTF-8");
            assertThat(e.getCause()).isInstanceOf(CharacterCodingException.class);
        });
        Path broken = write("latin/test_broken.py", "");
        Files.write(broken, new byte[] {(byte) 0xFF, (byte) 0xFE, (byte) 0x80});
        assertThat(run(program, new RecordingOutput(), broken.toString()).code()).contains(ClientErrorCode.TESTS_DECLARATIONS_REFUSED);

        write("deep/" + "d/".repeat(SourceFiles.MAX_WALK_DEPTH + 1) + "DeepTest.java", JAVA);
        assertThat(run(program, new RecordingOutput(), tmp.resolve("deep").toString()).code()).contains(ClientErrorCode.TESTS_FILE_INVALID);

        Path helper = write("none/Helper.java", "class Helper {}");
        Outcome none = run(program, new RecordingOutput(), helper.toString(), "--out=" + tmp.resolve("none.ndjson"));
        assertThat(none.code()).contains(ClientErrorCode.TESTS_FILE_INVALID);
        assertThat(none.refusal().orElseThrow().arguments().get(1)).isEqualTo("there is no test");
        assertThat(tmp.resolve("none.ndjson")).doesNotExist();

        write("large/HugeTest.java", "// " + "x".repeat(SourceFiles.MAX_FILE_BYTES) + "\n" + JAVA);
        write("large/OrderTest.java", JAVA);
        Path out = tmp.resolve("large.ndjson");
        RecordingOutput output = new RecordingOutput();
        assertThat(run(program, output, tmp.resolve("large").toString(), "--root=" + tmp.resolve("none"), "--out=" + out).exitCode())
                .isZero();
        assertThat(mapper.readTree(output.info()).path("skippedLargeFiles").asInt()).isEqualTo(1);
        assertThat(tests(out)).hasSize(2).extracting(TestLine::path).containsOnly("OrderTest.java");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9928")
    @Test
    @DisplayName("TSCAN-07 unknown options, unsafe paths and outputs that exist are usage errors")
    void usageErrors(OpenCli program) throws Exception {
        String repo = sources().toString();
        Path existing = write("existing.ndjson", "keep");

        for (String operand : List.of("\\\\evil\\share\\a.java", "/\\evil\\share\\a.java", "//evil/share/a.java", "bad\0path.py", "x",
                "1:notdrive.py", "C:rel.py", "C:", tmp.resolve("missing").toString())) {
            assertThat(run(program, new RecordingOutput(), operand).code()).as(operand).contains(ClientErrorCode.TESTS_NO_FILES);
        }
        for (String out : List.of(existing.toString(), tmp.resolve("CON.ndjson").toString(), tmp.resolve("NUL .ndjson").toString(),
                tmp.resolve("LPT1.").toString(), "C:drive-relative.ndjson", tmp.getRoot().toString(),
                tmp.resolve("missing/out.ndjson").toString())) {
            Outcome refused = run(program, new RecordingOutput(), repo, "--out=" + out);
            assertThat(refused.code()).as(out).contains(ErrorCode.TESTS_OUT_INVALID);
            assertThat(refused.exitCode()).as(out).isEqualTo(ExitStatus.USAGE.code());
        }
        assertThat(existing).hasContent("keep");
        assertThat(run(program, new RecordingOutput(), repo, "--framework=bad space").code())
                .contains(ClientErrorCode.TESTS_FRAMEWORK_INVALID);
        for (String option : List.of("--lang=rust", "--exclude=[unclosed", "--default-kind=UNIT", "--project=P1",
                "--root=" + existing, "--root=" + tmp.resolve("missing"))) {
            assertThat(run(program, new RecordingOutput(), repo, option).exitCode()).as(option).isEqualTo(ExitStatus.USAGE.code());
        }
        assertThat(run(program, new RecordingOutput(), repo, "--ci", "--project=P1", "--operation-key=k", "--url=http://example.test")
                .exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(program, new RecordingOutput()).exitCode()).isEqualTo(ExitStatus.USAGE.code());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9929")
    @Test
    @DisplayName("TSCAN-08 a folder link is never followed: not in an operand, the root, the output or the token file, and a walk leaves it out")
    void folderLinksAreNotFollowed(OpenCli program) throws Exception {
        write("inside/OrderTest.java", JAVA);
        write("outside/sub/SecretTest.java", JAVA.replace("OrderTest", "SecretTest"));
        Path outside = tmp.resolve("outside");
        Path inside = tmp.resolve("inside");
        Path link = tmp.resolve("link");
        DirectoryLinks.createDirectoryLink(link, outside);
        DirectoryLinks.createDirectoryLink(inside.resolve("linked"), outside);

        for (Path operand : List.of(link, link.resolve("sub"), link.resolve("sub/SecretTest.java"))) {
            assertThat(run(program, new RecordingOutput(), operand.toString()).code()).as("%s", operand)
                    .contains(ClientErrorCode.TESTS_NO_FILES);
        }
        for (Path out : List.of(link.resolve("escaped.ndjson"), link.resolve("sub/escaped.ndjson"))) {
            assertThat(run(program, new RecordingOutput(), inside.toString(), "--out=" + out).code()).as("%s", out)
                    .contains(ErrorCode.TESTS_OUT_INVALID);
            assertThat(out).doesNotExist();
        }
        for (Path root : List.of(link, link.resolve("sub"))) {
            assertThat(run(program, new RecordingOutput(), inside.toString(), "--root=" + root).exitCode()).as("%s", root)
                    .isEqualTo(ExitStatus.USAGE.code());
        }
        assertThat(run(program, new RecordingOutput(), inside.toString(), "--ci", "--project=P", "--oidc", "--operation-key=k",
                "--url=https://example.test", "--oidc-token-file=" + link.resolve("sub/tok.jwt")).exitCode())
                .isEqualTo(ExitStatus.USAGE.code());

        Path out = tmp.resolve("walked.ndjson");
        assertThat(run(program, new RecordingOutput(), inside.toString(), "--root=" + inside, "--out=" + out).exitCode()).isZero();
        assertThat(tests(out)).extracting(TestLine::path).containsOnly("OrderTest.java");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9321")
    @Test
    @DisplayName("TSCAN-09 --ci sends the manifest through /api/ci/tests/ingest, the chunks and /api/ci/tests/sync; with --out the file "
            + "that stays has the bytes that were sent")
    void ciModeScansAndSyncsEndToEnd(Cli cli) throws Exception {
        Path repo = sources();
        Path out = tmp.resolve("persisted.ndjson");
        String token = "ci-token-of-the-scan-test";
        String ticket = "signed-upload-ticket.sig";
        Cli inCi = cli.withEnvironment(Map.of(CiUploadClient.CI_TOKEN_PROP, token));
        for (List<String> extra : List.of(List.<String>of(), List.of("--out=" + out))) {
            CiSyncServer sync = new CiSyncServer(mapper, token, ticket);
            try (TransferTestServer server = TransferTestServer.start(sync::answer)) {
                List<String> args = new ArrayList<>(List.of(repo.toString(), "--root=" + repo, "--suite=shop", "--ci",
                        "--project=DEMO", "--milestone=1.0.0", "--url=" + server.url(), "--operation-key=scan-run-1"));
                args.addAll(extra);
                RecordingOutput output = new RecordingOutput();

                assertThat(run(inCi, output, args.toArray(String[]::new)).exitCode()).isZero();

                assertThat(output.info()).contains("\"synced\":true").doesNotContain(token).doesNotContain(ticket);
                assertThat(sync.declaredFormat).isEqualTo("MANIFEST_NDJSON");
                assertThat(sync.seenPaths).containsExactly("POST /api/ci/tests/ingest", "GET /tests/ingest-chunk",
                        "POST /tests/ingest-chunk", "POST /api/ci/tests/sync");
                assertThat(records(sync.uploadedBytes.toByteArray())).hasSize(6);
                if (!extra.isEmpty()) {
                    assertThat(sync.uploadedBytes.toByteArray()).isEqualTo(Files.readAllBytes(out));
                }
            }
        }
    }

    /** The answers of a server that takes one file of a CI run and syncs it, and what the program declared and sent. */
    @RequiredArgsConstructor
    private static final class CiSyncServer {

        private final JsonMapper mapper;
        private final String token;
        private final String ticket;
        private final String ingestId = UUID.randomUUID().toString();
        private final ByteArrayOutputStream uploadedBytes = new ByteArrayOutputStream();
        private final List<String> seenPaths = new ArrayList<>();
        private long declaredSize;
        private String declaredSha = "";
        private String declaredFormat = "";

        Reply answer(Request req) {
            seenPaths.add(req.method() + " " + req.path());
            Map<String, Supplier<Reply>> routes = Map.of(
                    "/api/ci/tests/ingest", () -> authorized(req) ? ingest(req) : Reply.of(401, new byte[0]),
                    "/tests/ingest-chunk", () -> Objects.equals(ticket, req.headers().get("x-veridger-upload"))
                            ? chunk(req) : Reply.of(403, new byte[0]),
                    "/api/ci/tests/sync", () -> authorized(req)
                            ? Reply.json(200, "{\"synced\":true,\"ingest_id\":\"" + ingestId + "\",\"tests\":5}")
                            : Reply.of(401, new byte[0]));
            return routes.getOrDefault(req.path(), () -> Reply.of(404, new byte[0])).get();
        }

        private boolean authorized(Request req) {
            return Objects.equals("Bearer " + token, req.headers().get("authorization"));
        }

        private Reply ingest(Request req) {
            var body = mapper.readTree(req.body());
            declaredSize = body.path("size").asLong();
            declaredSha = body.path("sha256").asString();
            declaredFormat = body.path("format").asString();
            return Reply.json(200, "{\"ingest_id\":\"" + ingestId + "\",\"state\":\"STAGED\",\"size\":" + declaredSize
                    + ",\"sha256\":\"" + declaredSha + "\",\"upload_ticket\":\"" + ticket + "\"}");
        }

        private Reply chunk(Request req) {
            if ("GET".equals(req.method())) {
                return progress(0);
            }
            uploadedBytes.writeBytes(req.file());
            return progress(1);
        }

        private Reply progress(int sequence) {
            return Reply.json(200, "{\"ingestId\":\"" + ingestId + "\",\"state\":\"STAGED\",\"size\":" + declaredSize
                    + ",\"sha256\":\"" + declaredSha + "\",\"received\":" + uploadedBytes.size() + ",\"sequence\":"
                    + sequence + "}");
        }
    }
}
