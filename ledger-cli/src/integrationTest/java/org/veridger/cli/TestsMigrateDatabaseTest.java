// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.veridger.commandline.testing.ProgramStart.folderNeverMade;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.ProgramExtension.OpenProgram;
import org.veridger.cli.ProgramExtension.Program;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.files.FileKind;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.servertool.support.SharedLedger;
import org.veridger.servertool.support.TestLedgerDatabase;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code tests-migrate export} and {@code tests-migrate renumber} on a ledger whose test cases still have the test names of
 * Veridger 17, with the steps on the sources between them, which run without the database. The requests that are refused share one
 * ledger, which has to be as it was after each of them; a test that renumbers has a ledger of its own.
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, ProgramExtension.class, EnglishMessages.class })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TestsMigrateDatabaseTest {

    private static final String ADDS = "org.shop.CartTest.adds()";
    private static final String PAYS = "org.shop.CheckoutTest.pays()";

    @TempDir
    Path tmp;

    /** The ledger of the refused requests. */
    private final SharedLedger ledger;
    private final OpenCli refusing;

    private final JsonMapper mapper = JsonMapper.builder().build();
    private Path root;

    TestsMigrateDatabaseTest(Cli cli) {
        TestLedgerDatabase database = TestLedgerDatabase.migrated();
        refusing = upgradedProject(cli, database);
        ledger = new SharedLedger(database);
    }

    @AfterAll
    void close() {
        refusing.close();
        ledger.close();
    }

    @BeforeEach
    void folder() throws IOException {
        root = tmp.toRealPath();
    }

    @AfterEach
    void theLedgerIsAsItWas() {
        ledger.reset();
    }

    private static Cli onLedger(Cli cli, TestLedgerDatabase database) {
        return cli.withDatabase(database.dataSource()).asProcessUser("alice");
    }

    /**
     * A project with two unit cases, a case that never had a test name and a retired one, as an upgraded database holds them.
     *
     * @return the open program on that ledger
     */
    private static OpenCli upgradedProject(Cli cli, TestLedgerDatabase database) {
        OpenCli program = onLedger(cli, database).open(folderNeverMade(), null, new RecordingOutput(), "project-add",
                "shop", "SHOP", "Shop", "--attr=test_cases=Y");
        storedCase(database, 1, ADDS, "ACTIVE");
        storedCase(database, 2, PAYS, "ACTIVE");
        storedCase(database, 3, null, "ACTIVE");
        storedCase(database, 4, "org.shop.CartTest.gone()", "RETIRED");
        database.jdbc().sql("INSERT INTO test_case_seq (project_id, kind_code, next_no) VALUES ('shop', 'UNIT', 4)").update();
        database.jdbc().sql("UPDATE project SET next_tc_no = 4 WHERE id = 'shop'").update();
        return program;
    }

    private static void storedCase(TestLedgerDatabase database, int number, @Nullable String testRef, String state) {
        String id = "SHOP-TC-UNIT-000" + number;
        database.jdbc().sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, test_ref, "
                + "test_ref_hash, test_ref_key, state, version, created_by, created_at, updated_by, updated_at) "
                + "VALUES (:id, 'shop', 'UNIT', :no, :no, :id, 'Kept from Veridger 17', :ref, :hash, :key, :state, 0, "
                + "'user:owner', CURRENT_TIMESTAMP, 'user:owner', CURRENT_TIMESTAMP)")
                .param("id", id).param("no", number).param("ref", testRef)
                .param("hash", testRef == null ? null : "hash" + number).param("key", "key" + number).param("state", state)
                .update();
    }

    private Path export(OpenCli program, String file) {
        Path out = root.resolve(file);
        assertThat(program.run(new RecordingOutput(), "tests-migrate", "export", "--project=shop", "--out=" + out).exitCode())
                .isZero();
        return out;
    }

    private Path request(String... casesAndKinds) throws IOException {
        List<String> cases = new ArrayList<>();
        for (int i = 0; i < casesAndKinds.length; i += 2) {
            cases.add("{\"case_id\":\"" + casesAndKinds[i] + "\",\"kind\":\"" + casesAndKinds[i + 1] + "\"}");
        }
        return Files.writeString(root.resolve("request.json"), "{\"format\":\"veridger-migrate-renumber\",\"format_version\":1,"
                + "\"project_id\":\"shop\",\"cases\":[" + String.join(",", cases) + "]}", StandardCharsets.UTF_8);
    }

    private static Outcome renumber(OpenCli program, Path request, Path out) {
        return program.run(new RecordingOutput(), "tests-migrate", "renumber", request.toString(), "--out=" + out);
    }

    /** Every case with its state, and how many rows the history has: what a refused request must leave as it is. */
    private static List<String> ledger(JdbcClient jdbc) {
        return jdbc.sql("SELECT id || ' ' || state FROM test_case UNION ALL "
                + "SELECT 'history ' || COUNT(*) FROM history ORDER BY 1").query((row, _) -> row.getString(1)).list();
    }

    private void write(String path, String content) throws IOException {
        Path file = root.resolve("repo").resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9742")
    @Test
    @DisplayName("the exported file goes into plan and the request of plan into renumber as they are; the sources end up with the numbers "
            + "of their kinds, and only export and renumber are given a database")
    void theWholeMove(Cli cli, OpenProgram program) throws Exception {
        write("src/test/java/org/shop/CartTest.java", """
                package org.shop;

                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;

                class CartTest {
                    @Test
                    @VeridgerCase
                    void adds() { }
                }
                """);
        write("src/integrationTest/java/org/shop/CheckoutTest.java", """
                package org.shop;

                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;

                class CheckoutTest {
                    @Test
                    @VeridgerCase
                    void pays() { }
                }
                """);
        // each step is a start of its own: which of them gets a database is decided when the program starts
        Path secrets = root.resolve("secrets");
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated()) {
            upgradedProject(cli, database).close();
            Path repo = root.resolve("repo");
            RecordingOutput exported = new RecordingOutput();
            Path cases = root.resolve("cases.json");
            assertThat(onLedger(cli, database).run(secrets, null, exported, "tests-migrate", "export", "--project=shop",
                    "--out=" + cases).exitCode()).isZero();
            assertThat(mapper.readTree(exported.info())).isEqualTo(mapper.valueToTree(
                    Map.of("projectId", "shop", "cases", 2, "out", cases.toString())));
            assertThat(mapper.readTree(Files.readString(cases))).isEqualTo(mapper.readTree("""
                    {"format":"veridger-migrate-cases","format_version":1,"project_id":"shop","cases":[
                     {"case_id":"SHOP-TC-UNIT-0001","test_ref":"org.shop.CartTest.adds()"},
                     {"case_id":"SHOP-TC-UNIT-0002","test_ref":"org.shop.CheckoutTest.pays()"}]}"""));

            assertThat(new Program().run(secrets, new RecordingOutput(), plan(repo, cases, "plan.json")).exitCode()).isZero();
            Path renumbered = root.resolve("cases-2.json");
            assertThat(onLedger(cli, database).run(secrets, null, new RecordingOutput(), "tests-migrate", "renumber",
                    root.resolve("plan-renumber.json").toString(), "--out=" + renumbered).exitCode()).isZero();
            assertThat(program.client().run(new RecordingOutput(), plan(repo, renumbered, "plan-2.json")).exitCode()).isZero();
            assertThat(root.resolve("plan-2-renumber.json")).as("every number has the kind of its class now").doesNotExist();
            assertThat(new Program().run(secrets, new RecordingOutput(), "tests-migrate", "apply",
                    root.resolve("plan-2.json").toString(), "--root=" + repo).exitCode()).isZero();

            assertThat(repo.resolve("src/test/java/org/shop/CartTest.java")).content()
                    .contains("@VeridgerKind(\"UNIT\")", "@VeridgerCase(\"SHOP-TC-UNIT-0001\")");
            assertThat(repo.resolve("src/integrationTest/java/org/shop/CheckoutTest.java")).content()
                    .contains("@VeridgerKind(\"INT\")", "@VeridgerCase(\"SHOP-TC-INT-0001\")");
            assertThat(database.jdbc().sql("SELECT DISTINCT evidence_uri FROM history WHERE entity = 'TEST_CASE'")
                    .query(String.class).list()).as("who renumbered").containsExactly("cli:alice");
        }
    }

    private String[] plan(Path repo, Path cases, String out) {
        return new String[] { "tests-migrate", "plan", repo.toString(), "--root=" + repo, "--cases=" + cases,
                "--kind=src/test/**=UNIT", "--kind=src/integrationTest/**=INT", "--out=" + root.resolve(out) };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9743")
    @Test
    @DisplayName("a renumber whose result was lost is sent again: the case keeps the one new number, and the result is the same as an export")
    void aLostResult(Cli cli) throws Exception {
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated(); OpenCli program = upgradedProject(cli, database)) {
            Path request = request("SHOP-TC-UNIT-0002", "INT");
            Path lost = root.resolve("lost.json");
            assertThat(renumber(program, request, lost).exitCode()).isZero();
            Files.delete(lost);
            List<String> renumbered = ledger(database.jdbc());

            Path again = root.resolve("again.json");
            assertThat(renumber(program, request, again).exitCode()).isZero();

            assertThat(ledger(database.jdbc())).isEqualTo(renumbered).contains("SHOP-TC-INT-0001 ACTIVE", "SHOP-TC-UNIT-0002 RETIRED")
                    .noneMatch(row -> row.startsWith("SHOP-TC-INT-0002"));
            assertThat(again).hasSameTextualContentAs(export(program, "exported.json"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9744")
    @ParameterizedTest(name = "{0} {1}")
    @ValueSource(strings = { "SHOP-TC-UNIT-0099 INT", "SHOP-TC-UNIT-0004 INT", "SHOP-TC-UNIT-0001 NOKIND", "SHOP-TC-UNIT-0002 E2E" })
    @DisplayName("when one case of a request is refused (unknown, retired, without a known kind, listed twice), no case is renumbered "
            + "and no file is written")
    void aRefusedRequestChangesNothing(String refused) throws Exception {
        List<String> before = ledger(ledger.jdbc());
        String[] caseAndKind = refused.split(" ", 2);
        Path request = request("SHOP-TC-UNIT-0002", "INT", caseAndKind[0], caseAndKind[1]);
        Path out = root.resolve("cases-2.json");

        assertThat(renumber(refusing, request, out).code()).contains(ServerErrorCode.LEDGER_REFUSED);

        assertThat(ledger(ledger.jdbc())).isEqualTo(before);
        assertThat(out).doesNotExist();
        try (Stream<Path> files = Files.list(root)) {
            assertThat(files.map(file -> file.getFileName().toString())).containsExactly("request.json");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9919")
    @Test
    @DisplayName("a result file that exists or whose folder is missing, and a folder that takes no new file, stop renumber before a number changes")
    void aResultThatCannotBeWritten() throws Exception {
        List<String> before = ledger(ledger.jdbc());
        Path request = request("SHOP-TC-UNIT-0002", "INT");
        Path existing = Files.writeString(root.resolve("cases-2.json"), "mine");
        Path closed = Files.createDirectory(root.resolve("closed"));

        assertThat(renumber(refusing, request, existing).code()).contains(ErrorCode.TESTS_OUT_INVALID);
        assertThat(renumber(refusing, request, root.resolve("missing/cases-2.json")).code()).contains(ErrorCode.TESTS_OUT_INVALID);
        assertThat(existing).hasContent("mine");
        assertThat(ledger(ledger.jdbc())).isEqualTo(before);

        refuseNewFiles(closed);
        assumeFalse(Files.isWritable(closed), "this account writes into every folder");
        assertThat(renumber(refusing, request, closed.resolve("cases-2.json")).code()).contains(ErrorCode.TESTS_OUT_FAILED);
        assertThat(ledger(ledger.jdbc())).isEqualTo(before);
    }

    /** Takes the right to add a file to the folder from the account of the test. */
    private static void refuseNewFiles(Path folder) throws IOException {
        if (FileKind.of(folder) == FileKind.POSIX) {
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-xr-xr-x"));
            return;
        }
        AclFileAttributeView view = Files.getFileAttributeView(folder, AclFileAttributeView.class);
        List<AclEntry> acl = new ArrayList<>(view.getAcl());
        acl.addFirst(AclEntry.newBuilder().setType(AclEntryType.DENY).setPrincipal(view.getOwner())
                .setPermissions(AclEntryPermission.ADD_FILE).build());
        view.setAcl(acl);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9920")
    @Test
    @DisplayName("a project that does not exist, and a file of another step given to renumber, are refused without a result file")
    void refusedInput() {
        Path out = root.resolve("out.json");
        assertThat(refusing.run(new RecordingOutput(), "tests-migrate", "export", "--project=none", "--out=" + out).code())
                .contains(ServerErrorCode.LEDGER_REFUSED);
        assertThat(renumber(refusing, export(refusing, "cases.json"), out).code()).contains(ErrorCode.TESTS_MIGRATE_FILE_INVALID);
        assertThat(out).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9921")
    @ParameterizedTest
    @ValueSource(strings = { "export --project=shop --out=a.json --cases=b.json", "renumber a.json --out=b.json --project=shop",
            "plan . --out=a.json --project=shop", "apply a.json --out=b.json", "import a.json --out=b.json" })
    @DisplayName("an option of another step and a step that does not exist are refused")
    void optionsOfAnotherStep(String line, OpenProgram program) {
        String[] args = ("tests-migrate " + line).split(" ");
        assertThat(program.of(args).run(new RecordingOutput(), args).code()).contains(ErrorCode.INVALID_OPTION_VALUE);
    }
}
