// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.system.InstalledProduct;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.DirectoryLinks;
import tools.jackson.databind.JsonNode;

/**
 * The ledger learns of the tests of a project in the languages of that project: from the sources, which are only read, and from the
 * results of the runners with the adapters of the product. The tools of those languages, Node.js and Python with pytest, have to be
 * on this computer.
 */
@VeridgerKind("E2E")
@ShowsPurpose(Purpose.TEST_CASES)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(SharedInstallation.class)
class TestSourcesPurposeTest {

    private static final String SHOP = "sources";
    private static final String MILESTONE = "Spring";
    private static final List<String> TESTER = Stream.concat(Ledger.WORK.stream(),
            Stream.of("test_sync", "test_upload", "test_scope")).toList();
    /** Where the adapters of JavaScript and Python are, as their users get them. */
    private static final Path ADAPTERS = Path.of(System.getProperty("ledger.test.adapters"));
    @AutoClose
    private final Ledger ledger;
    private final Session agent;

    TestSourcesPurposeTest(InstalledProduct product) {
        ledger = Ledger.of(product);
        ledger.project(SHOP, Map.of("test_cases", "Y"));
        ledger.withoutChecks(SHOP);
        agent = ledger.hooked(SHOP, TESTER);
        agent.batch(List.of(Session.operation("milestone", Map.of("project_id", SHOP, "name", MILESTONE, "create", true)))).data();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0131")
    @Test
    @DisplayName("the installed command reads the numbers of Java, JavaScript and Python sources without running them, follows no "
            + "link out of the root and reads a source however large it is, and the cases show those tests")
    void casesTakenFromSourcesThatWereNeverRunShowTheirTests(@TempDir Path folder) throws IOException {
        Path root = Files.createDirectories(folder.toRealPath().resolve("project"));
        Path outside = Files.createDirectories(folder.toRealPath().resolve("outside"));
        String java = testCase();
        String script = testCase();
        String python = testCase();
        String large = testCase();
        String beyondTheLink = testCase();
        Files.writeString(root.resolve("CartTest.java"), javaSource("CartTest", java, ""), StandardCharsets.UTF_8);
        // more than the two mebibytes that a scan once left out
        Files.writeString(root.resolve("LargeTest.java"),
                javaSource("LargeTest", large, "// " + "x".repeat(3 << 20) + "\n"), StandardCharsets.UTF_8);
        Files.writeString(root.resolve("cart.test.js"), """
                require('node:fs').writeFileSync(__filename + '.ran', '');
                const { test } = require('node:test');
                const { veridgerKind, veridgerCase } = require('./veridger-sdk.js');
                veridgerKind('UNIT');
                test('subtracts the discount', veridgerCase('%s', () => {}));
                """.formatted(script), StandardCharsets.UTF_8);
        Files.writeString(root.resolve("test_cart.py"), """
                open(__file__ + ".ran", "w")
                from veridger_sdk import veridger_case, veridger_kind

                pytestmark = veridger_kind("UNIT")


                @veridger_case("%s")
                def test_subtracts_the_discount():
                    pass
                """.formatted(python), StandardCharsets.UTF_8);
        Files.writeString(outside.resolve("OutsideTest.java"), javaSource("OutsideTest", beyondTheLink, ""), StandardCharsets.UTF_8);
        DirectoryLinks.createDirectoryLink(root.resolve("linked"), outside);
        Path manifest = folder.resolve("manifest.ndjson");

        // one suite for the three languages of the project
        ledger.product().cli("tests-scan", root.toString(), "--root=" + root, "--suite=repo", "--out=" + manifest);
        files().upload("ledger_test_sync", "tests-sync", manifest, Map.of("milestone", MILESTONE));

        for (String number : List.of(java, script, python, large)) {
            assertThat(test(number).isObject()).as("the test of %s", number).isTrue();
        }
        assertThat(test(beyondTheLink).isObject()).as("a test that only a link leads to").isFalse();
        try (Stream<Path> written = Files.list(root)) {
            assertThat(written.filter(file -> file.toString().endsWith(".ran"))).as("what running a source would have left").isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0132")
    @Test
    @DisplayName("the reason of a failed test of JUnit, node:test and pytest, and of a Python file that does not load, is in the result "
            + "that the ledger keeps, with a ledger ID in it masked")
    void theReasonOfAFailedTestReachesTheLedger(@TempDir Path folder) throws Exception {
        Path root = folder.toRealPath();
        String record = agent.creates(Unit.TASK);

        String java = testCase();
        JUnitProject.Reports junit = new JUnitProject(ledger.product(), root).run("""
                import static org.junit.jupiter.api.Assertions.assertEquals;

                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;
                import org.veridger.adapter.junit5.VeridgerKind;

                @VeridgerKind("UNIT")
                class CartTest {
                    @Test @VeridgerCase("%s") void fails() { assertEquals(90, 100, "the discount of %s was not subtracted"); }
                }
                """.formatted(java, record));
        assertThat(reason(junit.manifest(), junit.results(), java)).contains("was not subtracted", "expected: <90> but was: <100>")
                .doesNotContain(record);

        String script = testCase();
        Path project = Files.createDirectories(root.resolve("js"));
        Path source = Files.writeString(project.resolve("cart.test.js"), """
                const assert = require('node:assert');
                const { test } = require('node:test');
                const { veridgerKind, veridgerCase } = require(%s);
                veridgerKind('UNIT');
                test('adds the tax once', veridgerCase('%s', () => assert.fail('the tax was added twice')));
                """.formatted(quoted(ADAPTERS.resolve("js").resolve("veridger-sdk.js")), script), StandardCharsets.UTF_8);
        Path scriptManifest = project.resolve("manifest.ndjson");
        Path scriptResults = project.resolve("results.ndjson");
        run(project, Map.of("VERIDGER_MANIFEST_OUT", scriptManifest.toString(), "VERIDGER_RESULTS_OUT", scriptResults.toString(),
                "VERIDGER_SUITE", "web"), "node", "--test",
                "--test-reporter=" + ADAPTERS.resolve("js").resolve("veridger-node-reporter.js").toUri(),
                "--test-reporter-destination=stdout", source.getFileName().toString());
        assertThat(reason(scriptManifest, scriptResults, script)).contains("the tax was added twice");

        String python = testCase();
        String unloaded = testCase();
        Path api = Files.createDirectories(root.resolve("py"));
        Files.writeString(api.resolve("test_coupon.py"), """
                from veridger_sdk import veridger_case, veridger_kind

                pytestmark = veridger_kind("UNIT")


                @veridger_case("%s")
                def test_counts_the_coupon_once():
                    assert 1 == 2, "the coupon was counted twice"
                """.formatted(python), StandardCharsets.UTF_8);
        Files.writeString(api.resolve("test_stock.py"), """
                import no_module_of_the_stock
                from veridger_sdk import veridger_case, veridger_kind

                pytestmark = veridger_kind("UNIT")


                @veridger_case("%s")
                def test_counts_the_stock():
                    pass
                """.formatted(unloaded), StandardCharsets.UTF_8);
        Path apiManifest = api.resolve("manifest.ndjson");
        Path apiResults = api.resolve("results.ndjson");
        run(api, Map.of("PYTHONPATH", ADAPTERS.resolve("pytest").toString(), "PYTHONDONTWRITEBYTECODE", "1"), python(api), "-m",
                "pytest", "-p", "veridger_pytest", "-p", "no:cacheprovider", "--rootdir=" + api, "--continue-on-collection-errors",
                "--veridger-manifest=" + apiManifest, "--veridger-results=" + apiResults, "--veridger-suite=api", ".");
        JsonNode results = results(apiManifest, apiResults);
        assertThat(message(results, python)).contains("the coupon was counted twice");
        assertThat(message(results, unloaded)).contains("no_module_of_the_stock");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0140")
    @Test
    @DisplayName("when the installed command cannot read the declarations of JavaScript and Python sources, its failure says what "
            + "the parser of each language found, and writes no manifest")
    void aRefusedScanSaysWhatEachDiscovererFound(@TempDir Path folder) throws IOException {
        Path root = Files.createDirectories(folder.toRealPath().resolve("project"));
        Files.writeString(root.resolve("cart.test.js"), """
                const { test } = require('node:test');
                const { veridgerKind, veridgerCase } = require('./veridger-sdk.js');
                veridgerKind('UNIT');
                test('has no callback', veridgerCase('SOURCES-TC-UNIT-0001'));
                """, StandardCharsets.UTF_8);
        Files.writeString(root.resolve("test_cart.py"), "def test_broken(:\n    pass\n", StandardCharsets.UTF_8);
        Path manifest = folder.resolve("manifest.ndjson");

        InstalledProduct.Ended scan = ledger.product().cliEnded("tests-scan", root.toString(), "--root=" + root,
                "--suite=repo", "--out=" + manifest);

        assertThat(scan.exit()).as(scan.log()).isNotZero();
        assertThat(scan.log()).contains("veridgerCase takes two arguments", "test_cart.py:1: Python cannot parse it");
        assertThat(manifest).doesNotExist();
    }

    private FileSteps files() {
        return new FileSteps(ledger.product(), agent, SHOP);
    }

    private String testCase() {
        return agent.does("ledger_test_case_save", Map.of("project_id", SHOP, "kind", "UNIT", "title", "The total is right",
                "purpose", "The customer pays what is owed", "milestones", List.of(MILESTONE), "reason", Session.REASON))
                .path("id").asString();
    }

    /** The test that checks the case, as the case shows it. */
    private JsonNode test(String number) {
        return agent.does("ledger_tests", Map.of("project", SHOP, "view", "case", "id", number)).path("test_case").path("test");
    }

    private String reason(Path manifest, Path results, String number) throws IOException {
        return message(results(manifest, results), number);
    }

    /** Sends both files of a run and answers the results that the ledger then shows of it. */
    private JsonNode results(Path manifest, Path results) throws IOException {
        files().upload("ledger_test_sync", "tests-sync", manifest, Map.of("milestone", MILESTONE));
        JsonNode run = files().upload("ledger_test_results", "tests-upload", results,
                Map.of("milestone", MILESTONE, "run_key", "run-" + UUID.randomUUID()));
        return agent.does("ledger_tests", Map.of("project", SHOP, "view", "run", "id", run.path("run_id").asString()));
    }

    private static String message(JsonNode run, String number) {
        return run.findParents("case_id").stream().filter(row -> number.equals(row.path("case_id").asString())).findFirst()
                .orElseThrow(() -> new AssertionError("no result of " + number + " in " + run)).path("message").asString("");
    }

    private static String javaSource(String name, String number, String body) {
        return """
                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;
                import org.veridger.adapter.junit5.VeridgerKind;

                @VeridgerKind("UNIT")
                class %s {
                    @Test @VeridgerCase("%s") void subtracts() { }
                %s}
                """.formatted(name, number, body);
    }

    private static String quoted(Path path) {
        return "'" + path.toString().replace('\\', '/') + "'";
    }

    /** The command of this computer that starts a Python with pytest. */
    private static String python(Path folder) throws IOException, InterruptedException {
        for (String command : List.of("python", "python3")) {
            if (ended(folder, Map.of(), command, "-c", "import pytest") == 0) {
                return command;
            }
        }
        throw new AssertionError("no python with pytest is on the PATH");
    }

    /** Runs tests of a user that fail, as they are meant to here: the runner ends with the exit code of failed tests. */
    private static void run(Path folder, Map<String, String> environment, String... command)
            throws IOException, InterruptedException {
        assertThat(ended(folder, environment, command)).as("the run of %s; it said:\n%s", String.join(" ", command),
                Files.readString(folder.resolve("run.txt"))).isOne();
    }

    private static int ended(Path folder, Map<String, String> environment, String... command)
            throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true)
                .redirectOutput(new File(folder.toFile(), "run.txt"));
        ChildEnvironment.putAll(builder.environment(), environment);
        // closing ends the program with everything that it started, also one that did not end in its time
        try (ChildProcesses programs = new ChildProcesses()) {
            Process process = programs.start(builder);
            process.getOutputStream().close();
            assertThat(process.waitFor(2, TimeUnit.MINUTES)).as("%s ended", command[0]).isTrue();
            return process.exitValue();
        }
    }
}
