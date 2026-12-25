// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.support.CliExtension;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.testformat.TestNdjsonReader;
import org.veridger.testformat.TestRecord.TestLine;
import org.veridger.testing.DirectoryLinks;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code tests-migrate} on the real wiring of the command line tool: sources as Veridger 17 left them are planned and changed, and
 * {@code tests-scan} reads the result.
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class TestsMigrateCommandTest {

    private static final String JAVA_PATH = "app/src/test/java/org/shop/CartTest.java";
    private static final String JAVA = """
            package org.shop;

            import org.junit.jupiter.api.Nested;
            import org.junit.jupiter.api.Test;
            import org.veridger.adapter.junit5.VeridgerCase;

            /** The cart. */
            @VeridgerCase(priority = "P1", tags = {"cart"})
            class CartTest {

                private static final String REF = "cart::";

                @Test
                @VeridgerCase(testRef = REF + "adds", title = "Adds an item",
                        tags = "smoke")
                void adds() { }

                @Test
                void removes(java.util.List<String> items) { }

                @Nested
                class WhenEmpty {
                    @Test
                    @VeridgerCase
                    void hasNoTotal() { }
                }
            }
            """;
    private static final String JAVA_MIGRATED = """
            package org.shop;

            import org.junit.jupiter.api.Nested;
            import org.junit.jupiter.api.Test;
            import org.veridger.adapter.junit5.VeridgerCase;
            import org.veridger.adapter.junit5.VeridgerKind;

            /** The cart. */
            @VeridgerKind("UNIT")
            class CartTest {

                private static final String REF = "cart::";

                @Test
                @VeridgerCase("SHOP-TC-UNIT-0001")
                void adds() { }

                @VeridgerCase("SHOP-TC-UNIT-0002")
                @Test
                void removes(java.util.List<String> items) { }

                @Nested
                class WhenEmpty {
                    @Test
                    @VeridgerCase("SHOP-TC-UNIT-0003")
                    void hasNoTotal() { }
                }
            }
            """;

    private static final String JS_PATH = "front/cart.test.js";
    private static final String JS = """
            // the cart
            'use strict';

            const { describe, it } = require('vitest');
            const { veridgerCase } = require('../sdk/veridger-sdk.js'); // links

            describe('Cart', veridgerCase({ tags: ['web'] }, () => {
              it('adds an item', veridgerCase({
                kind: 'UI',
                testRef: 'web::adds'
              }, () => {}));
              it('removes an item', veridgerCase({ kind: 'UI' }, async () => {}), 1000);
            }));
            """;
    private static final String JS_MIGRATED = """
            // the cart
            'use strict';

            const { describe, it } = require('vitest');
            const { veridgerCase, veridgerKind } = require('../sdk/veridger-sdk.js'); // links

            veridgerKind('UI');

            describe('Cart', () => {
              it('adds an item', veridgerCase('SHOP-TC-UI-0001', () => {}));
              it('removes an item', veridgerCase('SHOP-TC-UI-0002', async () => {}), 1000);
            });
            """;

    private static final String TS_PATH = "front/total.test.ts";
    private static final String TS = """
            import { test } from 'vitest';

            test('sums up', () => {});
            """;
    private static final String TS_MIGRATED = """
            import { test } from 'vitest';
            import { veridgerCase, veridgerKind } from '../sdk/veridger-sdk.js';

            veridgerKind('INT');

            test('sums up', veridgerCase('SHOP-TC-INT-0001', () => {}));
            """;

    private static final String PYTHON_CLASS_PATH = "tests/test_checkout.py";
    private static final String PYTHON_CLASS = """
            from veridger_sdk import veridger_case


            @veridger_case(kind="E2E", tags=["slow"])
            class TestCheckout:
                @veridger_case(
                    test_ref="checkout::pays",
                )
                def test_pays(self):
                    pass

                def test_ships(self):
                    pass
            """;
    private static final String PYTHON_CLASS_MIGRATED = """
            from veridger_sdk import veridger_case, veridger_kind


            @veridger_kind("E2E")
            class TestCheckout:
                @veridger_case("SHOP-TC-E2E-0001")
                def test_pays(self):
                    pass

                @veridger_case("SHOP-TC-E2E-0002")
                def test_ships(self):
                    pass
            """;

    private static final String PYTHON_MODULE_PATH = "tests/test_prices.py";
    private static final String PYTHON_MODULE = """
            \"""The prices.\"""
            import pytest

            pytestmark = pytest.mark.prices


            def test_rounds():
                pass


            class TestVat:
                def test_adds(self):
                    pass
            """;
    private static final String PYTHON_MODULE_MIGRATED = """
            \"""The prices.\"""
            import pytest
            from veridger_sdk import veridger_case, veridger_kind

            pytestmark = [veridger_kind("INT"), pytest.mark.prices]


            @veridger_case("SHOP-TC-INT-0002")
            def test_rounds():
                pass


            class TestVat:
                @veridger_case("SHOP-TC-INT-0003")
                def test_adds(self):
                    pass
            """;

    private static final String CASES = cases(
            "SHOP-TC-UNIT-0001", "cart::adds",
            "SHOP-TC-UNIT-0002", "org.shop.CartTest.removes(List)",
            "SHOP-TC-UNIT-0003", "org.shop.CartTest$WhenEmpty.hasNoTotal()",
            "SHOP-TC-UI-0001", "web::adds",
            "SHOP-TC-UI-0002", "Cart removes an item",
            "SHOP-TC-INT-0001", "sums up",
            "SHOP-TC-E2E-0001", "checkout::pays",
            "SHOP-TC-E2E-0002", "tests.test_checkout.TestCheckout.test_ships",
            "SHOP-TC-INT-0002", "tests.test_prices.test_rounds",
            "SHOP-TC-INT-0003", "tests.test_prices.TestVat.test_adds");

    private static final String KINDS = """
            # by folder
            **/src/test/** = UNIT
            front/** = INT
            tests/** = INT
            """;

    @TempDir
    Path tmp;

    private final JsonMapper mapper = JsonMapper.builder().build();
    private Path repo;

    @BeforeEach
    void repo() throws IOException {
        repo = Files.createDirectories(tmp.resolve("repo"));
    }

    private static String cases(String... numbersAndRefs) {
        List<String> cases = new ArrayList<>();
        for (int i = 0; i < numbersAndRefs.length; i += 2) {
            cases.add("{\"case_id\":\"" + numbersAndRefs[i] + "\",\"test_ref\":\"" + numbersAndRefs[i + 1] + "\"}");
        }
        return "{\"format\":\"veridger-migrate-cases\",\"format_version\":1,\"project_id\":\"shop\",\"cases\":["
                + String.join(",", cases) + "]}";
    }

    private Path write(String relativePath, String content) throws IOException {
        Path file = tmp.resolve(relativePath);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    /** The sources of a project of Veridger 17 in three languages. */
    private void writeProject() throws IOException {
        write("repo/" + TestKindRules.FILE_NAME, KINDS);
        write("repo/sdk/veridger-sdk.js", "");
        write("repo/" + JAVA_PATH, JAVA);
        write("repo/" + JS_PATH, JS);
        write("repo/" + TS_PATH, TS);
        write("repo/" + PYTHON_CLASS_PATH, PYTHON_CLASS);
        write("repo/" + PYTHON_MODULE_PATH, PYTHON_MODULE);
    }

    private Map<String, String> sources() throws IOException {
        Map<String, String> sources = new TreeMap<>();
        try (Stream<Path> files = Files.walk(repo)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                sources.put(repo.relativize(file).toString().replace('\\', '/'), Files.readString(file, StandardCharsets.UTF_8));
            }
        }
        return sources;
    }

    private static Outcome run(OpenCli program, RecordingOutput output, String... args) {
        List<String> all = new ArrayList<>(List.of("tests-migrate"));
        all.addAll(List.of(args));
        return program.run(output, all.toArray(String[]::new));
    }

    private JsonNode plan(OpenCli program, Path out, String... options) {
        List<String> args = new ArrayList<>(List.of("plan", repo.toString(), "--root=" + repo, "--out=" + out));
        args.addAll(List.of(options));
        RecordingOutput output = new RecordingOutput();
        assertThat(run(program, output, args.toArray(String[]::new)).exitCode()).isZero();
        return mapper.readTree(output.info());
    }

    private JsonNode apply(OpenCli program, Path plan) {
        RecordingOutput output = new RecordingOutput();
        assertThat(run(program, output, "apply", plan.toString(), "--root=" + repo).exitCode()).isZero();
        return mapper.readTree(output.info());
    }

    /** What tests-scan reads in the sources now, as {@code <number> <name>}, or {@code <kind> <name>} for a test without one. */
    private List<String> scan(OpenCli program) throws IOException {
        Path out = Files.createTempDirectory(tmp, "scan").resolve("manifest.ndjson");
        assertThat(program.run(new RecordingOutput(), "tests-scan", repo.toString(), "--root=" + repo,
                "--suite=shop", "--out=" + out).exitCode()).isZero();
        List<String> tests = new ArrayList<>();
        TestNdjsonReader.read(new ByteArrayInputStream(Files.readAllBytes(out)), found -> {
            if (found instanceof TestLine test) {
                tests.add((test.caseIds().isEmpty() ? test.caseKind() : String.join(",", test.caseIds())) + " " + test.name());
            }
        });
        return tests;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9734")
    @Test
    @DisplayName("sources with the markers of version 17 in three languages are planned without a change, applied, and then read by "
            + "tests-scan with every kind and number; a second apply and a second plan change nothing")
    void movesThreeLanguages(OpenCli program) throws Exception {
        writeProject();
        Map<String, String> before = sources();
        Path cases = write("cases.json", CASES);
        Path plan = tmp.resolve("plan.json");

        JsonNode planned = plan(program, plan, "--cases=" + cases, "--js-sdk=" + repo.resolve("sdk/veridger-sdk.js"));

        assertThat(sources()).as("a plan changes no source").isEqualTo(before);
        assertThat(planned.path("tests").asInt()).isEqualTo(10);
        assertThat(planned.path("paired").asInt()).isEqualTo(10);
        assertThat(planned.path("filesToChange").asInt()).isEqualTo(5);
        assertThat(planned.path("oldMarkersLeft").asInt()).isZero();
        assertThat(planned.has("renumber")).isFalse();

        JsonNode applied = apply(program, plan);

        assertThat(applied.path("changed").asInt()).isEqualTo(5);
        assertThat(applied.path("obsoleteFile").asString()).isEqualTo(TestKindRules.FILE_NAME);
        Map<String, String> after = sources();
        assertThat(after).containsEntry(JAVA_PATH, JAVA_MIGRATED).containsEntry(JS_PATH, JS_MIGRATED)
                .containsEntry(TS_PATH, TS_MIGRATED).containsEntry(PYTHON_CLASS_PATH, PYTHON_CLASS_MIGRATED)
                .containsEntry(PYTHON_MODULE_PATH, PYTHON_MODULE_MIGRATED);
        assertThat(scan(program)).containsExactlyInAnyOrder(
                "SHOP-TC-UNIT-0001 org.shop.CartTest.adds()", "SHOP-TC-UNIT-0002 org.shop.CartTest.removes(List)",
                "SHOP-TC-UNIT-0003 org.shop.CartTest$WhenEmpty.hasNoTotal()",
                "SHOP-TC-UI-0001 front/cart.test.js > Cart > adds an item",
                "SHOP-TC-UI-0002 front/cart.test.js > Cart > removes an item", "SHOP-TC-INT-0001 front/total.test.ts > sums up",
                "SHOP-TC-E2E-0001 tests.test_checkout.TestCheckout.test_pays",
                "SHOP-TC-E2E-0002 tests.test_checkout.TestCheckout.test_ships",
                "SHOP-TC-INT-0002 tests.test_prices.test_rounds", "SHOP-TC-INT-0003 tests.test_prices.TestVat.test_adds");

        JsonNode again = apply(program, plan);
        assertThat(again.path("changed").asInt()).isZero();
        assertThat(again.path("unchanged").asInt()).isEqualTo(5);
        JsonNode replanned = plan(program, tmp.resolve("plan-2.json"), "--cases=" + cases);
        assertThat(replanned.path("filesToChange").asInt()).isZero();
        assertThat(replanned.path("numbered").asInt()).isEqualTo(10);
        assertThat(replanned.path("casesWithoutTest").asInt()).isZero();
        assertThat(sources()).isEqualTo(after);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9735")
    @Test
    @DisplayName("without the test cases of the server the kinds are written and the old markers stay; a later plan with them goes on from there")
    void kindsFirst(OpenCli program) throws Exception {
        writeProject();
        Path kindsOnly = tmp.resolve("kinds.json");

        JsonNode planned = plan(program, kindsOnly, "--js-sdk=" + repo.resolve("sdk/veridger-sdk.js"));

        assertThat(planned.has("paired")).isFalse();
        assertThat(planned.path("undecidedKinds").asInt()).isZero();
        apply(program, kindsOnly);
        assertThat(sources().get(JAVA_PATH)).contains("@VeridgerKind(\"UNIT\")\n@VeridgerCase(priority = \"P1\"", "testRef = REF");

        Path cases = write("cases.json", CASES);
        Path numbers = tmp.resolve("numbers.json");
        plan(program, numbers, "--cases=" + cases);
        apply(program, numbers);
        assertThat(sources()).containsEntry(JAVA_PATH, JAVA_MIGRATED).containsEntry(JS_PATH, JS_MIGRATED)
                .containsEntry(TS_PATH, TS_MIGRATED.replace("{ veridgerCase, veridgerKind }", "{ veridgerKind, veridgerCase }"));
        assertThat(scan(program)).hasSize(10).allMatch(test -> test.startsWith("SHOP-TC-"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9736")
    @Test
    @DisplayName("an apply that stopped half way goes on when it runs again; a file edited after the plan stops it before any change")
    void resumesAndRefusesEditedFiles(OpenCli program) throws Exception {
        writeProject();
        Path cases = write("cases.json", CASES);
        Path plan = tmp.resolve("plan.json");
        plan(program, plan, "--cases=" + cases, "--js-sdk=" + repo.resolve("sdk/veridger-sdk.js"));
        write("repo/" + JAVA_PATH, JAVA_MIGRATED);
        write("repo/" + PYTHON_CLASS_PATH, PYTHON_CLASS + "# edited\n");
        Map<String, String> before = sources();

        Outcome refused = run(program, new RecordingOutput(), "apply", plan.toString(), "--root=" + repo);

        assertThat(refused.code()).contains(ClientErrorCode.TESTS_MIGRATE_CHANGED);
        assertThat(refused.refusal().orElseThrow().arguments()).containsExactly("- " + PYTHON_CLASS_PATH);
        assertThat(sources()).isEqualTo(before);

        write("repo/" + PYTHON_CLASS_PATH, PYTHON_CLASS);
        JsonNode applied = apply(program, plan);
        assertThat(applied.path("changed").asInt()).isEqualTo(4);
        assertThat(applied.path("unchanged").asInt()).isEqualTo(1);
        assertThat(scan(program)).hasSize(10).allMatch(test -> test.startsWith("SHOP-TC-"));
    }

    /** The text as an editor of Windows saves it: with a byte order mark and its line breaks. */
    private static String ofWindows(String text) {
        return "\uFEFF" + text.replace("\n", "\r\n");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9737")
    @Test
    @DisplayName("a byte order mark, line breaks of Windows and text beyond ASCII stay as they are, also before the places that change")
    void keepsEncodingAndLineBreaks(OpenCli program) throws Exception {
        write("repo/" + TestKindRules.FILE_NAME, "** = UNIT\n");
        write("repo/CartTest.java", ofWindows("""
                // 장바구니 🛒
                class CartTest {
                    @Test void adds() { }
                }
                """));
        write("repo/cart.test.js", ofWindows("""
                // 장바구니 🛒
                import { veridgerCase } from './veridger-sdk.js';
                test('🛒 담기', veridgerCase({ testRef: 'js' }, () => {}));
                """));
        write("repo/test_cart.py", ofWindows("""
                # 장바구니 🛒
                import os

                def test_adds():
                    assert "🛒"
                """));
        Path cases = write("cases.json", cases("SHOP-TC-UNIT-0001", "CartTest.adds()", "SHOP-TC-UNIT-0002", "js",
                "SHOP-TC-UNIT-0003", "test_cart.test_adds"));
        Path plan = tmp.resolve("plan.json");

        plan(program, plan, "--cases=" + cases);
        apply(program, plan);

        Map<String, String> after = sources();
        assertThat(after.get("CartTest.java")).isEqualTo(ofWindows("""
                // 장바구니 🛒
                import org.veridger.adapter.junit5.VeridgerCase;
                import org.veridger.adapter.junit5.VeridgerKind;

                @VeridgerKind("UNIT")
                class CartTest {
                    @VeridgerCase("SHOP-TC-UNIT-0001")
                    @Test void adds() { }
                }
                """));
        assertThat(after.get("cart.test.js")).isEqualTo(ofWindows("""
                // 장바구니 🛒
                import { veridgerCase, veridgerKind } from './veridger-sdk.js';

                veridgerKind('UNIT');
                test('🛒 담기', veridgerCase('SHOP-TC-UNIT-0002', () => {}));
                """));
        assertThat(after.get("test_cart.py")).isEqualTo(ofWindows("""
                # 장바구니 🛒
                import os
                from veridger_sdk import veridger_case, veridger_kind

                pytestmark = veridger_kind("UNIT")

                @veridger_case("SHOP-TC-UNIT-0003")
                def test_adds():
                    assert "🛒"
                """));
        assertThat(scan(program)).containsExactlyInAnyOrder("SHOP-TC-UNIT-0001 CartTest.adds()",
                "SHOP-TC-UNIT-0002 cart.test.js > 🛒 담기", "SHOP-TC-UNIT-0003 test_cart.test_adds");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9738")
    @Test
    @DisplayName("what is not certain stays as it is and is listed with its reason; numbers of another kind go into a list for the server")
    void listsWhatIsNotCertain(OpenCli program) throws Exception {
        writeUncertain();
        Path cases = write("cases.json", cases("SHOP-TC-UNIT-0001", "shared", "SHOP-TC-INT-0001", "wrong kind",
                "SHOP-TC-INT-0002", "MixedTest.a()", "SHOP-TC-UNIT-0002", "unit.test_rows.test_rows[1]",
                "SHOP-TC-UNIT-0003", "unit.test_rows.test_rows[2]", "SHOP-TC-UNIT-0004", "deleted long ago"));
        Path plan = tmp.resolve("plan.json");

        JsonNode planned = plan(program, plan, "--cases=" + cases, "--kind=unit/**=UNIT");

        JsonNode report = mapper.readTree(Files.readString(plan)).path("report");
        assertThat(report.path("undecided_kinds").valueStream().map(kind -> kind.path("name").asString() + ": "
                + kind.path("reason").asString())).containsExactlyInAnyOrder(
                "MixedTest: its tests have several kinds: INT, UNIT", "NoRuleTest: no rule gives its path a kind",
                "unit/bare.test.js: the file does not import veridger-sdk.js: name that file with --js-sdk");
        assertThat(report.path("unreadable_tests").valueStream().map(test -> test.path("name").asString()))
                .containsExactly("CartTest.adds()");
        assertThat(report.path("cases_with_several_tests").toString())
                .isEqualTo("[{\"case_id\":\"SHOP-TC-UNIT-0001\",\"tests\":[\"CartTest.one()\",\"CartTest.other()\"]}]");
        assertThat(report.path("tests_with_several_cases").toString()).isEqualTo("[{\"test\":\"unit.test_rows.test_rows\","
                + "\"path\":\"unit/test_rows.py\",\"case_ids\":[\"SHOP-TC-UNIT-0002\",\"SHOP-TC-UNIT-0003\"]}]");
        assertThat(report.path("tests_without_case").valueStream().map(test -> test.path("test").asString()))
                .containsExactlyInAnyOrder("CartTest.ships()", "NoRuleTest.a()", "MixedTest.b()", "unit/bare.test.js > bare");
        assertThat(report.path("cases_without_test").valueStream().map(one -> one.path("case_id").asString()))
                .containsExactly("SHOP-TC-UNIT-0004");
        Path renumber = tmp.resolve("plan-renumber.json");
        assertThat(planned.path("renumber").asString()).isEqualTo(renumber.toString());
        assertThat(mapper.readTree(Files.readString(renumber))).isEqualTo(mapper.readTree("""
                {"format":"veridger-migrate-renumber","format_version":1,"project_id":"shop",
                 "cases":[{"case_id":"SHOP-TC-INT-0001","kind":"UNIT"}]}"""));

        apply(program, plan);

        Map<String, String> after = sources();
        assertThat(after.get("unit/CartTest.java")).startsWith("""
                import org.veridger.adapter.junit5.VeridgerKind;

                @VeridgerKind("UNIT")
                class CartTest {
                """).contains("testRef = Refs.ADDS", "testRef = \"wrong kind\"")
                .doesNotContain("SHOP-TC");
        assertThat(after.get("unit/MixedTest.java")).doesNotContain("VeridgerKind", "SHOP-TC");
        assertThat(after.get("other/NoRuleTest.java")).doesNotContain("VeridgerKind");
        assertThat(after.get("unit/test_rows.py")).contains("pytestmark = veridger_kind(\"UNIT\")").doesNotContain("SHOP-TC");
        assertThat(after.get("unit/bare.test.js")).isEqualTo("test('bare', () => {});\n");
    }

    /** Sources that leave a kind or a number open, each for a reason of its own. */
    private void writeUncertain() throws IOException {
        write("repo/unit/CartTest.java", """
                class CartTest {
                    @Test @VeridgerCase(testRef = Refs.ADDS) void adds() { }
                    @Test @VeridgerCase(testRef = "shared") void one() { }
                    @Test @VeridgerCase(testRef = "shared") void other() { }
                    @Test @VeridgerCase(testRef = "wrong kind") void pays() { }
                    @Test @VeridgerCase(testRef = "never stored") void ships() { }
                }
                """);
        write("repo/unit/MixedTest.java", """
                class MixedTest {
                    @Test @VeridgerCase(kind = "INT") void a() { }
                    @Test void b() { }
                }
                """);
        write("repo/other/NoRuleTest.java", "class NoRuleTest { @Test void a() { } }\n");
        write("repo/unit/test_rows.py", """
                import pytest

                @pytest.mark.parametrize("x", [1, 2])
                def test_rows(x):
                    pass
                """);
        write("repo/unit/bare.test.js", "test('bare', () => {});\n");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9739")
    @Test
    @DisplayName("tests that classes inherit, inner classes, subtests, tests with rows, a qualified name of the SDK and a list of marks get "
            + "their kinds and numbers where tests-scan reads them")
    void movesTheOtherShapesOfTests(OpenCli program) throws Exception {
        write("repo/BaseTest.java", """
                abstract class BaseTest {
                    @Test void shared() { }
                }
                class OneTest extends BaseTest { }
                class TwoTest extends BaseTest { }
                """);
        write("repo/cart.test.mjs", """
                import test, { describe, it } from 'node:test';
                import * as sdk from './veridger-sdk.js';

                test('outer', async (t) => {
                  await t.test('inner', sdk.veridgerCase({ 'testRef': "inner" }, () => {}));
                });
                describe('rows', () => {
                  it.each([[1], [2]])('adds %d', (n) => {});
                });
                """);
        write("repo/test_cart.py", """
                import unittest, veridger_sdk
                pytestmark = [veridger_sdk.pytest.mark.slow]


                class Base:
                    @veridger_sdk.veridger_case(test_ref="base::adds")
                    def test_adds(self): pass


                class TestOne(Base):
                    class TestInner:
                        def test_inner(self): pass


                class Two(Base, unittest.TestCase): pass


                def test_function(): pass
                """);
        Path cases = write("cases.json", cases("SHOP-TC-UNIT-0001", "TwoTest.shared()", "SHOP-TC-UNIT-0002", "inner",
                "SHOP-TC-UNIT-0003", "rows adds %d", "SHOP-TC-UNIT-0004", "base::adds",
                "SHOP-TC-UNIT-0005", "test_cart.TestOne.TestInner.test_inner", "SHOP-TC-UNIT-0006", "test_cart.test_function"));
        Path plan = tmp.resolve("plan.json");

        assertThat(plan(program, plan, "--cases=" + cases, "--kind=**=UNIT").path("paired").asInt()).isEqualTo(6);
        apply(program, plan);

        assertThat(scan(program)).containsExactlyInAnyOrder("SHOP-TC-UNIT-0001 BaseTest.shared()",
                "SHOP-TC-UNIT-0002 cart.test.mjs > outer > inner", "SHOP-TC-UNIT-0003 cart.test.mjs > rows > adds %d",
                "SHOP-TC-UNIT-0004 test_cart.Base.test_adds", "SHOP-TC-UNIT-0005 test_cart.TestOne.TestInner.test_inner",
                "SHOP-TC-UNIT-0006 test_cart.test_function");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9740")
    @Test
    @DisplayName("a file that a link leads to is neither planned nor changed, and a plan cannot name a file outside the root")
    void followsNoLinks(OpenCli program) throws Exception {
        Path outside = Files.createDirectories(tmp.resolve("outside"));
        String source = "class LinkedTest { @Test void a() { } }\n";
        write("repo/sub/LinkedTest.java", source);
        write("outside/LinkedTest.java", source);
        Path plan = tmp.resolve("plan.json");
        plan(program, plan, "--kind=**=UNIT");
        Files.move(repo.resolve("sub"), tmp.resolve("moved"));
        DirectoryLinks.createDirectoryLink(repo.resolve("sub"), outside);

        Outcome refused = run(program, new RecordingOutput(), "apply", plan.toString(), "--root=" + repo);

        assertThat(refused.code()).contains(ClientErrorCode.TESTS_MIGRATE_CHANGED);
        assertThat(outside.resolve("LinkedTest.java")).hasContent(source);
        assertThat(run(program, new RecordingOutput(), "plan", repo.toString(), "--root=" + repo, "--kind=**=UNIT",
                "--out=" + tmp.resolve("linked.json")).code()).contains(ClientErrorCode.TESTS_NO_FILES);

        Path leading = write("leading.json", Files.readString(plan).replace("sub/LinkedTest.java", "../outside/LinkedTest.java"));
        assertThat(run(program, new RecordingOutput(), "apply", leading.toString(), "--root=" + repo).code())
                .contains(ClientErrorCode.TESTS_MIGRATE_OUTSIDE_ROOT);
        assertThat(outside.resolve("LinkedTest.java")).hasContent(source);

        // a step back over the link would lead to another file on a system that resolves the link first
        Path beside = write("repo/LinkedTest.java", source);
        Path back = write("back.json", Files.readString(plan).replace("sub/LinkedTest.java", "sub/../LinkedTest.java"));
        Outcome overLink = run(program, new RecordingOutput(), "apply", back.toString(), "--root=" + repo);
        assertThat(overLink.code()).contains(ClientErrorCode.TESTS_MIGRATE_OUTSIDE_ROOT);
        assertThat(overLink.refusal().orElseThrow().arguments()).containsExactly("sub/../LinkedTest.java", repo.toString());
        assertThat(beside).hasContent(source);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9741")
    @Test
    @DisplayName("a file of another step, a test case that is in the list twice and a rule without a kind are refused with the reason")
    void refusesFilesAndRulesThatSayNothing(OpenCli program) throws Exception {
        write("repo/ATest.java", "class ATest { @Test void a() { } }\n");
        Path cases = write("cases.json", CASES);
        Path twice = write("twice.json", cases("SHOP-TC-UNIT-0001", "a", "SHOP-TC-UNIT-0001", "b"));
        String[] plan = {"plan", repo.toString(), "--root=" + repo, "--out=" + tmp.resolve("plan.json"), ""};

        Outcome otherStep = run(program, new RecordingOutput(), "apply", cases.toString(), "--root=" + repo);
        assertThat(otherStep.code()).contains(ErrorCode.TESTS_MIGRATE_FILE_INVALID);
        assertThat(otherStep.refusal().orElseThrow().arguments().get(1)).contains("veridger-migrate-plan");
        plan[4] = "--cases=" + twice;
        assertThat(run(program, new RecordingOutput(), plan).code()).contains(ErrorCode.TESTS_MIGRATE_FILE_INVALID);
        plan[4] = "--kind=src/**";
        assertThat(run(program, new RecordingOutput(), plan).code()).contains(ClientErrorCode.TESTS_MIGRATE_KIND_INVALID);
        assertThat(tmp.resolve("plan.json")).doesNotExist();
    }
}
