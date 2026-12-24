// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.cli.support.CliExtension.folderNeverMade;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.CliExtension.Outcome;
import org.veridger.cli.support.EnglishMessages;
import org.veridger.cli.support.RecordingOutput;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.support.CliExtension.OpenCli;
import org.veridger.cli.support.SharedLedger;
import org.veridger.cli.support.TestLedgerDatabase;

/**
 * CLI-005 to CLI-009 and CLI-037: the owner commands {@code project-add}, {@code code-set}, {@code codes}, {@code grant},
 * {@code revoke} and {@code grants} on the real wiring: the real application context (the real services, repositories and
 * transaction manager; no mock) over a schema of its own in the PostgreSQL of the test PC that the real migrator built. The
 * tests read the tables the commands wrote ({@code TIMESTAMP} columns come back as {@link java.sql.Timestamp}, whose text form
 * the expiry assertions use).
 */
@VeridgerKind("INT")
@ExtendWith({ OutputCaptureExtension.class, CliExtension.class, EnglishMessages.class })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OwnerCommandsTest {

    private static final String USER = "alice";
    private static final String AUTHOR = "claude:e2e-author";
    private static final String OWNER = "user:owner";

    private static final String PROJECTS = "SELECT id, code, title, next_issue_no, next_spec_no, next_task_no, created_by FROM project ORDER BY id";
    private static final String CODES = "SELECT code_group, code, name_ko, name_en, description_ko, description_en, sort_order, "
            + "state, created_by FROM common_code WHERE code_group = 'ISSUE_CATEGORY' ORDER BY code";
    private static final String GRANTS = "SELECT id, author_id, project_id, grant_scope, granted_by, expires_at, revoked_at, note "
            + "FROM session_grant ORDER BY id";
    private static final String AUDIT = "SELECT actor, operation, subject, detail FROM owner_audit ORDER BY id";

    @TempDir
    Path tmp;

    /** One ledger for the tests, whose rows are put back after each. */
    private final SharedLedger database;
    /** The program for the lines beside the one that a test starts the application with. */
    private final OpenCli program;

    OwnerCommandsTest(Cli cli) {
        database = new SharedLedger(TestLedgerDatabase.migrated());
        program = cli.withDatabase(database.dataSource()).asProcessUser(USER)
                .open(folderNeverMade(), null, new RecordingOutput(), "grants");
    }

    @AfterEach
    void putTheRowsBack() {
        // the codes that the tests add stand in a table that is not empty at first; the new revision tells the open program
        database.jdbc().sql("DELETE FROM common_code WHERE code_group = 'ISSUE_CATEGORY' OR code IN ('dir_cli', 'kind_cli')")
                .update();
        database.jdbc().sql("UPDATE code_revision SET revision = revision + 1").update();
        database.reset();
    }

    @AfterAll
    void close() {
        program.close();
        database.close();
    }

    private Outcome run(Cli cli, RecordingOutput output, String... args) {
        return cli.withDatabase(database.dataSource()).asProcessUser(USER).run(tmp.resolve("secrets"), null, output, args);
    }

    private Outcome line(String... args) {
        return program.run(new RecordingOutput(), args);
    }

    private void addProject() {
        assertThat(line("project-add", "e2e", "E2E", "End-to-end test project").exitCode()).isZero();
    }

    private static String detailOfFirstRefusal(Outcome result) {
        return result.refusal().orElseThrow().arguments().getFirst();
    }

    /** The one row of the owner's audit trail, which the user of this process wrote. */
    private Map<String, @Nullable Object> onlyAuditRow(String operation, String subject) {
        List<Map<String, @Nullable Object>> audit = database.jdbc().sql(AUDIT).query().listOfRows();
        assertThat(audit).hasSize(1);
        assertThat(audit.getFirst().get("actor")).isEqualTo("cli:" + USER);
        assertThat(audit.getFirst().get("operation")).isEqualTo(operation);
        assertThat(audit.getFirst().get("subject")).isEqualTo(subject);
        return audit.getFirst();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9692")
    @Test
    @DisplayName("code-set with a value that only a constraint of the record refuses (a relation kind with the name of a structural link) is LEDGER_REFUSED naming VALIDATION_FAILED (exit 1): the constraints run in the commands too; nothing is stored, no audit row")
    void theConstraintsRunInTheCommands() {
        Outcome result = line("code-set", "RELATION_KIND", "issue_rule", "ko-name");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ErrorCode.LEDGER_REFUSED);
        assertThat(detailOfFirstRefusal(result)).startsWith("VALIDATION_FAILED");
        assertThat(database.jdbc().sql("SELECT COUNT(*) FROM common_code WHERE code = 'issue_rule'").query(Integer.class).single())
                .isZero();
        assertThat(database.jdbc().sql(AUDIT).query().listOfRows()).isEmpty();
    }

    // CLI-005 ------------------------------------------------------------------------------------------------

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9035")
    @Test
    @DisplayName("CLI-005 project-add <id> <code> <title> adds the project (counters 0, created_by user:owner), prints it and records PROJECT_ADDED with the actor cli:<user>")
    void addsAProject(Cli cli) {
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli, output, "project-add", "e2e", "E2E", "End-to-end test project");

        assertThat(result.exitCode()).isZero();
        assertThat(result.failure()).isNull();
        assertThat(output.info()).contains("e2e").contains("E2E").contains("End-to-end test project");
        List<Map<String, @Nullable Object>> projects = database.jdbc().sql(PROJECTS).query().listOfRows();
        assertThat(projects).hasSize(1);
        Map<String, @Nullable Object> project = projects.getFirst();
        assertThat(project.get("id")).isEqualTo("e2e");
        assertThat(project.get("code")).isEqualTo("E2E");
        assertThat(project.get("title")).isEqualTo("End-to-end test project");
        assertThat(((Number) Objects.requireNonNull(project.get("next_issue_no"))).longValue()).isZero();
        assertThat(((Number) Objects.requireNonNull(project.get("next_spec_no"))).longValue()).isZero();
        assertThat(((Number) Objects.requireNonNull(project.get("next_task_no"))).longValue()).isZero();
        assertThat(project.get("created_by")).isEqualTo(OWNER);
        assertThat(onlyAuditRow("PROJECT_ADDED", "e2e").get("detail")).isEqualTo("code=E2E");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9036")
    @Test
    @DisplayName("CLI-005 an invalid id, an invalid code or a title of 201 characters is LEDGER_REFUSED naming VALIDATION_FAILED (exit 1); nothing is stored, no audit row")
    void refusesInvalidProjects(Cli cli, CapturedOutput captured) {
        // the first is refused as the start of the application, whose report is what the owner reads
        Map<String, Outcome> refused = new LinkedHashMap<>();
        refused.put("invalid id", run(cli, new RecordingOutput(), "project-add", "bad id", "E2E", "title"));
        assertThat(captured.getAll()).contains("VALIDATION_FAILED");
        refused.put("invalid code", line("project-add", "e2e", "e2e-lower", "title"));
        refused.put("long title", line("project-add", "e2e", "E2E", "x".repeat(201)));
        refused.forEach((what, result) -> {
            assertThat(result.exitCode()).as(what).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(result.code()).contains(ErrorCode.LEDGER_REFUSED);
            assertThat(detailOfFirstRefusal(result)).startsWith("VALIDATION_FAILED");
        });
        assertThat(database.jdbc().sql(PROJECTS).query().listOfRows()).isEmpty();
        assertThat(database.jdbc().sql(AUDIT).query().listOfRows()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9037")
    @Test
    @DisplayName("CLI-005 a duplicate id or a duplicate code is LEDGER_REFUSED naming DUPLICATE_KEY (exit 1) and leaves one project and one audit row")
    void refusesDuplicateProjects() {
        addProject();

        Outcome sameId = line("project-add", "e2e", "OTHER", "Another");
        Outcome sameCode = line("project-add", "other", "E2E", "Another");

        for (Outcome result : List.of(sameId, sameCode)) {
            assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(result.code()).contains(ErrorCode.LEDGER_REFUSED);
            assertThat(detailOfFirstRefusal(result)).startsWith("DUPLICATE_KEY");
        }
        assertThat(database.jdbc().sql(PROJECTS).query().listOfRows()).hasSize(1);
        assertThat(database.jdbc().sql(AUDIT).query().listOfRows()).hasSize(1);
    }

    // CLI-006 / CLI-007 ---------------------------------------------------------------------------------------

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9038")
    @Test
    @DisplayName("CLI-006 code-set creates a code with English texts, sort order and --inactive (state INACTIVE), created_by user:owner, and records CODE_SET as cli:<user>; setting it again to the same thing changes nothing")
    void createsACode(Cli cli) {
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli, output, "code-set", "ISSUE_CATEGORY", "BUG", "ko-name", "ko-desc", "--name-en=English name",
                "--description-en=English description", "--sort=6", "--inactive");

        assertThat(result.exitCode()).isZero();
        assertThat(output.info()).contains("ISSUE_CATEGORY/BUG").contains("INACTIVE");
        List<Map<String, @Nullable Object>> codes = database.jdbc().sql(CODES).query().listOfRows();
        assertThat(codes).hasSize(1);
        Map<String, @Nullable Object> code = codes.getFirst();
        assertThat(code.get("name_ko")).isEqualTo("ko-name");
        assertThat(code.get("name_en")).isEqualTo("English name");
        assertThat(code.get("description_ko")).isEqualTo("ko-desc");
        assertThat(code.get("description_en")).isEqualTo("English description");
        assertThat(((Number) Objects.requireNonNull(code.get("sort_order"))).intValue()).isEqualTo(6);
        assertThat(code.get("state")).isEqualTo("INACTIVE");
        assertThat(code.get("created_by")).isEqualTo(OWNER);
        assertThat(onlyAuditRow("CODE_SET", "ISSUE_CATEGORY/BUG")).isNotEmpty();

        Outcome same = line("code-set", "ISSUE_CATEGORY", "BUG", "ko-name", "ko-desc", "--name-en=English name",
                "--description-en=English description", "--sort=6", "--inactive");

        assertThat(same.exitCode()).isZero();
        assertThat(database.jdbc().sql(AUDIT).query().listOfRows()).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9039")
    @Test
    @DisplayName("CLI-006 code-set updates an existing code: without --inactive it is ACTIVE again, without --sort it keeps its position, the English texts fall back to the Korean ones; the audit trail says changed")
    void updatesACode() {
        assertThat(line("code-set", "ISSUE_CATEGORY", "BUG", "ko-name", "--sort=6", "--inactive").exitCode()).isZero();

        Outcome result = line("code-set", "ISSUE_CATEGORY", "BUG", "new-ko-name", "new-desc");

        assertThat(result.exitCode()).isZero();
        Map<String, @Nullable Object> code = database.jdbc().sql(CODES).query().singleRow();
        assertThat(code.get("name_ko")).isEqualTo("new-ko-name");
        assertThat(code.get("name_en")).isEqualTo("new-ko-name");
        assertThat(code.get("description_en")).isEqualTo("new-desc");
        assertThat(code.get("state")).isEqualTo("ACTIVE");
        assertThat(((Number) Objects.requireNonNull(code.get("sort_order"))).intValue()).isEqualTo(6);
        assertThat(Objects.requireNonNull(database.jdbc().sql(AUDIT).query().listOfRows().getLast().get("detail")).toString()).startsWith("changed");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9040")
    @Test
    @DisplayName("CLI-006 special characters (quotes, a line break, a backslash, text that looks like a placeholder or like @CODES:..@) are stored exactly as given")
    void keepsSpecialCharacters() {
        String name = "say \"hi\" it's a back\\slash ${x} @CODES:ISSUE_CATEGORY@";
        String description = "line 1\nline 2 with 'single' and \"double\" quotes and @CODES:RELATION_KIND@";

        Outcome result = line("code-set", "ISSUE_CATEGORY", "QUOTE", name, description, "--name-en=" + name,
                "--description-en=" + description);

        assertThat(result.exitCode()).isZero();
        Map<String, @Nullable Object> code = database.jdbc().sql(CODES).query().singleRow();
        assertThat(code.get("name_ko")).isEqualTo(name);
        assertThat(code.get("name_en")).isEqualTo(name);
        assertThat(code.get("description_ko")).isEqualTo(description);
        assertThat(code.get("description_en")).isEqualTo(description);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9041")
    @Test
    @DisplayName("CLI-006 an unknown group, an invalid code and a name of 201 characters are LEDGER_REFUSED naming VALIDATION_FAILED (exit 1); nothing is stored")
    void refusesInvalidCodes() {
        for (String[] line : List.of(new String[] { "NO_SUCH_GROUP", "BUG", "n" }, new String[] { "ISSUE_CATEGORY", "1bad", "n" },
                new String[] { "ISSUE_CATEGORY", "BUG", "x".repeat(201) })) {
            Outcome result = line("code-set", line[0], line[1], line[2]);

            assertThat(result.exitCode()).as(String.join(" ", line)).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(detailOfFirstRefusal(result)).startsWith("VALIDATION_FAILED");
        }
        assertThat(database.jdbc().sql(CODES).query().listOfRows()).isEmpty();
        assertThat(database.jdbc().sql(AUDIT).query().listOfRows()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9042")
    @Test
    @DisplayName("CLI-007 codes [group] lists code, state, sort order and the names, for one group or for every group; an unknown group is refused")
    void listsCodes() {
        assertThat(line("code-set", "ISSUE_CATEGORY", "BUG", "ko-name", "--name-en=English name", "--sort=6", "--inactive")
                .exitCode()).isZero();
        RecordingOutput one = new RecordingOutput();
        RecordingOutput every = new RecordingOutput();

        Outcome group = program.run(one, "codes", "ISSUE_CATEGORY");
        Outcome all = program.run(every, "codes");

        assertThat(group.exitCode()).isZero();
        assertThat(one.info()).isEqualTo("ISSUE_CATEGORY BUG INACTIVE 6 ko-name / English name");
        assertThat(all.exitCode()).isZero();
        long stored = database.jdbc().sql("SELECT COUNT(*) FROM common_code").query(Long.class).single();
        assertThat(every.info().lines().count()).isEqualTo(stored);
        assertThat(every.info()).contains("ISSUE_CATEGORY BUG INACTIVE 6 ko-name / English name");
        Outcome unknown = line("codes", "NO_SUCH_GROUP");
        assertThat(unknown.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(detailOfFirstRefusal(unknown)).startsWith("VALIDATION_FAILED");
    }

    private static final String DIRECTION = "SELECT direction FROM common_code WHERE code_group = 'RELATION_KIND' AND code = 'dir_cli'";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9043")
    @Test
    @DisplayName("CLI-DIR-01 code-set --direction sets the direction of a relation kind (GIVEN or CANONICAL), an absent option keeps it, codes lists it for a relation kind; a value that is no direction and a direction on another group are refused (VALIDATION_FAILED, nothing stored)")
    void setsTheDirectionOfARelationKind() {
        assertThat(line("code-set", "RELATION_KIND", "dir_cli", "ko-name", "--direction=GIVEN").exitCode()).isZero();
        assertThat(database.jdbc().sql(DIRECTION).query().singleRow().get("direction")).isEqualTo("GIVEN");
        // without the option the direction stays
        assertThat(line("code-set", "RELATION_KIND", "dir_cli", "new-ko-name", "--sort=77").exitCode()).isZero();
        assertThat(database.jdbc().sql(DIRECTION).query().singleRow().get("direction")).isEqualTo("GIVEN");
        RecordingOutput listed = new RecordingOutput();
        assertThat(program.run(listed, "codes", "RELATION_KIND").exitCode()).isZero();
        assertThat(listed.info()).contains("RELATION_KIND dir_cli ACTIVE 77 new-ko-name / new-ko-name direction GIVEN")
                .contains("RELATION_KIND same_site ACTIVE 1 동일 위치 / Same location direction CANONICAL")
                .contains("RELATION_KIND caused_by ACTIVE 2 원인 관계 / Caused by direction GIVEN");
        assertThat(line("code-set", "RELATION_KIND", "dir_cli", "new-ko-name", "--direction=CANONICAL").exitCode())
                .isZero();
        assertThat(database.jdbc().sql(DIRECTION).query().singleRow().get("direction")).isEqualTo("CANONICAL");

        Outcome sideways = line("code-set", "RELATION_KIND", "dir_cli", "n", "--direction=SIDEWAYS");
        assertThat(sideways.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(detailOfFirstRefusal(sideways)).startsWith("VALIDATION_FAILED");
        Outcome category = line("code-set", "ISSUE_CATEGORY", "BUG", "n", "--direction=GIVEN");
        assertThat(category.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(detailOfFirstRefusal(category)).startsWith("VALIDATION_FAILED");
        assertThat(database.jdbc().sql(CODES).query().listOfRows()).isEmpty();
    }

    private static final String ATTRS = "SELECT attr_name AS attr, COALESCE(val_code, val_text) AS val, main_flag FROM project_attr "
            + "WHERE project_id = :projectId ORDER BY attr_name, main_flag DESC, val_key";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9044")
    @Test
    @DisplayName("CLI-PAT-01 project-add --attr stores the attributes of the new project (the first kind is main); project-attr-set replaces each named attribute, keeps the others, clears one given as name= and says when nothing changed; an unknown attribute is refused and a text without = is a usage error")
    void setsTheAttributesOfAProject() {
        assertThat(line("project-add", "e2e", "E2E", "End-to-end test project", "--attr=kind=data,software",
                "--attr=test_cases=Y").exitCode()).isZero();
        assertThat(database.jdbc().sql(ATTRS).param("projectId", "e2e").query().listOfRows())
                .extracting(row -> row.get("attr") + ":" + row.get("val") + ":" + row.get("main_flag"))
                .containsExactly("kind:data:1", "kind:software:0", "test_cases:Y:0");

        RecordingOutput output = new RecordingOutput();
        assertThat(program.run(output, "project-attr-set", "e2e", "kind=research", "test_gate=N").exitCode()).isZero();
        assertThat(output.info()).contains("Set the attributes of the project e2e.");
        assertThat(database.jdbc().sql(ATTRS).param("projectId", "e2e").query().listOfRows())
                .extracting(row -> row.get("attr") + ":" + row.get("val"))
                .containsExactly("kind:research", "test_cases:Y", "test_gate:N");
        assertThat(database.jdbc().sql(AUDIT).query().listOfRows())
                .extracting(row -> row.get("operation") + " " + row.get("detail"))
                .anySatisfy(line -> assertThat(line).startsWith("PROJECT_EDITED").contains("test_gate=N"));

        RecordingOutput same = new RecordingOutput();
        assertThat(program.run(same, "project-attr-set", "e2e", "test_gate=N").exitCode()).isZero();
        assertThat(same.info()).contains("nothing changed");
        assertThat(line("project-attr-set", "e2e", "test_gate=").exitCode()).isZero();
        assertThat(database.jdbc().sql(ATTRS).param("projectId", "e2e").query().listOfRows())
                .extracting(row -> row.get("attr")).doesNotContain("test_gate");

        Outcome unknown = line("project-attr-set", "e2e", "no_such=1");
        assertThat(unknown.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(detailOfFirstRefusal(unknown)).startsWith("VALIDATION_FAILED");
        assertThat(line("project-attr-set", "e2e", "test_gate").exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(line("project-attr-set", "e2e").exitCode()).isEqualTo(ExitStatus.USAGE.code());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9045")
    @Test
    @DisplayName("CLI-PAT-02 code-set --atrbNN sets an attribute column of a code, an absent option keeps it and --atrbNN= clears it; a value the group's slot does not accept (atrb01 of PROJECT_KIND is Y or N) is refused")
    void setsTheAttributesOfACode() {
        String query = "SELECT atrb01, atrb02 FROM common_code WHERE code_group = 'PROJECT_KIND' AND code = 'kind_cli'";
        assertThat(line("code-set", "PROJECT_KIND", "kind_cli", "ko-name", "--atrb01=Y", "--atrb02=note").exitCode())
                .isZero();
        assertThat(database.jdbc().sql(query).query().singleRow()).containsEntry("atrb01", "Y").containsEntry("atrb02", "note");
        assertThat(line("code-set", "PROJECT_KIND", "kind_cli", "new-ko-name", "--atrb02=").exitCode()).isZero();
        Map<String, @Nullable Object> row = database.jdbc().sql(query).query().singleRow();
        assertThat(row.get("atrb01")).isEqualTo("Y");
        assertThat(row.get("atrb02")).isNull();

        Outcome maybe = line("code-set", "PROJECT_KIND", "kind_cli", "n", "--atrb01=maybe");
        assertThat(maybe.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(detailOfFirstRefusal(maybe)).startsWith("VALIDATION_FAILED");
        assertThat(database.jdbc().sql(query).query().singleRow().get("atrb01")).isEqualTo("Y");
    }

    // CLI-008 / CLI-016 -----------------------------------------------------------------------------------------

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9046")
    @Test
    @DisplayName("CLI-008 grant <author> <project> <scope>... --note --expires issues one live grant per scope (granted_by user:owner); an expiry with an offset is stored as UTC; the owner's audit trail records GRANT_ISSUED as cli:<user>")
    void issuesGrants(Cli cli) {
        addProject();
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli, output, "grant", AUTHOR, "e2e", "issue_create", "spec_create", "task_create", "deliverable_create", "verify", "--note=x",
                "--expires=2099-01-01T10:00:00+09:00");

        assertThat(result.exitCode()).isZero();
        assertThat(result.failure()).isNull();
        assertThat(output.info()).contains(AUTHOR).contains("e2e").contains("issue_create,spec_create,task_create,deliverable_create,verify");
        List<Map<String, @Nullable Object>> grants = database.jdbc().sql(GRANTS).query().listOfRows();
        assertThat(grants).hasSize(5);
        assertThat(grants).extracting(row -> row.get("grant_scope"))
                .containsExactly("ISSUE_CREATE", "SPEC_CREATE", "TASK_CREATE", "DELIVERABLE_ADD", "VERIFY");
        for (Map<String, @Nullable Object> grant : grants) {
            assertThat(grant.get("author_id")).isEqualTo(AUTHOR);
            assertThat(grant.get("project_id")).isEqualTo("e2e");
            assertThat(grant.get("granted_by")).isEqualTo(OWNER);
            assertThat(grant.get("revoked_at")).isNull();
            assertThat(grant.get("note")).isEqualTo("x");
            assertThat(String.valueOf(grant.get("expires_at"))).startsWith("2099-01-01 01:00:00");
        }
        Map<String, @Nullable Object> audit = database.jdbc().sql(AUDIT).query().listOfRows().getLast();
        assertThat(audit.get("actor")).isEqualTo("cli:" + USER);
        assertThat(audit.get("operation")).isEqualTo("GRANT_ISSUED");
        assertThat(audit.get("subject")).isEqualTo(AUTHOR + "|e2e");
        assertThat(Objects.requireNonNull(audit.get("detail")).toString()).contains("scopes=issue_create,spec_create,task_create,deliverable_create,verify");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9047")
    @Test
    @DisplayName("grant supports the read scope alone and alongside write scopes, lists it in grants, and revokes it cleanly")
    void issuesListsAndRevokesReadScopeGrant() {
        addProject();
        RecordingOutput issuedOutput = new RecordingOutput();

        Outcome issued = program.run(issuedOutput, "grant", AUTHOR, "e2e", "read", "--note=read-only",
                "--expires=2099-01-01T10:00:00+09:00");

        assertThat(issued.exitCode()).isZero();
        assertThat(issued.failure()).isNull();
        assertThat(issuedOutput.info()).contains(AUTHOR).contains("e2e").contains("read");
        List<Map<String, @Nullable Object>> grants = database.jdbc().sql(GRANTS).query().listOfRows();
        assertThat(grants).hasSize(1);
        assertThat(grants.getFirst().get("grant_scope")).isEqualTo("READ");
        assertThat(grants.getFirst().get("revoked_at")).isNull();
        assertThat(grants.getFirst().get("note")).isEqualTo("read-only");
        assertThat(Objects.requireNonNull(database.jdbc().sql(AUDIT).query().listOfRows().getLast().get("detail")).toString()).contains("scopes=read");

        RecordingOutput listed = new RecordingOutput();
        assertThat(program.run(listed, "grants", AUTHOR).exitCode()).isZero();
        assertThat(listed.info()).isEqualTo(AUTHOR + " e2e read expires 2099-01-01T01:00:00Z read-only");

        assertThat(line("grant", AUTHOR, "e2e", "read", "issue_create").exitCode()).isZero();
        RecordingOutput revoked = new RecordingOutput();
        assertThat(program.run(revoked, "revoke", AUTHOR, "e2e", "read").exitCode()).isZero();
        assertThat(revoked.info()).isEqualTo("Revoked 1 live grant(s) of " + AUTHOR + ".");

        RecordingOutput remaining = new RecordingOutput();
        assertThat(program.run(remaining, "grants", AUTHOR).exitCode()).isZero();
        assertThat(remaining.info()).isEqualTo(AUTHOR + " e2e issue_create expires never ");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9048")
    @Test
    @DisplayName("CLI-008/CLI-016 an expiry without a zone, or a date only, is refused (VALIDATION_FAILED, exit 1) and nothing is granted; the Z form is accepted")
    void refusesAnExpiryWithoutAZone() {
        addProject();

        for (String expires : List.of("2099-01-01T10:00:00", "2099-01-01")) {
            Outcome result = line("grant", AUTHOR, "e2e", "issue_create", "--expires=" + expires);

            assertThat(result.exitCode()).as(expires).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(detailOfFirstRefusal(result)).startsWith("VALIDATION_FAILED");
        }
        assertThat(database.jdbc().sql(GRANTS).query().listOfRows()).isEmpty();

        Outcome zulu = line("grant", AUTHOR, "e2e", "issue_create", "--expires=2099-01-01T10:00:00Z");

        assertThat(zulu.exitCode()).isZero();
        assertThat(String.valueOf(database.jdbc().sql(GRANTS).query().singleRow().get("expires_at")))
                .startsWith("2099-01-01 10:00:00");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9049")
    @Test
    @DisplayName("CLI-008 granting again closes the earlier live grant of the same key (the row stays) and leaves exactly one live grant; an unknown project is NOT_FOUND and an unknown scope VALIDATION_FAILED")
    void grantsAgainAndRefuses() {
        addProject();
        assertThat(line("grant", AUTHOR, "e2e", "issue_create").exitCode()).isZero();

        Outcome again = line("grant", AUTHOR, "e2e", "issue_create", "--note=second");
        Outcome noProject = line("grant", AUTHOR, "nope", "issue_create");
        Outcome noScope = line("grant", AUTHOR, "e2e", "bogus");

        assertThat(again.exitCode()).isZero();
        List<Map<String, @Nullable Object>> grants = database.jdbc().sql(GRANTS).query().listOfRows();
        assertThat(grants).hasSize(2);
        assertThat(grants.get(0).get("revoked_at")).isNotNull();
        assertThat(grants.get(1).get("revoked_at")).isNull();
        assertThat(grants.get(1).get("note")).isEqualTo("second");
        assertThat(noProject.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(detailOfFirstRefusal(noProject)).startsWith("NOT_FOUND");
        assertThat(noScope.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(detailOfFirstRefusal(noScope)).startsWith("VALIDATION_FAILED");
        assertThat(database.jdbc().sql(GRANTS).query().listOfRows()).hasSize(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9050")
    @Test
    @DisplayName("CLI-008 grants [author] lists the live grants (author, project, scope, expiry in UTC with Z or never, note); another author has none")
    void listsGrants() {
        addProject();
        assertThat(line("grant", AUTHOR, "e2e", "issue_create", "task_create", "--note=first", "--expires=2099-01-01T10:00:00+09:00")
                .exitCode()).isZero();
        assertThat(line("grant", AUTHOR, "e2e", "deliverable_create").exitCode()).isZero();
        RecordingOutput all = new RecordingOutput();
        RecordingOutput one = new RecordingOutput();
        RecordingOutput none = new RecordingOutput();

        Outcome everyone = program.run(all, "grants");
        Outcome author = program.run(one, "grants", AUTHOR);
        Outcome other = program.run(none, "grants", "claude:other-author");

        assertThat(everyone.exitCode()).isZero();
        assertThat(all.info().lines().toList()).containsExactlyInAnyOrder(
                AUTHOR + " e2e issue_create expires 2099-01-01T01:00:00Z first",
                AUTHOR + " e2e task_create expires 2099-01-01T01:00:00Z first",
                AUTHOR + " e2e deliverable_create expires never ");
        assertThat(author.exitCode()).isZero();
        assertThat(one.info()).isEqualTo(all.info());
        assertThat(other.exitCode()).isZero();
        assertThat(none.info()).isEqualTo("There are no live grants.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9693")
    @Test
    @DisplayName("grant and revoke refuse a scope that stood for several permissions, and change nothing")
    void refusesTheRetiredScopes() {
        addProject();
        assertThat(line("grant", AUTHOR, "e2e", "issue_create").exitCode()).isZero();
        for (String retired : List.of("issue", "spec", "task", "deliverable")) {
            assertThat(line("grant", AUTHOR, "e2e", "read", retired).exitCode()).as(retired).isNotZero();
            assertThat(line("revoke", AUTHOR, "e2e", retired).exitCode()).as(retired).isNotZero();
        }
        assertThat(database.jdbc().sql(GRANTS).query().listOfRows()).singleElement()
                .satisfies(row -> assertThat(row.get("revoked_at")).isNull());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9051")
    @Test
    @DisplayName("CLI-008 revoke <author> [project [scope]] revokes exactly the matching live grants and prints how many (rows stay, revoked_at is set); GRANT_REVOKED is recorded as cli:<user> each time")
    void revokesGrants(Cli cli) {
        addProject();
        assertThat(line("grant", AUTHOR, "e2e", "issue_create", "spec_create", "task_create", "deliverable_create", "verify").exitCode()).isZero();
        RecordingOutput scope = new RecordingOutput();
        RecordingOutput project = new RecordingOutput();
        RecordingOutput all = new RecordingOutput();

        Outcome oneScope = run(cli, scope, "revoke", AUTHOR, "e2e", "task_create");
        Outcome oneProject = program.run(project, "revoke", AUTHOR, "e2e");
        Outcome nothingLeft = program.run(all, "revoke", AUTHOR);

        assertThat(oneScope.exitCode()).isZero();
        assertThat(scope.info()).isEqualTo("Revoked 1 live grant(s) of " + AUTHOR + ".");
        assertThat(oneProject.exitCode()).isZero();
        assertThat(project.info()).isEqualTo("Revoked 4 live grant(s) of " + AUTHOR + ".");
        assertThat(nothingLeft.exitCode()).isZero();
        assertThat(all.info()).isEqualTo("Revoked 0 live grant(s) of " + AUTHOR + ".");
        List<Map<String, @Nullable Object>> grants = database.jdbc().sql(GRANTS).query().listOfRows();
        assertThat(grants).hasSize(5);
        assertThat(grants).allSatisfy(grant -> assertThat(grant.get("revoked_at")).isNotNull());
        List<Map<String, @Nullable Object>> revocations = database.jdbc().sql(AUDIT).query().listOfRows().stream()
                .filter(row -> "GRANT_REVOKED".equals(row.get("operation"))).toList();
        assertThat(revocations).hasSize(3);
        assertThat(revocations).allSatisfy(row -> assertThat(row.get("actor")).isEqualTo("cli:" + USER));
    }

    // CLI-009 ---------------------------------------------------------------------------------------------------

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9052")
    @Test
    @DisplayName("CLI-009 changed by cli2 (the CLI also writes owner_audit): every row the commands create is stamped user:owner (project.created_by, common_code.created_by, session_grant.granted_by) and every owner operation has an owner_audit row whose actor is cli:<process user>")
    void rowsAreOwnedByTheOwnerAndAuditedAsTheCli() {
        addProject();
        assertThat(line("code-set", "ISSUE_CATEGORY", "BUG", "ko-name").exitCode()).isZero();
        assertThat(line("grant", AUTHOR, "e2e", "issue_create").exitCode()).isZero();
        assertThat(line("revoke", AUTHOR, "e2e", "issue_create").exitCode()).isZero();

        assertThat(database.jdbc().sql(PROJECTS).query().listOfRows())
                .allSatisfy(row -> assertThat(row.get("created_by")).isEqualTo(OWNER));
        assertThat(database.jdbc().sql(CODES).query().listOfRows())
                .allSatisfy(row -> assertThat(row.get("created_by")).isEqualTo(OWNER));
        assertThat(database.jdbc().sql(GRANTS).query().listOfRows())
                .allSatisfy(row -> assertThat(row.get("granted_by")).isEqualTo(OWNER));
        List<Map<String, @Nullable Object>> audit = database.jdbc().sql(AUDIT).query().listOfRows();
        assertThat(audit).extracting(row -> row.get("operation")).containsExactly("PROJECT_ADDED",
                "CODE_SET", "GRANT_ISSUED", "GRANT_REVOKED");
        assertThat(audit).allSatisfy(row -> assertThat(row.get("actor")).isEqualTo("cli:" + USER));
    }

    // PSK-CLI -----------------------------------------------------------------------------------------------------

    private static final String PASSKEY_CODES = "SELECT code_hash, issued_by, used_at FROM owner_passkey_code ORDER BY issued_at, code_hash";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9053")
    @Test
    @DisplayName("PSK-CLI-01 passkey-code prints one code in five groups of four (only now), stores only its hash and records PASSKEY_CODE_ISSUED with the actor cli:<user>; a second request ends the first code")
    void issuesAPasskeyCode(Cli cli) {
        RecordingOutput first = new RecordingOutput();
        RecordingOutput second = new RecordingOutput();

        assertThat(run(cli, first, "passkey-code").exitCode()).isZero();
        assertThat(program.run(second, "passkey-code").exitCode()).isZero();

        assertThat(first.info()).containsPattern("[A-HJ-NP-Z2-9]{4}(-[A-HJ-NP-Z2-9]{4}){4}");
        assertThat(second.info()).doesNotContain("closed");
        List<Map<String, @Nullable Object>> codes = database.jdbc().sql(PASSKEY_CODES).query().listOfRows();
        assertThat(codes).hasSize(2).allSatisfy(row -> assertThat(row.get("issued_by")).isEqualTo("cli:" + USER));
        assertThat(codes).allSatisfy(row -> assertThat(Objects.requireNonNull(row.get("code_hash")).toString()).hasSize(64));
        assertThat(database.jdbc().sql(AUDIT).query().listOfRows()).extracting(row -> row.get("operation"))
                .containsExactly("PASSKEY_CODE_ISSUED", "PASSKEY_CODE_ISSUED");
        assertThat(database.jdbc().sql(AUDIT).query().listOfRows())
                .allSatisfy(row -> assertThat(row.get("actor")).isEqualTo("cli:" + USER));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9054")
    @Test
    @DisplayName("PSK-CLI-02 with a live passkey passkey-code without the flag issues no code and says to use --remove-existing (PASSKEY_ALREADY_REGISTERED, nothing written); --remove-existing closes the live passkeys (the count is printed, PASSKEY_RESET is recorded, the credential rows stay) and issues the code, after which the passkey can be registered again; an operand or an unknown option is refused")
    void resettingNeedsTheFlag(Cli cli) {
        database.jdbc().sql("INSERT INTO owner_passkey (credential_id, user_id, public_key, signature_count, uv_initialized, "
                + "backup_eligible, backup_state, attestation_object, label, fingerprint, registered_by, registered_at) VALUES "
                + "('c1', 'u', 'AAAA', 0, 1, 0, 0, 'BBBB', 'one', '0000-0000-0000-0001', 'x', TIMESTAMP '2026-11-15 10:00:00')")
                .update();
        RecordingOutput kept = new RecordingOutput();
        RecordingOutput removed = new RecordingOutput();

        Outcome refused = run(cli, kept, "passkey-code");
        assertThat(refused.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(refused.code()).contains(ErrorCode.PASSKEY_ALREADY_REGISTERED);
        assertThat(kept.info()).as("no code is printed").doesNotContainPattern("[A-HJ-NP-Z2-9]{4}(-[A-HJ-NP-Z2-9]{4}){4}");
        assertThat(database.jdbc().sql("SELECT credential_id FROM owner_passkey_revocation").query().listOfRows()).isEmpty();
        assertThat(database.jdbc().sql(PASSKEY_CODES).query().listOfRows()).as("no code row").isEmpty();
        assertThat(database.jdbc().sql(AUDIT).query().listOfRows()).as("no audit row").isEmpty();
        assertThat(program.run(removed, "passkey-code", "--remove-existing").exitCode()).isZero();

        assertThat(removed.info()).contains("Closed 1 live passkey").containsPattern("[A-HJ-NP-Z2-9]{4}(-[A-HJ-NP-Z2-9]{4}){4}");
        assertThat(database.jdbc().sql(PASSKEY_CODES).query().listOfRows()).hasSize(1);
        assertThat(database.jdbc().sql("SELECT credential_id, revoked_by FROM owner_passkey_revocation").query().listOfRows())
                .singleElement()
                .satisfies(row -> assertThat(row.get("revoked_by")).isEqualTo("cli:" + USER));
        assertThat(database.jdbc().sql("SELECT credential_id FROM owner_passkey").query().listOfRows()).hasSize(1);
        assertThat(database.jdbc().sql(AUDIT).query().listOfRows()).extracting(row -> row.get("operation"))
                .contains("PASSKEY_RESET");
        assertThat(line("passkey-code", "extra").exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(line("passkey-code", "--unknown").exitCode()).isEqualTo(ExitStatus.USAGE.code());
    }
}
