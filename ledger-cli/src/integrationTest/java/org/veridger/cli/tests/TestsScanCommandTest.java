// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.TestKindMap;
import org.veridger.application.tests.ingest.TestNdjsonReader;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.application.tests.ingest.TestRecord.Header;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.ExitStatus;
import org.veridger.cli.attachment.CiUploadClient;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.CliExtension.Outcome;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.EnglishMessages;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.cli.support.TransferTestServer.Reply;
import org.veridger.cli.support.TransferTestServer.Request;
import org.veridger.cli.support.TransferTestServer;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.testing.DirectoryLinks;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code tests-scan} on the real wiring of the command line tool: zero-compile, zero-execution static extraction for
 * Java (JUnit 5/4, TestNG, {@code @VeridgerCase}), JS/TS (Jest, Vitest, {@code node:test}, {@code veridgerCase}), and
 * Python (pytest, {@code unittest}, {@code @veridger_case}), path/symlink/size safety, and {@code --ci} direct sync.
 */
@ExtendWith({ CliExtension.class, EnglishMessages.class })
@Isolated("sets the system property of the CI token that the upload client reads")
class TestsScanCommandTest {

    @TempDir
    Path tmp;

    private final JsonMapper mapper = JsonMapper.builder().build();

    /**
     * Runs the tool. A scan needs the kind map at its project root; most tests here are about reading sources, so a scan
     * without {@code --root} gets the temporary folder as its root, and a root in the temporary folder without a map gets one
     * that leaves every case UNIT. TSCAN-KIND tests the map itself.
     */
    private Outcome run(Cli cli, RecordingOutput output, String... args) {
        List<String> all = new ArrayList<>(List.of(args));
        if (!all.isEmpty() && "tests-scan".equals(all.getFirst())) {
            String root = all.stream().filter(arg -> arg.startsWith("--root=")).findFirst()
                    .map(arg -> arg.substring("--root=".length())).orElse(null);
            if (root == null) {
                all.add("--root=" + tmp);
                root = tmp.toString();
            }
            giveKindMap(root);
        }
        return cli.run(tmp.resolve("secrets"), null, output, all.toArray(String[]::new));
    }

    /** Writes the map into a root of the temporary folder that is a plain directory; a root made invalid on purpose is left. */
    private void giveKindMap(String root) {
        Path dir;
        try {
            dir = Path.of(root).toAbsolutePath().normalize();
        } catch (java.nio.file.InvalidPathException notAPath) {
            return;
        }
        if (dir.startsWith(tmp) && Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)
                && !Files.exists(dir.resolve(TestKindMap.FILE_NAME), LinkOption.NOFOLLOW_LINKS)) {
            try {
                Files.writeString(dir.resolve(TestKindMap.FILE_NAME), "** = UNIT\n", StandardCharsets.UTF_8);
            } catch (java.io.IOException failed) {
                throw new java.io.UncheckedIOException(failed);
            }
        }
    }

    private Path write(String relativePath, CharSequence content) throws Exception {
        Path file = tmp.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    private List<TestRecord> parseManifest(Path ndjson) throws Exception {
        List<TestRecord> records = new ArrayList<>();
        try (var in = new ByteArrayInputStream(Files.readAllBytes(ndjson))) {
            TestNdjsonReader.read(in, records::add);
        }
        return records;
    }

    @Test
    @DisplayName("TSCAN-01 Java static scanner extracts JUnit 5, JUnit 4, TestNG, @Nested, parameter types, tags, disabled, and @VeridgerCase with JUnitKeyBuilder parity")
    void scansJavaFrameworksAndSdkAnnotation(Cli cli) throws Exception {
        Path repo = tmp.resolve("repo");
        write("repo/src/test/java/org/example/OrderTest.java", """
                package org.example;

                import org.junit.jupiter.api.Disabled;
                import org.junit.jupiter.api.DisplayName;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Tag;
                import org.junit.jupiter.api.Tags;
                import org.junit.jupiter.api.Test;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.veridger.adapter.junit5.VeridgerCase;

                // @Test void commentedOut() {}
                @Tag("suite-tag")
                @VeridgerCase(tags = {"class-sdk"})
                class OrderTest {

                    @interface HelperAnnotation {}

                    private void helperMethod() {}

                    @Test
                    @DisplayName("Creates order for ACME-I-0042")
                    @Tags({@Tag("fast"), @Tag("core")})
                    void createsOrder() {
                        String fake = \"""
                                @Test
                                void insideTextBlock() {}
                                \""";
                    }

                    @ParameterizedTest
                    void computesTotals(final java.util.Map<String, java.util.List<Integer>> map,
                            java.nio.file.Path dir, String... labels) throws Exception {
                    }

                    @Test
                    @VeridgerCase(testRef = "orders::custom-sdk-key", title = "Custom SDK Case", tags = {"sdk", "billing"})
                    @Disabled("pending")
                    void customSdkCase(int values[]) {
                    }

                    @Nested
                    @Tag("nested")
                    class Cancellation {
                        @Test
                        void cancelsPending() {
                        }
                    }
                }
                """);
        write("repo/src/test/java/org/example/LegacyJUnit4Test.java", """
                package org.example;

                import org.junit.Ignore;
                import org.junit.Test;

                public class LegacyJUnit4Test {
                    @Ignore("old")
                    @Test
                    public void legacyIgnored() {}
                }
                """);
        write("repo/src/test/java/org/example/SmokeNgTest.java", """
                package org.example;

                import org.testng.annotations.Test;

                public class SmokeNgTest {
                    @Test(enabled = false, groups = {"smoke", "ng"})
                    public void disabledNgCase() {}

                    @Test(groups = "smoke")
                    public void activeNgCase() {}
                }
                """);

        Path out = tmp.resolve("java-manifest.ndjson");
        RecordingOutput output = new RecordingOutput();
        Outcome outcome = run(cli, output, "tests-scan", repo.toString(),
                "--root=" + repo, "--lang=java", "--out=" + out);

        assertThat(outcome.exitCode()).isZero();
        var summary = mapper.readTree(output.info());
        assertThat(summary.path("files").asInt()).isEqualTo(3);
        assertThat(summary.path("cases").asInt()).isEqualTo(7);
        assertThat(summary.path("disabled").asInt()).isEqualTo(3);
        assertThat(summary.path("byLanguage").path("java").asInt()).isEqualTo(7);
        assertThat(summary.path("out").asString()).isEqualTo(out.toString());

        List<TestRecord> records = parseManifest(out);
        assertThat(records.getFirst()).isInstanceOf(Header.class);
        List<CaseLine> cases = records.stream().filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
        assertThat(cases).hasSize(7);

        CaseLine creates = cases.stream().filter(c -> "org.example.OrderTest.createsOrder()".equals(c.testRef().value()))
                .findFirst().orElseThrow();
        assertThat(creates.framework()).isEqualTo("junit");
        assertThat(creates.title()).isEqualTo("Creates order for ACME-I-0042");
        assertThat(creates.purpose()).isEqualTo("Creates order for ACME-I-0042");
        assertThat(creates.path()).isEqualTo("src/test/java/org/example/OrderTest.java");
        assertThat(creates.tags()).containsExactly("class-sdk", "core", "fast", "suite-tag");
        assertThat(creates.disabled()).isFalse();

        CaseLine params = cases.stream()
                .filter(c -> "org.example.OrderTest.computesTotals(Map, Path, String[])".equals(c.testRef().value()))
                .findFirst().orElseThrow();
        assertThat(params.title()).isEqualTo("computesTotals(Map, Path, String[])");

        CaseLine custom = cases.stream().filter(c -> "orders::custom-sdk-key".equals(c.testRef().value()))
                .findFirst().orElseThrow();
        assertThat(custom.title()).isEqualTo("Custom SDK Case");
        assertThat(custom.tags()).containsExactly("billing", "class-sdk", "sdk", "suite-tag");
        assertThat(custom.disabled()).isTrue();

        CaseLine nested = cases.stream()
                .filter(c -> "org.example.OrderTest$Cancellation.cancelsPending()".equals(c.testRef().value()))
                .findFirst().orElseThrow();
        assertThat(nested.tags()).containsExactly("class-sdk", "nested", "suite-tag");

        CaseLine legacy = cases.stream()
                .filter(c -> "org.example.LegacyJUnit4Test.legacyIgnored()".equals(c.testRef().value()))
                .findFirst().orElseThrow();
        assertThat(legacy.disabled()).isTrue();

        CaseLine ngDisabled = cases.stream()
                .filter(c -> "org.example.SmokeNgTest.disabledNgCase()".equals(c.testRef().value()))
                .findFirst().orElseThrow();
        assertThat(ngDisabled.framework()).isEqualTo("testng");
        assertThat(ngDisabled.tags()).containsExactly("ng", "smoke");
        assertThat(ngDisabled.disabled()).isTrue();

        CaseLine ngActive = cases.stream()
                .filter(c -> "org.example.SmokeNgTest.activeNgCase()".equals(c.testRef().value()))
                .findFirst().orElseThrow();
        assertThat(ngActive.framework()).isEqualTo("testng");
        assertThat(ngActive.disabled()).isFalse();
    }

    @Test
    @DisplayName("TSCAN-02 JS/TS static scanner extracts Jest, Vitest, node:test, and veridgerCase metadata with adapter parity")
    void scansJavaScriptAndTypeScriptFrameworks(Cli cli) throws Exception {
        Path repo = tmp.resolve("js-repo");
        write("js-repo/tests/cart.test.ts", """
                import { describe, it, test } from 'vitest';
                import { veridgerCase } from './veridger-sdk.js';

                const pattern = /test("not a test")/;
                const ratio = 10 / 2;
                describe('Cart', () => {
                  it('adds item', veridgerCase({ testRef: 'cart::add', title: 'Add item', tags: ['smoke', 'cart'] }, () => {}));
                  test.skip('skips checkout', () => {});
                  xdescribe('Legacy', () => {
                    it('inherited disabled', () => {});
                  });
                });
                """);
        write("js-repo/tests/node_runner.test.mjs", """
                import test from 'node:test';
                test('runs directly', () => {});
                test('skipped by option', { skip: true }, () => {});
                test('todo by reason', { todo: 'waiting' }, () => {});
                """);
        write("js-repo/tests/jest_suite.spec.js", """
                describe('Billing', () => {
                  test.each([[1], [2]])('charges %i', () => {});
                  it.todo('refunds later');
                });
                """);

        Path out = tmp.resolve("js-manifest.ndjson");
        RecordingOutput output = new RecordingOutput();
        Outcome outcome = run(cli, output, "tests-scan", repo.toString(),
                "--root=" + repo, "--lang=js", "--out=" + out);

        assertThat(outcome.exitCode()).isZero();
        List<CaseLine> cases = parseManifest(out).stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
        assertThat(cases).hasSize(8);

        CaseLine custom = cases.stream().filter(c -> "cart::add".equals(c.testRef().value())).findFirst().orElseThrow();
        assertThat(custom.framework()).isEqualTo("vitest");
        assertThat(custom.title()).isEqualTo("Add item");
        assertThat(custom.tags()).containsExactly("cart", "smoke");
        assertThat(custom.disabled()).isFalse();

        CaseLine skipped = cases.stream().filter(c -> "Cart skips checkout".equals(c.testRef().value())).findFirst().orElseThrow();
        assertThat(skipped.disabled()).isTrue();
        CaseLine inherited = cases.stream().filter(c -> "Cart Legacy inherited disabled".equals(c.testRef().value()))
                .findFirst().orElseThrow();
        assertThat(inherited.disabled()).isTrue();

        CaseLine nodeDirect = cases.stream().filter(c -> "runs directly".equals(c.testRef().value())).findFirst().orElseThrow();
        assertThat(nodeDirect.framework()).isEqualTo("node-test");
        assertThat(nodeDirect.disabled()).isFalse();
        CaseLine nodeSkip = cases.stream().filter(c -> "skipped by option".equals(c.testRef().value())).findFirst().orElseThrow();
        assertThat(nodeSkip.disabled()).isTrue();
        CaseLine nodeTodo = cases.stream().filter(c -> "todo by reason".equals(c.testRef().value())).findFirst().orElseThrow();
        assertThat(nodeTodo.disabled()).isTrue();

        CaseLine jestEach = cases.stream().filter(c -> "Billing charges %i".equals(c.testRef().value())).findFirst().orElseThrow();
        assertThat(jestEach.framework()).isEqualTo("jest");
        assertThat(jestEach.disabled()).isFalse();
        CaseLine jestTodo = cases.stream().filter(c -> "Billing refunds later".equals(c.testRef().value())).findFirst().orElseThrow();
        assertThat(jestTodo.disabled()).isTrue();
    }

    @Test
    @DisplayName("TSCAN-03 Python static scanner extracts pytest, unittest, @veridger_case, ignores docstrings and nested defs")
    void scansPythonPytestAndUnittest(Cli cli) throws Exception {
        Path repo = tmp.resolve("py-repo");
        write("py-repo/tests/test_orders.py", """
                import pytest
                from veridger_sdk import veridger_case

                \"""
                def test_inside_docstring():
                    pass
                \"""

                @pytest.mark.slow
                def test_top_level():
                    def test_nested_helper():
                        pass
                    assert True

                @pytest.mark.skipif(True, reason="disabled")
                async def test_async_skipped():
                    pass

                @veridger_case(tags=["class-tag"])
                class TestCheckout:
                    @veridger_case(
                        test_ref="py::checkout-ok",
                        title="Checkout succeeds",
                        tags=("payments", "fast")
                    )
                    def test_succeeds(self):
                        def test_inner_should_not_appear():
                            pass
                        assert True

                    @pytest.mark.skip(reason="wip")
                    def test_wip(self):
                        pass
                """);
        write("py-repo/tests/unit_suite_test.py", """
                import unittest

                class AccountTests(unittest.TestCase):
                    def test_opens_account(self):
                        self.assertTrue(True)

                    @unittest.skip("not yet")
                    def test_closes_account(self):
                        pass
                """);

        Path out = tmp.resolve("py-manifest.ndjson");
        RecordingOutput output = new RecordingOutput();
        Outcome outcome = run(cli, output, "tests-scan", repo.toString(),
                "--root=" + repo, "--lang=python", "--out=" + out);

        assertThat(outcome.exitCode()).isZero();
        List<CaseLine> cases = parseManifest(out).stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
        assertThat(cases).extracting(c -> c.testRef().value()).containsExactlyInAnyOrder(
                "tests.test_orders.test_top_level",
                "tests.test_orders.test_async_skipped",
                "py::checkout-ok",
                "tests.test_orders.TestCheckout.test_wip",
                "tests.unit_suite_test.AccountTests.test_opens_account",
                "tests.unit_suite_test.AccountTests.test_closes_account");

        CaseLine top = cases.stream().filter(c -> "tests.test_orders.test_top_level".equals(c.testRef().value()))
                .findFirst().orElseThrow();
        assertThat(top.framework()).isEqualTo("pytest");
        assertThat(top.tags()).containsExactly("slow");
        assertThat(top.disabled()).isFalse();

        CaseLine custom = cases.stream().filter(c -> "py::checkout-ok".equals(c.testRef().value())).findFirst().orElseThrow();
        assertThat(custom.title()).isEqualTo("Checkout succeeds");
        assertThat(custom.tags()).containsExactly("class-tag", "fast", "payments");
        assertThat(custom.disabled()).isFalse();

        CaseLine unitOpen = cases.stream()
                .filter(c -> "tests.unit_suite_test.AccountTests.test_opens_account".equals(c.testRef().value()))
                .findFirst().orElseThrow();
        assertThat(unitOpen.framework()).isEqualTo("unittest");
        assertThat(unitOpen.disabled()).isFalse();

        CaseLine unitClosed = cases.stream()
                .filter(c -> "tests.unit_suite_test.AccountTests.test_closes_account".equals(c.testRef().value()))
                .findFirst().orElseThrow();
        assertThat(unitClosed.disabled()).isTrue();
    }

    @Test
    @DisplayName("TSCAN-04 Preview mode, --exclude, --framework override, skipped build dirs, 2 MiB size limit, duplicate tag merge, and security refusals")
    void previewExcludesLimitsAndSecurityRefusals(Cli cli) throws Exception {
        Path repo = tmp.resolve("mixed");
        write("mixed/src/OneTest.java", """
                package acme;
                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;
                class OneTest {
                    @Test @VeridgerCase(testRef = "shared::key", tags = {"a"}) void first() {}
                    @Test @VeridgerCase(testRef = "shared::key", tags = {"b"}) @org.junit.jupiter.api.Disabled void second() {}
                }
                """);
        write("mixed/ignored/SkippedTest.java", """
                package acme;
                import org.junit.jupiter.api.Test;
                class SkippedTest { @Test void neverIncluded() {} }
                """);
        write("mixed/node_modules/pkg/dep.test.js", "test('from node_modules', () => {});");
        // Oversized (> 2 MiB) source file must be skipped cleanly rather than crashing or OOM
        StringBuilder huge = new StringBuilder(2 * 1024 * 1024 + 128);
        huge.append("// ");
        while (huge.length() < 2 * 1024 * 1024 + 64) {
            huge.append("0123456789abcdef");
        }
        huge.append("\nclass HugeTest { @org.junit.jupiter.api.Test void big() {} }\n");
        write("mixed/src/HugeTest.java", huge);

        // Preview without --out
        RecordingOutput preview = new RecordingOutput();
        Outcome previewOut = run(cli, preview, "tests-scan", repo.toString(),
                "--root=" + repo, "--exclude=**/ignored/**", "--exclude=ignored/**", "--framework=custom-fw");
        assertThat(previewOut.exitCode()).isZero();
        var summary = mapper.readTree(preview.info());
        assertThat(summary.path("cases").asInt()).isEqualTo(1);
        assertThat(summary.path("disabled").asInt()).isEqualTo(1);
        assertThat(summary.path("skippedLargeFiles").asInt()).isEqualTo(1);
        assertThat(summary.path("firstTestRefs").get(0).asString()).isEqualTo("shared::key");
        assertThat(summary.has("out")).isFalse();

        // With --out verifies merged tags and framework override
        Path out = tmp.resolve("merged-scan.ndjson");
        assertThat(run(cli, new RecordingOutput(), "tests-scan", repo.toString(),
                "--root=" + repo, "--exclude=ignored/**", "--framework=custom-fw", "--out=" + out).exitCode())
                .isZero();
        List<CaseLine> cases = parseManifest(out).stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
        assertThat(cases).hasSize(1);
        assertThat(cases.getFirst().framework()).isEqualTo("custom-fw");
        assertThat(cases.getFirst().tags()).containsExactly("a", "b");
        assertThat(cases.getFirst().disabled()).isTrue();

        // Refuses existing --out
        assertThat(run(cli, new RecordingOutput(), "tests-scan", repo.toString(), "--out=" + out).code())
                .contains(ErrorCode.TESTS_OUT_INVALID);

        // Refuses ledger ID inside key
        Path badKeyFile = write("bad-key/BadKeyTest.java", """
                package acme;
                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;
                class BadKeyTest {
                    @Test @VeridgerCase(testRef = "PRJ-I-0001") void bad() {}
                }
                """);
        assertThat(run(cli, new RecordingOutput(), "tests-scan", badKeyFile.toString()).code())
                .contains(ErrorCode.TESTS_FILE_INVALID);

        // A Java source that is not UTF-8 is refused as such, not as an unreadable file
        Path notUtf8 = tmp.resolve("bad-encoding/LatinTest.java");
        Files.createDirectories(notUtf8.getParent());
        Files.write(notUtf8, new byte[] {'c', 'l', 'a', 's', 's', ' ', 'X', (byte) 0xC3, (byte) 0x28, ' ', '{', '}'});
        Outcome badEncoding = run(cli, new RecordingOutput(), "tests-scan", notUtf8.toString());
        assertThat(badEncoding.failure()).isInstanceOfSatisfying(org.veridger.cli.CliException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.TESTS_FILE_INVALID);
            assertThat(e.arguments().get(1)).isEqualTo("the bytes are not valid UTF-8");
            assertThat(e.getCause()).isInstanceOf(java.nio.charset.CharacterCodingException.class);
        });

        // Security & usage refusals
        assertThat(run(cli, new RecordingOutput(), "tests-scan").exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(cli, new RecordingOutput(), "tests-scan", "\\\\evil\\share\\a.java").code())
                .contains(ErrorCode.TESTS_NO_FILES);
        assertThat(run(cli, new RecordingOutput(), "tests-scan", "/\\evil\\share\\a.java").code())
                .contains(ErrorCode.TESTS_NO_FILES);
        assertThat(run(cli, new RecordingOutput(), "tests-scan", "\\/evil/share/a.java").code())
                .contains(ErrorCode.TESTS_NO_FILES);
        assertThat(run(cli, new RecordingOutput(), "tests-scan", "//evil/share/a.java").code())
                .contains(ErrorCode.TESTS_NO_FILES);
        assertThat(run(cli, new RecordingOutput(), "tests-scan", repo.toString(), "--out=" + tmp.resolve("CON.ndjson")).code())
                .contains(ErrorCode.TESTS_OUT_INVALID);
        assertThat(run(cli, new RecordingOutput(), "tests-scan", repo.toString(), "--lang=rust").exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(cli, new RecordingOutput(), "tests-scan", repo.toString(), "--framework=bad space").code())
                .contains(ErrorCode.TESTS_FRAMEWORK_INVALID);
        assertThat(run(cli, new RecordingOutput(), "tests-scan", repo.toString(), "--project=P1").exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(cli, new RecordingOutput(), "tests-scan", repo.toString(),
                "--ci", "--project=P1", "--milestone=1.0", "--milestone-id=m1").exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(cli, new RecordingOutput(), "tests-scan", repo.toString(),
                "--ci", "--project=P1", "--oidc-token-file=tok.jwt").exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(cli, new RecordingOutput(), "tests-scan", repo.toString(),
                "--ci", "--project=P1", "--url=http://example.com").exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
    }

    @Test
    @DisplayName("TSCAN-05 --ci mode statically scans source files, writes manifest, and syncs through /api/ci/tests/ingest + chunk + /api/ci/tests/sync")
    void ciModeScansAndSyncsEndToEnd(Cli cli) throws Exception {
        Path src = write("ci-src/test_ci_smoke.py", """
                def test_ci_alpha():
                    assert True

                def test_ci_beta():
                    assert True
                """);

        String token = "ci-secret-token-for-scan-test";
        String ticket = "signed-upload-ticket.sig";
        String ingestId = UUID.randomUUID().toString();
        ByteArrayOutputStream uploadedBytes = new ByteArrayOutputStream();
        List<String> seenPaths = new ArrayList<>();
        long[] declaredSize = { 0L };
        String[] declaredSha = { "" };
        String[] declaredFormat = { "" };

        try (TransferTestServer server = TransferTestServer.start(req -> handleCiSync(
                req, mapper, token, ticket, ingestId, declaredSize, declaredSha, declaredFormat, uploadedBytes, seenPaths))) {
            String prev = System.getProperty(CiUploadClient.CI_TOKEN_PROP);
            System.setProperty(CiUploadClient.CI_TOKEN_PROP, token);
            try {
                RecordingOutput output = new RecordingOutput();
                Outcome outcome = run(cli, output, "tests-scan", src.toString(),
                        "--root=" + tmp.resolve("ci-src"),
                        "--ci", "--project=DEMO", "--milestone=1.0.0", "--url=" + server.url(), "--operation-key=scan-run-1");

                assertThat(outcome.exitCode()).isZero();
                assertThat(output.info()).contains("\"synced\":true").doesNotContain(token).doesNotContain(ticket);
                assertThat(declaredFormat[0]).isEqualTo("MANIFEST_NDJSON");
                assertThat(seenPaths).containsExactly(
                        "POST /api/ci/tests/ingest",
                        "GET /tests/ingest-chunk",
                        "POST /tests/ingest-chunk",
                        "POST /api/ci/tests/sync");

                List<TestRecord> parsed = new ArrayList<>();
                TestNdjsonReader.read(new ByteArrayInputStream(uploadedBytes.toByteArray()), parsed::add);
                List<CaseLine> cases = parsed.stream()
                        .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
                assertThat(cases).extracting(c -> c.testRef().value())
                        .containsExactly("test_ci_smoke.test_ci_alpha", "test_ci_smoke.test_ci_beta");
            } finally {
                if (prev == null) {
                    System.clearProperty(CiUploadClient.CI_TOKEN_PROP);
                } else {
                    System.setProperty(CiUploadClient.CI_TOKEN_PROP, prev);
                }
            }
        }
    }

    private static Reply handleCiSync(Request req, JsonMapper mapper, String expectedToken, String ticket,
            String ingestId, long[] declaredSize, String[] declaredSha, String[] declaredFormat,
            ByteArrayOutputStream uploadedBytes, List<String> seenPaths) {
        seenPaths.add(req.method() + " " + req.path());
        java.util.Map<String, java.util.function.Supplier<Reply>> routes = java.util.Map.of(
                "/api/ci/tests/ingest", () -> {
                    if (!Objects.equals("Bearer " + expectedToken, req.headers().get("authorization"))) {
                        return Reply.of(401, new byte[0]);
                    }
                    var body = mapper.readTree(req.body());
                    declaredSize[0] = body.path("size").asLong();
                    declaredSha[0] = body.path("sha256").asString();
                    declaredFormat[0] = body.path("format").asString();
                    return Reply.json(200, "{\"ingest_id\":\"" + ingestId
                            + "\",\"state\":\"STAGED\",\"size\":" + declaredSize[0] + ",\"sha256\":\"" + declaredSha[0]
                            + "\",\"upload_ticket\":\"" + ticket + "\"}");
                },
                "/tests/ingest-chunk", () -> {
                    if (!Objects.equals(ticket, req.headers().get("x-veridger-upload"))) {
                        return Reply.of(403, new byte[0]);
                    }
                    if ("GET".equals(req.method())) {
                        return Reply.json(200, "{\"ingestId\":\"" + ingestId + "\",\"state\":\"STAGED\",\"size\":"
                                + declaredSize[0] + ",\"sha256\":\"" + declaredSha[0]
                                + "\",\"received\":" + uploadedBytes.size() + ",\"sequence\":0}");
                    }
                    byte[] chunk = req.file();
                    uploadedBytes.writeBytes(chunk);
                    return Reply.json(200, "{\"ingestId\":\"" + ingestId + "\",\"state\":\"STAGED\",\"size\":"
                            + declaredSize[0] + ",\"sha256\":\"" + declaredSha[0]
                            + "\",\"received\":" + uploadedBytes.size() + ",\"sequence\":1}");
                },
                "/api/ci/tests/sync", () -> {
                    if (!Objects.equals("Bearer " + expectedToken, req.headers().get("authorization"))) {
                        return Reply.of(401, new byte[0]);
                    }
                    return Reply.json(200, "{\"synced\":true,\"ingest_id\":\"" + ingestId + "\",\"cases\":2}");
                });
        java.util.function.Supplier<Reply> route = routes.get(req.path());
        return route == null ? Reply.of(404, new byte[0]) : route.get();
    }

    @Test
    @DisplayName("TSCAN-06 Static self-scan of Veridger's own ledger-domain Java tests and pytest adapter tests produces valid manifest v2 NDJSON")
    void selfScansRealRepositoryTests(Cli cli) throws Exception {
        Path repoRoot = Path.of("..").toAbsolutePath().normalize();
        Path domainTests = repoRoot.resolve("ledger-domain/src/test/java");
        Path pytestTests = repoRoot.resolve("adapters/pytest/tests");
        Path out = tmp.resolve("self-scan.ndjson");

        RecordingOutput output = new RecordingOutput();
        Outcome outcome = run(cli, output, "tests-scan", domainTests.toString(), pytestTests.toString(),
                "--root=" + repoRoot, "--out=" + out);

        assertThat(outcome.exitCode()).isZero();
        List<TestRecord> records = parseManifest(out);
        List<CaseLine> cases = records.stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
        assertThat(cases).isNotEmpty();
        assertThat(cases).anyMatch(c -> "junit".equals(c.framework()) && c.testRef().value().contains("GrantPresetTest."));
        assertThat(cases).anyMatch(c -> "pytest".equals(c.framework()) && c.testRef().value().contains("test_veridger_pytest"));
    }

    @Test
    @DisplayName("TSCAN-07 Lexical and syntax boundaries for JS/TS, Python, and Java static scanners handle comments, regexes, templates, escapes, and nested scopes")
    void scannerLexicalAndSyntaxBoundaries(Cli cli) throws Exception {
        Path repo = tmp.resolve("lex-repo");
        write("lex-repo/tests/lexical.spec.ts", """
                // test("ignored line comment")
                /* describe("ignored block", () => { it("nope", () => {}); }); */
                const r1 = /test("not a test")\\/[a-z]+\\/gi;
                function rx() { return /it('still regex')/m; }
                const div = (10 / 2) + arr[0] / 3;
                const esc = "line\\n\\r\\t\\\\\\'\\"\\u0041\\uZZZZ\\x";
                describe(`Template Suite`, () => {
                  test(`static template \\`case\\``, () => {});
                  test(`dynamic ${1 + 1} skipped`, () => {});
                  it("escaped \\"quote\\" \\u0042\\\\\\'\\q", () => {});
                  describe.skip("Disabled group", () => {
                    it("child inside skip", () => {});
                  });
                });
                """);
        write("lex-repo/tests/test_lexical.py", """
                # def test_in_comment(): pass
                import unittest
                '''
                def test_in_single_triple():
                    pass
                '''
                from veridger_sdk import veridger_case

                @unittest.skip("not ready")
                class TestUnitLex(unittest.TestCase):
                    @veridger_case(title="Escaped \\"name\\" \\n\\t\\r\\\\\\'\\u0041", tags=["unit", "lex"])
                    def test_escaped(self):
                        pass

                class HelperOnly:
                    def helper_method(self):
                        pass

                @pytest.mark.parametrize("x", [1, 2])
                def test_param_top(x):
                    assert x > 0
                """);
        write("lex-repo/src/test/java/org/example/LexicalTest.java", """
                package org.example;
                import org.junit.jupiter.api.Disabled;
                import org.junit.jupiter.api.DisplayName;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.RepeatedTest;
                import org.junit.jupiter.api.Tag;
                import org.junit.jupiter.api.Tags;
                import org.junit.jupiter.api.Test;
                import org.junit.jupiter.api.TestFactory;
                import org.veridger.adapter.junit5.VeridgerCase;

                // @Test void commentedOut() {}
                /* @Test void blockCommented() {} */
                @Tags({@Tag("suite"), @Tag("fast")})
                class LexicalTest {
                    private static final String BLOCK = \"""
                            @Test
                            void insideTextBlock() {}
                            \""";
                    private static final char QUOTE = '\\"';

                    @Test
                    @DisplayName("Escaped \\"title\\" \\n\\t\\r\\\\\\'\\u0041")
                    void escapedTitle() {}

                    @RepeatedTest(3)
                    void repeatedCase() {}

                    @TestFactory
                    void factoryCase() {}

                    @Nested
                    @Disabled("class disabled")
                    class InnerDisabled {
                        @Test
                        @VeridgerCase(testRef = "lex::nested", tags = {"inner"})
                        void nestedOne() {}
                    }
                }
                """);

        Path out = tmp.resolve("lex-manifest.ndjson");
        RecordingOutput output = new RecordingOutput();
        Outcome outcome = run(cli, output, "tests-scan", repo.toString(), "--root=" + repo, "--out=" + out);
        assertThat(outcome.exitCode()).isZero();

        List<CaseLine> cases = parseManifest(out).stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
        assertThat(cases).extracting(c -> c.testRef().value())
                .contains(
                        "Template Suite static template `case`",
                        "Template Suite Disabled group child inside skip",
                        "tests.test_lexical.TestUnitLex.test_escaped",
                        "tests.test_lexical.test_param_top",
                        "org.example.LexicalTest.escapedTitle()",
                        "org.example.LexicalTest.repeatedCase()",
                        "org.example.LexicalTest.factoryCase()",
                        "lex::nested")
                .doesNotContain(
                        "ignored line comment",
                        "ignored block nope",
                        "not a test",
                        "still regex",
                        "tests.test_lexical.test_in_comment",
                        "tests.test_lexical.test_in_single_triple",
                        "org.example.LexicalTest.commentedOut()",
                        "org.example.LexicalTest.blockCommented()",
                        "org.example.LexicalTest.insideTextBlock()");
        assertThat(cases.stream().filter(c -> "lex::nested".equals(c.testRef().value())).findFirst().orElseThrow())
                .satisfies(c -> {
                    assertThat(c.disabled()).isTrue();
                    assertThat(c.tags()).containsExactly("fast", "inner", "suite");
                });
        assertThat(cases.stream().filter(c -> "tests.test_lexical.TestUnitLex.test_escaped".equals(c.testRef().value()))
                .findFirst().orElseThrow().disabled()).isTrue();
    }

    @Test
    @DisplayName("TSCAN-08 CLI option validation, explicit file scanning, duplicate key merging, and ScannedTestCase sanitization boundaries")
    void cliValidationExplicitFilesMergingAndSanitization(Cli cli) throws Exception {
        Path dupDir = tmp.resolve("dup-repo");
        Path f1 = write("dup-repo/a.java", """
                package p;
                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;
                class ATest {
                    @Test @VeridgerCase(testRef = "shared::k", tags = {"alpha"}) void one() {}
                }
                """);
        Path f2 = write("dup-repo/b.java", """
                package p;
                import org.junit.jupiter.api.Disabled;
                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;
                class BTest {
                    @Test @Disabled @VeridgerCase(testRef = "shared::k", tags = {"beta"}) void two() {}
                }
                """);
        Path pyFile = write("dup-repo/plain_script.py", "def test_explicit_py():\n    pass\n");
        Path jsFile = write("dup-repo/plain.ts", "test('explicit ts', () => {});\n");
        Path txtFile = write("dup-repo/notes.txt", "test('ignored', () => {});\n");
        Path emptyPy = write("dup-repo/empty.py", "def helper():\n    return 1\n");

        // Explicit file operands merge duplicate keys (union tags + disabled=true) and skip non-code files
        Path mergedOut = tmp.resolve("merged.ndjson");
        RecordingOutput okOut = new RecordingOutput();
        Outcome merged = run(cli, okOut, "tests-scan",
                f1.toString(), f2.toString(), pyFile.toString(), jsFile.toString(), txtFile.toString(),
                "--lang=java,typescript,py", "--root=" + dupDir, "--out=" + mergedOut);
        assertThat(merged.exitCode()).isZero();
        List<CaseLine> mergedCases = parseManifest(mergedOut).stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
        assertThat(mergedCases).hasSize(3);
        CaseLine shared = mergedCases.stream().filter(c -> "shared::k".equals(c.testRef().value())).findFirst().orElseThrow();
        assertThat(shared.disabled()).isTrue();
        assertThat(shared.tags()).containsExactly("alpha", "beta");

        // Option validation errors: unknown --lang, invalid --exclude glob, --root pointing to a file,
        // missing operand path, --ci with both --milestone and --milestone-id, --oidc-token-file without --oidc,
        // and --ci with 0 discovered cases
        RecordingOutput err = new RecordingOutput();
        assertThat(run(cli, err, "tests-scan", dupDir.toString(), "--lang=ruby").exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(cli, err, "tests-scan", dupDir.toString(), "--exclude=[unclosed").exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(cli, err, "tests-scan", dupDir.toString(), "--exclude= ").exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(cli, err, "tests-scan", dupDir.toString(), "--root=" + f1).exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(cli, err, "tests-scan", tmp.resolve("no-such-dir").toString()).exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(cli, err, "tests-scan", txtFile.toString()).exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(cli, err, "tests-scan", dupDir.toString(),
                "--ci", "--project=P", "--milestone=1.0", "--milestone-id=id1").exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(cli, err, "tests-scan", dupDir.toString(),
                "--ci", "--project=P", "--oidc-token-file=" + f1).exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(cli, err, "tests-scan", emptyPy.toString(),
                "--ci", "--project=P", "--url=https://example.test", "--operation-key=scan-run-2").exitCode())
                .isEqualTo(ExitStatus.FAILURE.code());

        // ScannedTestCase language parsing and sanitization boundaries
        assertThat(ScannedTestCase.SourceScanLanguage.parse(null)).isNull();
        assertThat(ScannedTestCase.SourceScanLanguage.parse("  ")).isNull();
        assertThat(ScannedTestCase.SourceScanLanguage.parse("javascript")).isEqualTo(ScannedTestCase.SourceScanLanguage.JS);
        assertThat(ScannedTestCase.SourceScanLanguage.parse("node")).isEqualTo(ScannedTestCase.SourceScanLanguage.JS);
        assertThat(ScannedTestCase.SourceScanLanguage.parse("python")).isEqualTo(ScannedTestCase.SourceScanLanguage.PYTHON);
        assertThat(ScannedTestCase.SourceScanLanguage.parse("rust")).isNull();

        assertThat(ScannedTestCase.sanitizeSingleLineProse(null, 50)).isNull();
        assertThat(ScannedTestCase.sanitizeSingleLineProse("   ", 50)).isNull();
        assertThat(ScannedTestCase.sanitizeSingleLineProse("\u0000\u200B", 50)).isNull();
        assertThat(ScannedTestCase.sanitizeSingleLineProse("a".repeat(60), 10)).hasSize(10);
        assertThat(ScannedTestCase.sanitizeSingleLineProse("Covers ACME-S-0010\nnext", 50))
                .isEqualTo("Covers ACME-S-0010 next");
        assertThat(ScannedTestCase.sanitizeMultiLineProse("Line 1\r\nLine 2\u200B", 50))
                .isEqualTo("Line 1\nLine 2");
        assertThat(ScannedTestCase.sanitizePath(null)).isNull();
        assertThat(ScannedTestCase.sanitizePath("././tests\\sample.java")).isEqualTo("tests/sample.java");
        assertThat(ScannedTestCase.sanitizePath("a".repeat(1005))).isNull();

        ScannedTestCase fallbackName = new ScannedTestCase(ScannedTestCase.SourceScanLanguage.JAVA, null, "k::fallback",
                "junit", "\u0000", null, null, null, null, null, "./src/A.java", List.of("smoke"), false);
        CaseLine line = fallbackName.toCaseLine("custom-fw", TestKindMap.parse(""), 2L);
        assertThat(line.framework()).isEqualTo("custom-fw");
        assertThat(line.caseKind()).isEqualTo("UNIT");
        assertThat(line.title()).isEqualTo("k::fallback");
        assertThat(line.purpose()).isEqualTo("k::fallback");
        assertThat(line.path()).isEqualTo("src/A.java");
        assertThat(line.tags()).containsExactly("smoke");

        assertThatThrownBy(() -> ScannedTestCase.normalizeTags(Arrays.asList("smoke", null)))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> ScannedTestCase.normalizeTags(List.of("")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> ScannedTestCase.normalizeTags(List.of("   ")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> ScannedTestCase.normalizeTags(List.of("bad,tag")))
                .isInstanceOf(IllegalArgumentException.class);
        List<String> tooManyTags = IntStream.range(0, 101).mapToObj(i -> "t" + i).toList();
        assertThatThrownBy(() -> ScannedTestCase.normalizeTags(tooManyTags))
                .isInstanceOf(IllegalArgumentException.class);
        List<String> tooLongJoined = IntStream.range(0, 25).mapToObj(i -> "tag_" + i + "_" + "x".repeat(40)).toList();
        assertThatThrownBy(() -> ScannedTestCase.normalizeTags(tooLongJoined))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("TSCAN-09 Refuses direct and ancestor directory links/junctions on inputs, --root, --out, --oidc-token-file, and skips walked directory links")
    void refusesDirectoryLinksAndWalkedJunctions(Cli cli) throws Exception {
        Path validSrc = tmp.resolve("valid-src");
        write("valid-src/SampleTest.java", """
                package acme;
                import org.junit.jupiter.api.Test;
                class SampleTest { @Test void ok() {} }
                """);

        Path outside = tmp.resolve("outside");
        Path outsideSub = outside.resolve("sub");
        Files.createDirectories(outsideSub);
        write("outside/sub/SecretTest.java", """
                package secret;
                import org.junit.jupiter.api.Test;
                class SecretTest { @Test void leaked() {} }
                """);

        Path junction = tmp.resolve("junc");
        DirectoryLinks.createDirectoryLink(junction, outside);

        // Direct and ancestor directory link on --out
        assertThat(run(cli, new RecordingOutput(), "tests-scan", validSrc.toString(),
                "--out=" + junction.resolve("escaped.ndjson")).code())
                .contains(ErrorCode.TESTS_OUT_INVALID);
        assertThat(run(cli, new RecordingOutput(), "tests-scan", validSrc.toString(),
                "--out=" + junction.resolve("sub").resolve("escaped.ndjson")).code())
                .contains(ErrorCode.TESTS_OUT_INVALID);
        assertThat(outside.resolve("escaped.ndjson")).doesNotExist();
        assertThat(outsideSub.resolve("escaped.ndjson")).doesNotExist();

        // Direct and ancestor directory link on scan input operands
        assertThat(run(cli, new RecordingOutput(), "tests-scan", junction.toString()).code())
                .contains(ErrorCode.TESTS_NO_FILES);
        assertThat(run(cli, new RecordingOutput(), "tests-scan", junction.resolve("sub").toString()).code())
                .contains(ErrorCode.TESTS_NO_FILES);
        assertThat(run(cli, new RecordingOutput(), "tests-scan",
                junction.resolve("sub").resolve("SecretTest.java").toString()).code())
                .contains(ErrorCode.TESTS_NO_FILES);

        // Direct and ancestor directory link on --root
        assertThat(run(cli, new RecordingOutput(), "tests-scan", validSrc.toString(),
                "--root=" + junction).exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(cli, new RecordingOutput(), "tests-scan", validSrc.toString(),
                "--root=" + junction.resolve("sub")).exitCode())
                .isEqualTo(ExitStatus.USAGE.code());

        // Ancestor directory link on --oidc-token-file
        assertThat(run(cli, new RecordingOutput(), "tests-scan", validSrc.toString(),
                "--ci", "--project=P", "--oidc", "--url=https://example.test",
                "--oidc-token-file=" + junction.resolve("sub").resolve("tok.jwt")).exitCode())
                .isEqualTo(ExitStatus.USAGE.code());

        // Walked directory link inside scan tree is skipped without leaking outside tests
        Path walkedRepo = tmp.resolve("walked-repo");
        write("walked-repo/LocalTest.java", """
                package local;
                import org.junit.jupiter.api.Test;
                class LocalTest { @Test void localOnly() {} }
                """);
        DirectoryLinks.createDirectoryLink(walkedRepo.resolve("linked-sub"), outside);
        Path walkedOut = tmp.resolve("walked.ndjson");
        Outcome walkedOutcome = run(cli, new RecordingOutput(), "tests-scan", walkedRepo.toString(),
                "--root=" + walkedRepo, "--out=" + walkedOut);
        assertThat(walkedOutcome.exitCode()).isZero();
        List<CaseLine> walkedCases = parseManifest(walkedOut).stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
        assertThat(walkedCases).extracting(c -> c.testRef().value())
                .containsExactly("local.LocalTest.localOnly()");

        // Drive-relative paths and trailing-space/dot reserved Windows device names return USAGE exit code
        assertThat(run(cli, new RecordingOutput(), "tests-scan", validSrc.toString(),
                "--out=C:drive-relative.ndjson"))
                .satisfies(o -> {
                    assertThat(o.exitCode()).isEqualTo(ExitStatus.USAGE.code());
                    assertThat(o.code()).contains(ErrorCode.TESTS_OUT_INVALID);
                });
        assertThat(run(cli, new RecordingOutput(), "tests-scan", "C:drive-relative.java"))
                .satisfies(o -> {
                    assertThat(o.exitCode()).isEqualTo(ExitStatus.USAGE.code());
                    assertThat(o.code()).contains(ErrorCode.TESTS_NO_FILES);
                });
        for (String reserved : List.of("NUL .ndjson", "CON .txt", "LPT1.")) {
            assertThat(run(cli, new RecordingOutput(), "tests-scan", validSrc.toString(),
                    "--out=" + tmp.resolve(reserved)))
                    .satisfies(o -> {
                        assertThat(o.exitCode()).isEqualTo(ExitStatus.USAGE.code());
                        assertThat(o.code()).contains(ErrorCode.TESTS_OUT_INVALID);
                    });
        }
    }

    @Test
    @DisplayName("TSCAN-10 Enforces merged tag limits, max directory depth, JS/Python parser boundaries, and Java array/nested parameter parity")
    void mergedTagLimitsDepthCapAndScannerBoundaries(Cli cli) throws Exception {
        // Duplicate keys whose merged tag count exceeds 100 must fail instead of emitting invalid NDJSON
        String tagsA = IntStream.range(0, 60).mapToObj(i -> "\"ta" + i + "\"").reduce((a, b) -> a + "," + b).orElse("");
        String tagsB = IntStream.range(0, 60).mapToObj(i -> "\"tb" + i + "\"").reduce((a, b) -> a + "," + b).orElse("");
        Path overTags = write("over-tags/DupTagsTest.java", """
                package acme;
                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;
                class DupTagsTest {
                    @Test @VeridgerCase(testRef = "dup::tags", tags = {%s}) void first() {}
                    @Test @VeridgerCase(testRef = "dup::tags", tags = {%s}) void second() {}
                }
                """.formatted(tagsA, tagsB));
        assertThat(run(cli, new RecordingOutput(), "tests-scan", overTags.toString(),
                "--out=" + tmp.resolve("over-tags.ndjson")).code())
                .contains(ErrorCode.TESTS_FILE_INVALID);
        assertThat(tmp.resolve("over-tags.ndjson")).doesNotExist();

        // Directory depth beyond MAX_WALK_DEPTH fails cleanly
        Path deepRoot = tmp.resolve("deep");
        Path cursor = deepRoot;
        for (int d = 0; d <= TestsScanCommand.MAX_WALK_DEPTH + 1; d++) {
            cursor = cursor.resolve("d");
        }
        Files.createDirectories(cursor);
        Files.writeString(cursor.resolve("DeepTest.java"), "class DeepTest { @org.junit.jupiter.api.Test void deep() {} }\n",
                StandardCharsets.UTF_8);
        assertThat(run(cli, new RecordingOutput(), "tests-scan", deepRoot.toString()).code())
                .contains(ErrorCode.TESTS_FILE_INVALID);

        // JS lexer/parser edge cases: arrow body { skip: true }, describe options, templates, nested meta, subtests, framework import
        Path jsEdge = write("js-edge/edge_test.js", """
                const test = require('node:test');
                const note = 'vitest';
                const tricky = `${"}" + `it("INJECTED_FAKE", () => {})`}`;
                test('active with skip in body', () => { const opts = { skip: true }; return opts; });
                test('empty skip string', { skip: '' }, () => {});
                describe('SuiteOpts', { timeout: 5000 }, () => {
                  it('child', () => {});
                });
                describe('SkippedSuite', { skip: true }, () => {
                  it('disabled child', () => {});
                });
                it('nested meta', veridgerCase({ testRef: 'real.key', tags: ['k'] }, () => { const inner = { testRef: 'hijacked.key' }; return inner; }));
                test('outer parent', async (t) => {
                  await t.test('inner child', () => {});
                });
                test('func callback', function* namedFn(t) {
                  t.test('func sub', t2 => { t2.test('arrow sub', () => 1); });
                });
                test('single arrow', t => doWork());
                it('complex obj', veridgerCase({ testRef: 'obj.key', tags: ['ok', ('p')] }, () => helper(1, 2)));
                """);
        Path jsOut = tmp.resolve("js-edge.ndjson");
        assertThat(run(cli, new RecordingOutput(), "tests-scan", jsEdge.toString(),
                "--root=" + tmp.resolve("js-edge"), "--out=" + jsOut).exitCode()).isZero();
        List<CaseLine> jsCases = parseManifest(jsOut).stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
        assertThat(jsCases).extracting(c -> c.testRef().value())
                .containsExactlyInAnyOrder(
                        "active with skip in body",
                        "empty skip string",
                        "SuiteOpts child",
                        "SkippedSuite disabled child",
                        "real.key",
                        "outer parent inner child",
                        "func callback func sub arrow sub",
                        "single arrow",
                        "obj.key")
                .doesNotContain("INJECTED_FAKE", "hijacked.key", "outer parent");
        assertThat(jsCases).allSatisfy(c -> assertThat(c.framework()).isEqualTo("node-test"));
        // ('p') is the string literal 'p' in parentheses: kept as a tag, neither dropped nor refused
        assertThat(jsCases.stream().filter(c -> "obj.key".equals(c.testRef().value())).findFirst().orElseThrow().tags())
                .containsExactlyInAnyOrder("ok", "p");
        assertThat(jsCases.stream().filter(c -> "active with skip in body".equals(c.testRef().value())).findFirst().orElseThrow()
                .disabled()).isFalse();
        assertThat(jsCases.stream().filter(c -> "empty skip string".equals(c.testRef().value())).findFirst().orElseThrow()
                .disabled()).isFalse();
        assertThat(jsCases.stream().filter(c -> "SuiteOpts child".equals(c.testRef().value())).findFirst().orElseThrow()
                .disabled()).isFalse();
        assertThat(jsCases.stream().filter(c -> "SkippedSuite disabled child".equals(c.testRef().value())).findFirst().orElseThrow()
                .disabled()).isTrue();

        // A veridgerCase field the SDK does not know is refused, as the SDK refuses it when the test runs
        Path jsUnknown = write("js-unknown/unknown.test.js",
                "it('x', veridgerCase({ testRef: 'k', nested: { testRef: 'hijacked.key' } }, () => {}));\n");
        Outcome jsUnknownRefused = run(cli, new RecordingOutput(), "tests-scan", jsUnknown.toString(),
                "--out=" + tmp.resolve("js-unknown.ndjson"));
        assertThat(jsUnknownRefused.code()).contains(ErrorCode.TESTS_DISCOVERY_FAILED);
        assertThat(tmp.resolve("js-unknown.ndjson")).doesNotExist();

        // Plain JS file mentioning 'vitest' as a string literal must remain 'jest'
        Path plainJs = write("js-plain/plain.test.js", "const label = 'vitest';\ntest('plain case', () => {});\n");
        Path plainJsOut = tmp.resolve("js-plain.ndjson");
        assertThat(run(cli, new RecordingOutput(), "tests-scan", plainJs.toString(),
                "--out=" + plainJsOut).exitCode()).isZero();
        CaseLine plainCase = parseManifest(plainJsOut).stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).findFirst().orElseThrow();
        assertThat(plainCase.framework()).isEqualTo("jest");

        // Python UTF-8 BOM + raw / triple-quoted / implicitly concatenated strings
        Path pyBom = write("py-edge/test_bom.py", """
                \uFEFFdef test_bom_first():
                    assert True

                from veridger_sdk import veridger_case

                @veridger_case(test_ref=r"raw.string.key", tags=[r"raw-tag"])
                def test_raw():
                    pass

                @veridger_case(test_ref=\"""triple.key\""")
                def test_triple():
                    pass

                @veridger_case(test_ref="concat." "second_part")
                def test_concat():
                    pass

                @veridger_case(test_ref=("paren." "concat"))
                def test_paren():
                    pass

                @veridger_case(test_ref=r\"""raw.triple\""", tags="solo-tag")
                def test_raw_triple():
                    pass

                @veridger_case(test_ref=\"""esc.\\u0061\\\\x\""", title=r'raw\\nquote')
                def test_esc_triple():
                    pass
                """);
        Path pyOut = tmp.resolve("py-edge.ndjson");
        assertThat(run(cli, new RecordingOutput(), "tests-scan", pyBom.toString(),
                "--root=" + tmp.resolve("py-edge"), "--out=" + pyOut).exitCode()).isZero();
        List<CaseLine> pyCases = parseManifest(pyOut).stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
        assertThat(pyCases).extracting(c -> c.testRef().value()).containsExactlyInAnyOrder(
                "test_bom.test_bom_first",
                "raw.string.key",
                "triple.key",
                "concat.second_part",
                "paren.concat",
                "raw.triple",
                "esc.a\\x");
        assertThat(pyCases.stream().filter(c -> "raw.triple".equals(c.testRef().value())).findFirst().orElseThrow()
                .tags()).containsExactly("solo-tag");
        assertThat(pyCases.stream().filter(c -> "raw.string.key".equals(c.testRef().value())).findFirst().orElseThrow()
                .tags()).containsExactly("raw-tag");

        // Missing --root, missing --out parent, and directory --oidc-token-file are refused as USAGE
        assertThat(run(cli, new RecordingOutput(), "tests-scan", pyBom.toString(),
                "--root=" + tmp.resolve("missing-root")).exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(cli, new RecordingOutput(), "tests-scan", pyBom.toString(),
                "--out=" + tmp.resolve("missing-parent").resolve("out.ndjson")).code())
                .contains(ErrorCode.TESTS_OUT_INVALID);
        assertThat(run(cli, new RecordingOutput(), "tests-scan", pyBom.toString(),
                "--ci", "--project=P", "--oidc", "--url=https://example.test",
                "--oidc-token-file=" + tmp.resolve("py-edge")).exitCode()).isEqualTo(ExitStatus.USAGE.code());

        // Java array and nested type parameters match JUnitKeyBuilder
        Path javaParams = write("java-edge/ParamParityTest.java", """
                package acme;
                import org.junit.jupiter.params.ParameterizedTest;
                class ParamParityTest {
                    @ParameterizedTest
                    void handlesArraysAndNested(String[] labels, int[][] matrix, byte[] raw,
                            java.util.Map.Entry<String, Integer> entry) {}
                }
                """);
        Path javaOut = tmp.resolve("java-edge.ndjson");
        assertThat(run(cli, new RecordingOutput(), "tests-scan", javaParams.toString(),
                "--out=" + javaOut).exitCode()).isZero();
        CaseLine javaCase = parseManifest(javaOut).stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).findFirst().orElseThrow();
        assertThat(javaCase.testRef().value())
                .isEqualTo("acme.ParamParityTest.handlesArraysAndNested(String[], int[][], byte[], Entry)");
    }

    @Test
    @DisplayName("TSCAN-11 Covers --ci --out combined flow, invalid UTF-8, outside-root path fallback, and lexical EOF/comment boundaries")
    void ciWithOutInvalidUtf8AndScannerLexicalBoundaries(Cli cli) throws Exception {
        // 1. --ci combined with --out persists the manifest and uploads the same bytes
        Path ciSrc = write("ci-out-src/test_combo.py", "def test_combo_case():\n    assert True\n");
        Path ciOutFile = tmp.resolve("ci-persisted.ndjson");
        String token = "ci-combo-token";
        String ticket = "ci-combo-ticket.sig";
        String ingestId = UUID.randomUUID().toString();
        ByteArrayOutputStream uploadedBytes = new ByteArrayOutputStream();
        List<String> seenPaths = new ArrayList<>();
        long[] declaredSize = { 0L };
        String[] declaredSha = { "" };
        String[] declaredFormat = { "" };
        try (TransferTestServer server = TransferTestServer.start(req -> handleCiSync(
                req, mapper, token, ticket, ingestId, declaredSize, declaredSha, declaredFormat, uploadedBytes, seenPaths))) {
            String prev = System.getProperty(CiUploadClient.CI_TOKEN_PROP);
            System.setProperty(CiUploadClient.CI_TOKEN_PROP, token);
            try {
                RecordingOutput out = new RecordingOutput();
                Outcome outcome = run(cli, out, "tests-scan", ciSrc.toString(),
                        "--root=" + tmp.resolve("ci-out-src"),
                        "--out=" + ciOutFile,
                        "--ci", "--project=DEMO", "--milestone=1.0.0", "--url=" + server.url(), "--operation-key=scan-run-1");
                assertThat(outcome.exitCode()).isZero();
                assertThat(declaredFormat[0]).isEqualTo("MANIFEST_NDJSON");
                assertThat(ciOutFile).isRegularFile();
                assertThat(uploadedBytes.toByteArray()).isEqualTo(Files.readAllBytes(ciOutFile));
            } finally {
                if (prev == null) {
                    System.clearProperty(CiUploadClient.CI_TOKEN_PROP);
                } else {
                    System.setProperty(CiUploadClient.CI_TOKEN_PROP, prev);
                }
            }
        }

        // 2. A source that is not UTF-8 text is refused by its discoverer
        Path badUtf8 = tmp.resolve("bad-utf8/test_broken.py");
        Files.createDirectories(badUtf8.getParent());
        Files.write(badUtf8, new byte[] { (byte) 0xFF, (byte) 0xFE, (byte) 0x80 });
        assertThat(run(cli, new RecordingOutput(), "tests-scan", badUtf8.toString()).code())
                .contains(ErrorCode.TESTS_DISCOVERY_FAILED);

        // 3. Explicit input file outside --root falls back to filename
        Path outsideRoot = tmp.resolve("other-root");
        Files.createDirectories(outsideRoot);
        Path outsideFile = write("separate/test_outside.py", "def test_outside_case():\n    pass\n");
        Path outsideOut = tmp.resolve("outside.ndjson");
        assertThat(run(cli, new RecordingOutput(), "tests-scan", outsideFile.toString(),
                "--root=" + outsideRoot, "--out=" + outsideOut).exitCode()).isZero();
        CaseLine outsideCase = parseManifest(outsideOut).stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).findFirst().orElseThrow();
        assertThat(outsideCase.path()).isEqualTo("test_outside.py");

        // 4. Path guard boundaries: NUL byte, single-char path, non-letter colon, drive-relative, root-only --out
        assertThat(run(cli, new RecordingOutput(), "tests-scan", "bad\0path.py").code())
                .contains(ErrorCode.TESTS_NO_FILES);
        assertThat(run(cli, new RecordingOutput(), "tests-scan", "x").code())
                .contains(ErrorCode.TESTS_NO_FILES);
        assertThat(run(cli, new RecordingOutput(), "tests-scan", "1:notdrive.py").code())
                .contains(ErrorCode.TESTS_NO_FILES);
        assertThat(run(cli, new RecordingOutput(), "tests-scan", "C:rel.py").code())
                .contains(ErrorCode.TESTS_NO_FILES);
        assertThat(run(cli, new RecordingOutput(), "tests-scan", "C:").code())
                .contains(ErrorCode.TESTS_NO_FILES);
        assertThat(run(cli, new RecordingOutput(), "tests-scan", outsideFile.toString(),
                "--out=" + tmp.getRoot()).code())
                .contains(ErrorCode.TESTS_OUT_INVALID);

        // 6. A source that Python cannot parse (an invalid escape) is refused with the file and the line, not guessed at
        Path pyEsc = write("py-esc2/test_esc2.py", """
                from veridger_sdk import veridger_case
                @veridger_case(test_ref="bad.\\uZZZZ", title="short")
                def test_bad_unicode():
                    pass
                """);
        Outcome pyEscRefused = run(cli, new RecordingOutput(), "tests-scan", pyEsc.toString(),
                "--root=" + tmp.resolve("py-esc2"), "--out=" + tmp.resolve("py-esc2.ndjson"));
        assertThat(pyEscRefused.code()).contains(ErrorCode.TESTS_DISCOVERY_FAILED);
        assertThat(tmp.resolve("py-esc2.ndjson")).doesNotExist();

        // 7. Java syntax boundaries: generic class header, semicolon abstract/interface method, annotated param
        Path javaLex = write("java-lex2/GenericContractTest.java", """
                package acme;
                import org.junit.jupiter.api.Test;
                import org.junit.jupiter.params.ParameterizedTest;
                abstract class GenericContractTest<T extends Comparable<T>> {
                    @Test
                    abstract void contractOnly();

                    @ParameterizedTest
                    void annotatedParam(@SuppressWarnings("rawtypes") String[] items) {}
                }
                """);
        Path javaLexOut = tmp.resolve("java-lex2.ndjson");
        assertThat(run(cli, new RecordingOutput(), "tests-scan", javaLex.toString(),
                "--out=" + javaLexOut).exitCode()).isZero();
        List<CaseLine> javaLexCases = parseManifest(javaLexOut).stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
        assertThat(javaLexCases).extracting(c -> c.testRef().value())
                .containsExactly(
                        "acme.GenericContractTest.contractOnly()",
                        "acme.GenericContractTest.annotatedParam(String[])");
    }

    @Test
    @DisplayName("TSCAN-12 Extracts Javadoc/JSDoc/Python docstring purpose and full QA metadata; TSCAN-KIND the kind is the declared one, else the kind map's, and a bad or missing map refuses the scan")
    void extractsDocCommentPurposeQaMetadataAndKindMap(Cli cli) throws Exception {
        Path repo = tmp.resolve("v17-repo");
        write("v17-repo/src/test/java/org/example/SecurityOrderTest.java", """
                package org.example;

                import org.junit.jupiter.api.DisplayName;
                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;

                class SecurityOrderTest {
                    /**
                     * Verifies PRJ-S-0010 order rejection for unsigned requests.
                     *
                     * @param ignored block tag stops extraction
                     */
                    @Test
                    @DisplayName("Rejects unsigned order")
                    void rejectsUnsigned() {}

                    @Test
                    @VeridgerCase(
                        kind = "E2E",
                        testRef = "orders::full-qa",
                        title = "Full QA metadata for PRJ-I-0020",
                        purpose = "Ensures PRJ-S-0010 checkout works end-to-end",
                        preconditions = "Seeded catalog and logged-in buyer",
                        steps = "1. Add item\\n2. Submit checkout",
                        expectedResult = "Order confirmed with receipt",
                        priority = "P1",
                        tags = {"checkout"}
                    )
                    void fullQaMetadata() {}
                }
                """);
        write("v17-repo/tests/cart.test.ts", """
                import { it } from 'vitest';
                import { veridgerCase } from './veridger-sdk.js';

                /**
                 * Confirms PRJ-S-0011 cart subtotal rounds half-up.
                 */
                it('rounds subtotal', () => {});

                it('explicit meta', veridgerCase({
                  kind: 'INT',
                  testRef: 'cart::explicit',
                  title: 'Explicit cart metadata',
                  purpose: 'Validates PRJ-S-0012 tax line',
                  preconditions: 'Tax table loaded',
                  steps: 'Calculate cart total',
                  expectedResult: 'Tax matches table',
                  priority: 'P2',
                  tags: ['tax']
                }, () => {}));
                """);
        write("v17-repo/tests/test_py_qa.py", """
                import pytest
                from veridger_sdk import veridger_case

                def test_doc_purpose():
                    \"""Checks PRJ-S-0013 idempotent retry.\"""
                    assert True

                @pytest.mark.skipif(condition=True, reason="env gated")
                @veridger_case(
                    kind="CLI",
                    test_ref="py::full-qa",
                    title="Python full QA case",
                    purpose="Covers PRJ-S-0014 CLI exit code",
                    preconditions="CLI binary built",
                    steps="Invoke command with bad flag",
                    expected_result="Returns usage error",
                    priority="P3",
                    tags=["smoke"]
                )
                def test_full_meta():
                    \"""Ignored because explicit purpose is set.\"""
                    pass
                """);

        // 1. With a map that leaves every path UNIT: a declared kind wins, otherwise UNIT
        Path inferredOut = tmp.resolve("v17-inferred.ndjson");
        assertThat(run(cli, new RecordingOutput(), "tests-scan", repo.toString(),
                "--root=" + repo, "--out=" + inferredOut).exitCode()).isZero();
        List<CaseLine> inferred = parseManifest(inferredOut).stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
        assertThat(inferred).hasSize(6);

        CaseLine javaDoc = inferred.stream()
                .filter(c -> "org.example.SecurityOrderTest.rejectsUnsigned()".equals(c.testRef().value()))
                .findFirst().orElseThrow();
        assertThat(javaDoc.caseKind()).isEqualTo("UNIT");
        assertThat(javaDoc.title()).isEqualTo("Rejects unsigned order");
        assertThat(javaDoc.purpose()).isEqualTo("Verifies PRJ-S-0010 order rejection for unsigned requests.");

        CaseLine javaFull = inferred.stream()
                .filter(c -> "orders::full-qa".equals(c.testRef().value())).findFirst().orElseThrow();
        assertThat(javaFull.caseKind()).isEqualTo("E2E");
        assertThat(javaFull.title()).isEqualTo("Full QA metadata for PRJ-I-0020");
        assertThat(javaFull.purpose()).isEqualTo("Ensures PRJ-S-0010 checkout works end-to-end");
        assertThat(javaFull.preconditions()).isEqualTo("Seeded catalog and logged-in buyer");
        assertThat(javaFull.steps()).isEqualTo("1. Add item\n2. Submit checkout");
        assertThat(javaFull.expectedResult()).isEqualTo("Order confirmed with receipt");
        assertThat(javaFull.priority()).isEqualTo(TestCasePriority.P1);
        assertThat(javaFull.tags()).containsExactly("checkout");

        CaseLine jsDoc = inferred.stream()
                .filter(c -> "rounds subtotal".equals(c.testRef().value())).findFirst().orElseThrow();
        assertThat(jsDoc.caseKind()).isEqualTo("UNIT");
        assertThat(jsDoc.purpose()).isEqualTo("Confirms PRJ-S-0011 cart subtotal rounds half-up.");

        CaseLine jsFull = inferred.stream()
                .filter(c -> "cart::explicit".equals(c.testRef().value())).findFirst().orElseThrow();
        assertThat(jsFull.caseKind()).isEqualTo("INT");
        assertThat(jsFull.purpose()).isEqualTo("Validates PRJ-S-0012 tax line");
        assertThat(jsFull.preconditions()).isEqualTo("Tax table loaded");
        assertThat(jsFull.steps()).isEqualTo("Calculate cart total");
        assertThat(jsFull.expectedResult()).isEqualTo("Tax matches table");
        assertThat(jsFull.priority()).isEqualTo(TestCasePriority.P2);

        CaseLine pyDoc = inferred.stream()
                .filter(c -> "tests.test_py_qa.test_doc_purpose".equals(c.testRef().value()))
                .findFirst().orElseThrow();
        assertThat(pyDoc.caseKind()).isEqualTo("UNIT");
        assertThat(pyDoc.purpose()).isEqualTo("Checks PRJ-S-0013 idempotent retry.");

        CaseLine pyFull = inferred.stream()
                .filter(c -> "py::full-qa".equals(c.testRef().value())).findFirst().orElseThrow();
        assertThat(pyFull.caseKind()).isEqualTo("CLI");
        assertThat(pyFull.disabled()).isTrue();
        assertThat(pyFull.purpose()).isEqualTo("Covers PRJ-S-0014 CLI exit code");
        assertThat(pyFull.preconditions()).isEqualTo("CLI binary built");
        assertThat(pyFull.steps()).isEqualTo("Invoke command with bad flag");
        assertThat(pyFull.expectedResult()).isEqualTo("Returns usage error");
        assertThat(pyFull.priority()).isEqualTo(TestCasePriority.P3);

        // 2. The kind map of the root gives the kind by path, while a declared kind still wins
        Files.writeString(repo.resolve(TestKindMap.FILE_NAME), "src/test/java/** = SMOKE\n** = UNIT\n",
                StandardCharsets.UTF_8);
        Path mappedOut = tmp.resolve("v17-kind-map.ndjson");
        assertThat(run(cli, new RecordingOutput(), "tests-scan", repo.toString(),
                "--root=" + repo, "--out=" + mappedOut).exitCode()).isZero();
        List<CaseLine> mapped = parseManifest(mappedOut).stream()
                .filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
        assertThat(mapped.stream()
                .filter(c -> "org.example.SecurityOrderTest.rejectsUnsigned()".equals(c.testRef().value()))
                .findFirst().orElseThrow().caseKind()).isEqualTo("SMOKE");
        assertThat(mapped.stream()
                .filter(c -> "rounds subtotal".equals(c.testRef().value()))
                .findFirst().orElseThrow().caseKind()).isEqualTo("UNIT");
        assertThat(mapped.stream()
                .filter(c -> "orders::full-qa".equals(c.testRef().value()))
                .findFirst().orElseThrow().caseKind()).isEqualTo("E2E");

        // 3. There is no --default-kind option; a map with a bad rule, or no map, refuses the scan and writes nothing
        assertThat(run(cli, new RecordingOutput(), "tests-scan", repo.toString(), "--root=" + repo,
                "--default-kind=SMOKE").exitCode()).isEqualTo(ExitStatus.USAGE.code());
        Files.writeString(repo.resolve(TestKindMap.FILE_NAME), "** = bad-lower\n", StandardCharsets.UTF_8);
        Path refusedOut = tmp.resolve("v17-refused.ndjson");
        Outcome badMap = run(cli, new RecordingOutput(), "tests-scan", repo.toString(), "--root=" + repo,
                "--out=" + refusedOut);
        assertThat(badMap.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(badMap.code()).contains(ErrorCode.TESTS_KIND_MAP_INVALID);
        Files.delete(repo.resolve(TestKindMap.FILE_NAME));
        Outcome noMap = cli.run(tmp.resolve("secrets"), null, new RecordingOutput(), "tests-scan", repo.toString(),
                "--root=" + repo, "--out=" + refusedOut);
        assertThat(noMap.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(noMap.code()).contains(ErrorCode.TESTS_KIND_MAP_INVALID);
        assertThat(refusedOut).doesNotExist();
    }
}
