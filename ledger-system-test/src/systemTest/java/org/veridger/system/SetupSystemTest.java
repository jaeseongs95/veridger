// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestDatabaseSettings;

/**
 * End-to-end tests of {@code setup}, the first setup of the ledger database, run on the packaged {@code ledger-cli.jar} as a
 * process against the real DBMS, the way the installers run it: {@code setup} without {@code --app-account} migrates the schema
 * and stops with exit code 3 (no seed code added) because the application account has no {@code USAGE} on the schema yet;
 * running {@code setup} with {@code --app-account} grants schema usage and table rights, adds the 14 seed codes and reports
 * equal counts and digests; and a repeat run reports no change. The steps depend on each other and run in the order of their
 * ids. The layout of the instance is that of the host ({@link InstalledInstance}); nothing that needs root runs.
 */
@VeridgerKind("E2E")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SetupSystemTest {

    private static final int PROCESS_SECONDS = 180;
    private static final String PASSWORD_VARIABLE = "LEDGER_JDBC_PASSWORD";
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

    private final Path work;
    private final TestDatabaseSettings database = TestDatabaseSettings.fromSystemProperties();
    private final OwnerDatabase owner = new OwnerDatabase(database);
    private final InstalledInstance instance;
    private final Path etc;
    private final Path cliJar = Path.of(System.getProperty("ledger.cli.jar"));
    private final Path runs;
    /** Only the name: the schema is made by the product, and the leftover sweep of TestDatabase cleans one that a killed run leaves. */
    private final String schema = TestDatabase.shared().reserveSchemaName();

    private final StepFact<List<String>> firstDigests = new StepFact<>("the first setup");
    private final StepFact<Map<String, String>> stateAfterTheFirstSetup = new StepFact<>("the first setup");

    /** The one instance of the class (its lifecycle is that of the class), over one directory. */
    SetupSystemTest(@TempDir Path work) throws IOException {
        this.work = work;
        instance = InstalledInstance.on(work);
        etc = instance.etc();
        runs = Files.createDirectories(work.resolve("runs"));
    }

    @BeforeAll
    void theJarIsBuilt() {
        assertThat(cliJar).as("the jar of ledger-cli").isRegularFile();
    }

    @AfterAll
    void cleanUp() {
        owner.dropSchemaIfExists(schema);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0035")
    @Test
    @Order(1)
    @DisplayName("install-default answers one line on the standard output and nothing on the standard error; a refused name gives exit 2, nothing on the standard output, and the report on the standard error")
    void installDefaultKeepsTheLogOffTheStandardOutput() throws IOException {
        JavaProcess.Result answer = JavaProcess.run(runs, Map.of(), null, PROCESS_SECONDS, cliJar,
                "--ledger.secrets.home=" + InstalledInstance.slash(work.resolve("nonexistent")), "install-default",
                "instance-name");
        assertThat(answer.exit()).as(answer.streams()).isZero();
        assertThat(answer.out().lines().toList()).as(answer.streams()).hasSize(1);
        assertThat(answer.err()).as(answer.streams()).isEmpty();

        JavaProcess.Result refused = JavaProcess.run(runs, Map.of(), null, PROCESS_SECONDS, cliJar,
                "--ledger.secrets.home=" + InstalledInstance.slash(work.resolve("nonexistent")), "install-default",
                "no-such-name");
        assertThat(refused.exit()).as(refused.streams()).isEqualTo(2);
        assertThat(refused.out()).as(refused.streams()).isEmpty();
        assertThat(refused.err()).as(refused.streams()).isNotBlank();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0036")
    @Test
    @Order(2)
    @DisplayName("(1): render-deploy, then driver-register of the PostgreSQL driver jar")
    void renderAndRegister() throws IOException {
        List<String> command = new ArrayList<>(List.of("render-deploy"));
        command.addAll(instance.renderArguments(InstalledInstance.slash(JavaProcess.java()), database.url(), database.appUser(), schema, 8765));
        JavaProcess.Result rendered = cli(null, command.toArray(String[]::new));
        assertThat(rendered.exit()).as(rendered.streams()).isZero();

        Path source = Path.of(System.getProperty("ledger.test.postgres-jar"));
        // the product does not look at who may write the jar or its directory (the personal edition trusts the whole PC)
        Path drivers = Files.createDirectories(etc.resolve("drivers"));
        Path copy = Files.createFile(drivers.resolve(source.getFileName()));
        Files.write(copy, Files.readAllBytes(source));
        JavaProcess.Result registered = cli(null, "driver-register", "--jar=" + copy, "--class=org.postgresql.Driver");
        assertThat(registered.exit()).as(registered.streams()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0037")
    @Test
    @Order(3)
    @DisplayName("(2): setup without --app-account leaves the application account without schema usage: exit 3, the schema is migrated, no code is added")
    void setupStopsAtTheOperatorStep() {
        JavaProcess.Result result = setupWithoutAppAccount();

        assertThat(result.exit()).as(result.streams()).isEqualTo(3);
        assertThat(owner.schemaExists(schema)).isTrue();
        assertThat(owner.countSchemaHistory(schema)).isEqualTo(String.valueOf(ShippedMigrations.count()));
        assertThat(owner.countIssueCategories(schema))
                .as("no seed code before the operator step").isEqualTo("0");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0038")
    @Test
    @Order(4)
    @DisplayName("(3): setup with --app-account grants schema usage, adds the 14 seed codes, and reports equal counts and equal digests")
    void setupAfterTheOperatorStep() {
        JavaProcess.Result result = setup();

        assertThat(result.exit()).as(result.streams()).isZero();
        assertThat(result.out()).as(result.streams()).contains("Added 14 seed code(s)").contains(
                "Seed check: 14 codes in the seed, 14 present in the database, 14 equal to the seed, 0 differ from the seed and were kept (changed by the operator or imported)");
        List<String> digests = digests(result.out());
        assertThat(digests).as("the digest of the seed and of the same codes in the database").hasSize(2);
        assertThat(digests.get(0)).isEqualTo(digests.get(1));
        assertThat(owner.countIssueCategories(schema)).isEqualTo("14");
        firstDigests.set(digests);
        stateAfterTheFirstSetup.set(state());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0039")
    @Test
    @Order(5)
    @DisplayName("a second setup reports no change: Added 0, the same report, and the codes, the revision, the audit trail and the history of the schema are as they were")
    void aSecondSetupChangesNothing() {
        Map<String, String> before = stateAfterTheFirstSetup.get();

        JavaProcess.Result result = setup();

        assertThat(result.exit()).as(result.streams()).isZero();
        assertThat(result.out()).as(result.streams()).contains("Added 0 seed code(s)").contains(
                "Seed check: 14 codes in the seed, 14 present in the database, 14 equal to the seed, 0 differ from the seed and were kept (changed by the operator or imported)");
        assertThat(digests(result.out())).isEqualTo(firstDigests.get());
        assertThat(state()).isEqualTo(before);
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    /** {@code setup} through the DDL account (its password on the standard input) with the password of the application account in the environment. */
    private JavaProcess.Result setup() {
        String ownerPassword = database.ownerPassword().orElseThrow(() -> new IllegalStateException(
                "the system test needs the password file of the owner (ledger.test.jdbc-password-file): setup reads the "
                        + "password of the owner account from its standard input"));
        return cli(ownerPassword + "\n", "setup", "--owner-account=" + database.user(), "--stdin",
                "--app-account=" + database.appUser());
    }

    /** {@code setup} through the DDL account without {@code --app-account}, so no schema usage grant is applied. */
    private JavaProcess.Result setupWithoutAppAccount() {
        String ownerPassword = database.ownerPassword().orElseThrow(() -> new IllegalStateException(
                "the system test needs the password file of the owner (ledger.test.jdbc-password-file): setup reads the "
                        + "password of the owner account from its standard input"));
        return cli(ownerPassword + "\n", "setup", "--owner-account=" + database.user(), "--stdin");
    }

    /** What a run of setup could change, as text. */
    private Map<String, String> state() {
        Map<String, String> state = new LinkedHashMap<>();
        state.put("common_code", owner.commonCodes(schema).toString());
        state.put("code_revision", owner.codeRevision(schema));
        state.put("owner_audit", owner.countOwnerAudit(schema));
        state.put("schema_history", owner.schemaHistorySummary(schema).toString());
        return state;
    }

    private static List<String> digests(String text) {
        Matcher matcher = DIGEST.matcher(text);
        List<String> found = new ArrayList<>();
        while (matcher.find()) {
            found.add(matcher.group());
        }
        return found;
    }

    private JavaProcess.Result cli(@Nullable String stdin, String... arguments) {
        List<String> all = new ArrayList<>(List.of(arguments));
        all.add("--ledger.secrets.home=" + InstalledInstance.slash(etc));
        all.add("--ledger.jdbc.pool-size=2");
        all.addAll(instance.attachmentArguments());
        Map<String, String> environment = new LinkedHashMap<>();
        database.appPassword().ifPresent(password -> environment.put(PASSWORD_VARIABLE, password));
        try {
            return JavaProcess.run(runs, environment, stdin, PROCESS_SECONDS, cliJar, all.toArray(String[]::new));
        } catch (IOException failure) {
            throw new IllegalStateException("the process of ledger-cli could not be run", failure);
        }
    }

}
