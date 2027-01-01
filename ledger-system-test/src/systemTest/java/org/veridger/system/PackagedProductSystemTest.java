// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestDatabaseSettings;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.veridger.testing.Waits;
import java.util.concurrent.atomic.AtomicReference;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * End-to-end system tests of the packaged product against the real DBMS along the installation
 * path. Every product jar runs as a separate Java process (see {@link JavaProcess} for why). The class installs one instance into
 * a temporary home before its tests; each test writes what it starts from itself and asks nothing of another test, so they pass in
 * any order. The platform of the host chooses the layout of {@code render-deploy} ({@link InstalledInstance}): on Windows it
 * needs drive paths and is skipped without them. No test profile is activated.
 *
 * <p>Install steps that are not run here are listed in section 21 of the test cases ({@code prepare-host} needs an elevated
 * prompt for the ACLs, WinSW and {@code sc.exe} are not run).
 */
@VeridgerKind("E2E")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PackagedProductSystemTest {

    private static final Pattern SCHEMA_ACCOUNT = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,29}");
    private static final String REASON = "a reason that is long enough";
    /** The environment variable of the product that binds to {@code ledger.jdbc.password} (Spring relaxed binding). */
    private static final String PASSWORD_VARIABLE = "LEDGER_JDBC_PASSWORD";
    private static final int PROCESS_SECONDS = 180;

    private static final String BASE_PROJECT = "sysproj";

    /** A client of the hook and the session it writes as. */
    private record Writer(String hookClient, String sessionId) {
        String author() {
            return hookClient + ":" + sessionId;
        }
    }

    /** A start of the MCP server and the log of this start. */
    private record RunningServer(Process process, Path log) {}

    /**
     * What the steps of the installation printed and left, as it was right after them.
     *
     * @param tokenOutput     what token-generate printed
     * @param generatedToken  the token it stored for the agents
     * @param keptToken       that token after token-generate ran once more
     * @param copiedToken     the copy for the admin web
     * @param driverJar       the driver jar that driver-register was given
     * @param migrated        the schema history after migrate
     * @param setupOutput     what setup printed
     */
    private record Installation(String tokenOutput, String generatedToken, String keptToken, String copiedToken, Path driverJar,
            List<Map<String, String>> migrated, String setupOutput) {}

    /** The directory of the whole class. */
    private final Path work;
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final TestDatabaseSettings database = TestDatabaseSettings.fromSystemProperties();
    private final OwnerDatabase owner = new OwnerDatabase(database);
    private final Path cliJar = jar("ledger.cli.jar");
    private final Path mcpJar = jar("ledger.mcp.jar");
    private final Path hookJar = jar("ledger.hook.jar");
    private final Path adminJar = jar("ledger.admin.jar");
    private final InstalledInstance instance;
    private final Path etc;
    private final Path runs;
    /** Only the names: the product makes the schemas, and the leftover sweep of TestDatabase cleans one that a killed run leaves. */
    private final String schema = TestDatabase.shared().reserveSchemaName();
    private final String otherSchema = TestDatabase.shared().reserveSchemaName();
    private final int port = LoopbackPorts.next();
    private final String secondHostId = "rev" + UUID.randomUUID().toString().substring(0, 8);
    private final String hostId = "sys" + UUID.randomUUID().toString().substring(0, 8);
    /** Every server process of the class in the order of the starts, those that ended included. */
    private final List<Process> processes = new ArrayList<>();
    /** The tokens that a test replaced: no log may hold them either. */
    private final List<String> retiredTokens = new ArrayList<>();
    private @Nullable List<String> serverArguments;
    private @Nullable Installation installed;
    /** The last start of the MCP server. */
    private @Nullable RunningServer server;
    private int serverStarts;
    /** The project and the two authors that the writes of the running test are made in and as. */
    private String projectId;
    private Writer writer;
    private Writer secondWriter;
    /** The operation keys that the running test sent. */
    private final List<String> sentOperationKeys = new ArrayList<>();
    /** The session of the running test with the MCP server. */
    private @Nullable McpConnection session;

    /** The one instance of the class (its lifecycle is that of the class), over one directory. */
    PackagedProductSystemTest(@TempDir Path work) throws IOException {
        this.work = work;
        // the platform of the host (Linux or Windows) decides how the instance is rendered; the test is skipped
        // where the temporary directory cannot hold the Windows layout
        instance = InstalledInstance.on(work);
        etc = instance.etc();
        runs = Files.createDirectories(work.resolve("runs"));
    }

    @BeforeEach
    void connect() throws IOException {
        projectId = BASE_PROJECT;
        writer = new Writer("claude", hostId);
        secondWriter = new Writer("codex", secondHostId);
        sentOperationKeys.clear();
        session = McpConnection.open(address(), token());
    }

    @AfterEach
    void disconnect() {
        closeSession();
    }

    @AfterAll
    void cleanUp() {
        // also when a step failed: no process and no schema is left; every part is
        // tried, and what could not be cleaned fails the class
        assertAll("the clean-up",
                // always: any call of the hook, and a command of the client side such as mcp-check, starts the resident program when
                // none runs, also after a failed start step; with none running, stop does nothing
                () -> assertThat(hook(keys(), "", "stop").exit()).as("the resident hook program is stopped").isZero(),
                this::close,
                // over the whole run, whatever order the tests ran in
                this::assertLogsAreClean,
                this::assertNoPasswordOnDisk,
                () -> owner.dropSchemaIfExists(schema),
                () -> owner.dropSchemaIfExists(otherSchema));
    }

    /** The address of the MCP server. */
    private URI address() {
        return URI.create("http://127.0.0.1:" + port + "/mcp");
    }

    private void download(String attachmentId, int seq, Path target) throws IOException {
        JsonNode plan = data("artifact_read",
                hooked("artifact_read", Map.of("attachmentId", attachmentId, "seq", seq)));
        assertThat(plan.has("text")).isFalse();
        assertThat(plan.has("data")).isFalse();
        Path serialized = Files.writeString(work.resolve("download-plan.json"), mapper.writeValueAsString(plan));
        try {
            JavaProcess.Result result = cli(false, null, "attachments-download", "--plan=" + serialized, "--out=" + target,
                    "--url=" + address());
            assertThat(result.exit()).as(result.streams()).isZero();
            assertThat(result.out()).doesNotContain(plan.path("downloadTicket").asString());
            JsonNode receipt = mapper.readTree(result.out());
            assertThat(receipt.path("path").asString()).isEqualTo(target.toString());
            assertThat(receipt.path("sha256").asString()).isEqualTo(plan.path("sha256").asString());
        } finally {
            Files.deleteIfExists(serialized);
        }
    }

    /** The members of a JSON object as the arguments of a tool, in their order. */
    private Map<String, Object> members(JsonNode object) {
        Map<String, Object> members = new LinkedHashMap<>();
        object.properties().forEach(member -> members.put(member.getKey(), mapper.convertValue(member.getValue(), Object.class)));
        return members;
    }

    // what the installation and the tests set: asked for through these, which name the step that did not happen

    private Installation installed() {
        return Objects.requireNonNull(installed, "the installation");
    }

    private List<String> renderedArguments() {
        return Objects.requireNonNull(serverArguments, "the rendered service definition");
    }

    private RunningServer server() {
        return Objects.requireNonNull(server, "a start of the MCP server");
    }

    /** Uses the session of the running test; it stays open, as {@link #disconnect} closes it. */
    private <T> T onSession(Function<McpConnection, T> use) {
        McpConnection open = session;
        if (open == null) {
            throw new IllegalStateException("the running test has no session");
        }
        return use.apply(open);
    }

    private JsonNode data(String tool, Object input) {
        return onSession(client -> client.data(tool, input));
    }

    private String refusal(String tool, Object input) {
        return onSession(client -> client.refusal(tool, input));
    }

    /** The folder of the keys of the hook. */
    private Path keys() {
        return work.resolve("keys");
    }

    // ---- the installation path -----------------------------------------------------------------------------------

    /** Installs the instance as its guide does, once for the class; the first tests read what each step left. */
    @BeforeAll
    void install() throws Exception {
        assertThat(SCHEMA_ACCOUNT.matcher(database.appUser()).matches()).as("the application account is a plain name").isTrue();
        projectId = BASE_PROJECT;
        writer = new Writer("claude", hostId);
        secondWriter = new Writer("codex", secondHostId);

        List<String> render = new ArrayList<>(List.of("render-deploy"));
        render.addAll(instance.renderArguments(slash(JavaProcess.java()), database.url(), database.appUser(), schema, port));
        succeeds(cli(false, null, render.toArray(String[]::new)));
        serverArguments = instance.serverArguments();

        JavaProcess.Result first = succeeds(cli(false, null, "token-generate", "ledger.mcp.token"));
        String generated = secret("mcp", "ledger.mcp.token");
        // the admin web reads the token of the agents as well: the copy that the installer makes
        succeeds(cli(false, null, "token-generate", "ledger.mcp.token", "--copy-to=ledger.admin.agent-token"));
        String kept = secret("mcp", "ledger.mcp.token");
        String copied = secret("admin", "ledger.admin.agent-token");
        succeeds(cli(false, null, "token-generate", "ledger.admin.token"));

        Path driverJar = registerDriver();

        succeeds(cli(false, ownerPassword() + "\n", "migrate", "--owner-account=" + database.user(), "--stdin",
                "--app-account=" + database.appUser()));
        List<Map<String, String>> migrated = schemaHistory(schema);

        // The real installation in its order (ATA-036, ATA-037): prepare-host makes the folders (it is not run here: it needs an
        // elevated prompt for the ACLs, section 21), then setup makes the first attachment key (its folder, owner-only, if it is not
        // there), writes ledger.attachments.active-key-id into local.yaml and adds the seed codes. The server makes neither the key
        // folder nor a key, so without this step the packaged server stops at its start check with ARTIFACT_KEY_MISSING.
        String setup = succeeds(runSetup()).out();

        succeeds(cli(true, null, "project-add", projectId, "SYSTEST", "SystemTest"));
        // the grants decide what a session may do, the key of the host proves who it is: neither needs the other
        Together.run(this::grantWriters, this::registerHostKey);

        installed = new Installation(first.out() + first.err(), generated, kept, copied, driverJar, migrated, setup);
        RunningServer started = startServer();
        awaitHealthy(started.process(), port, started.log());
    }

    private static JavaProcess.Result succeeds(JavaProcess.Result result) {
        assertThat(result.exit()).as(result.streams()).isZero();
        return result;
    }

    private JavaProcess.Result runSetup() {
        return cli(true, ownerPassword() + "\n", "setup", "--owner-account=" + database.user(), "--stdin",
                "--app-account=" + database.appUser());
    }

    /** The grants of the two writers on the project of the running test. */
    private JavaProcess.Result grantWriters() {
        grant(writer, "issue_create", "issue_update", "milestone_create", "milestone_update", "spec_create", "spec_update",
                "adr_create", "adr_update", "task_create", "task_update",
                "deliverable_create", "deliverable_update", "verification_record", "verify", "read");
        return grant(secondWriter, "spec_create", "spec_update", "deliverable_create");
    }

    /** Registers the driver jar; answers the jar in the driver directory of the instance. */
    private Path registerDriver() throws IOException {
        Path source = Path.of(System.getProperty("ledger.test.postgres-jar"));
        // prepare-host puts the driver jar into this directory on a host (it needs an elevated prompt for the ACLs). The product
        // does not look at who may write the jar or its directory (the personal edition trusts the whole PC), so the directory and
        // the jar are plain files of the temporary folder.
        Path drivers = Files.createDirectories(etc.resolve("drivers"));
        Path copy = Files.createFile(drivers.resolve(source.getFileName()));
        Files.write(copy, Files.readAllBytes(source));
        succeeds(cli(false, null, "driver-register", "--jar=" + copy, "--class=org.postgresql.Driver"));
        return copy;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0011")
    @Test
    @DisplayName("SYS-001 / SPL-008: render-deploy writes the settings and the service definition of an instance")
    void renderDeploy() throws IOException {
        String application = Files.readString(etc.resolve("application.yaml"));
        assertThat(application).contains(database.url()).contains(database.appUser()).contains(schema);
        assertThat(Files.readString(etc.resolve("mcp.yaml"))).contains("port: " + port);
        List<String> rendered = renderedArguments();
        assertThat(rendered).contains("-jar");
        assertThat(rendered.getLast()).startsWith("--spring.config.import=").contains("optional:configtree:");
        // SPL-008: the MCP server imports the folders common and mcp of the secrets as trees of their own, not the secret directory
        // and not the folder of the admin web; the key files of the attachments are beside the secrets, in no tree
        assertThat(rendered.getLast()).contains(slash(etc) + "/secrets/common/,optional:configtree:" + slash(etc) + "/secrets/mcp/")
                .doesNotContain("/secrets/admin").doesNotContain("/secrets/tool").doesNotEndWith("/secrets/");
        // the file names the path of a real installation on Linux (the files are below a root), not the path of this host
        assertThat(application).contains("key-directory: '" + instance.renderedAttachmentKeys() + "'").doesNotContain("/secrets/attachment-keys");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0012")
    @Test
    @DisplayName("SYS-002 / SPL-008: token-generate stores the token of the agents in the secret directory, keeps it and copies it for the admin web")
    void tokenGenerate() {
        String generated = installed().generatedToken();
        assertThat(generated.length()).isGreaterThanOrEqualTo(16);
        assertThat(installed().tokenOutput()).doesNotContain(generated);
        assertThat(installed().keptToken()).isEqualTo(generated);
        assertThat(installed().copiedToken()).isEqualTo(generated);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0013")
    @Test
    @DisplayName("SYS-003: driver-register registers the PostgreSQL driver jar from the driver directory")
    void driverRegister() throws Exception {
        String registration = Files.readString(etc.resolve("driver-state").resolve("jdbc-driver.yaml"));
        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(installed().driverJar())));
        assertThat(registration).contains("org.postgresql.Driver").containsIgnoringCase(sha256);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0014")
    @Test
    @DisplayName("SYS-004: migrate as the owner account creates the schema, applies the files and grants the application account")
    void migrateAsOwner() throws IOException {
        assertThat(owner.schemaExists(schema)).isTrue();
        List<String> tables = owner.tableNames(schema);
        assertThat(tables).contains("project", "issue", "spec", "task", "deliverable", "history",
                "request_receipt", "session_key", "session_token", "session_grant", "host_key", "schema_history");
        assertThat(installed().migrated()).hasSize(ShippedMigrations.count(cliJar))
                .allSatisfy(row -> assertThat(row.get("outcome")).isEqualTo("SUCCEEDED"));
        assertThat(privileges("history")).containsExactlyInAnyOrder("SELECT", "INSERT");
        assertThat(privileges("issue")).contains("SELECT", "INSERT", "UPDATE").doesNotContain("DELETE");
        assertThat(privileges("spec")).contains("SELECT", "INSERT", "UPDATE").doesNotContain("DELETE");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0015")
    @Test
    @DisplayName("SYS-005: the owner sets up the project, registers the host key that the hook printed and grants directly for two sessions with the commands of the product")
    void ownerSetup() throws Exception {
        assertThat(installed().setupOutput()).contains("Added 14 seed code(s)");
        assertThat(Files.readString(etc.resolve("local.yaml"))).contains("ledger.attachments.active-key-id");
        JsonNode who = data("ledger_whoami", hooked("ledger_whoami", Map.of()));
        assertThat(who.path("author").asString()).isEqualTo(writer.author());
        assertThat(who.path("grants").toString()).contains("issue_create", "read", BASE_PROJECT);
    }

    private JavaProcess.Result grant(Writer to, String... scopes) {
        List<String> command = new ArrayList<>(List.of("grant", to.author(), projectId));
        command.addAll(List.of(scopes));
        JavaProcess.Result granted = cli(true, null, command.toArray(String[]::new));
        assertThat(granted.exit()).as(granted.streams()).isZero();
        return granted;
    }

    /**
     * The hook of this PC prints the host key for the server name of the host (ledger); the owner compares the fingerprint and
     * registers the key. The installation starts the resident program of the hook (the word start) before the first call, which then
     * finds it running: no step depends on how long a cold start takes on a loaded machine.
     */
    private JavaProcess.Result registerHostKey() throws IOException {
        JavaProcess.Result started = hook(keys(), "", "start");
        assertThat(started.exit()).as(started.streams()).isZero();
        JavaProcess.Result printed = hook(keys(), "", "host-key", "ledger");
        assertThat(printed.exit()).as(printed.streams()).isZero();
        String publicKey = printedLine(printed.out(), "public-key: ");
        String fingerprint = printedLine(printed.out(), "fingerprint: ");
        assertThat(printedLine(printed.out(), "server: ")).isEqualTo("ledger");
        JavaProcess.Result registered = cli(true, null, "host-key-register", "system-pc", publicKey, fingerprint);
        assertThat(registered.exit()).as(registered.streams()).isZero();
        return registered;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0023")
    @Test
    @DisplayName("SYS-009: migrate as the application account is refused, nothing is created and schema_history does not change")
    void migrateAsApplicationAccountIsRefused() {
        List<Map<String, String>> before = schemaHistory(schema);
        JavaProcess.Result result = cli(true, null, "migrate", "--app-account=" + database.appUser(),
                "--ledger.schema.name=" + otherSchema);
        assertThat(result.exit()).as(result.streams()).isNotZero();
        assertThat(owner.schemaExists(otherSchema)).as("the second schema must not exist").isFalse();
        assertThat(schemaHistory(schema)).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0024")
    @Test
    @DisplayName("SYS-010: a write with the shared gate token and without the attestation of the hook, and one with a plain <vendor>:<session-id>, are refused by the packaged server and write nothing")
    void unsignedWriteIsRefused() {
        int historyRows = owner.historyIds(schema).size();
        int receipts = owner.requestReceiptKeys(schema).size();
        Map<String, Object> unsigned = Map.of("operationKey", UUID.randomUUID().toString(),
                "project_id", projectId, "title", "unsigned", "category", "ARC", "severity", "P2", "symptom", "b",
                "root_cause", "c", "reason", REASON);
        JsonNode envelope = onSession(client -> client.envelope("ledger_issue_save", unsigned));
        assertThat(envelope.path("ok").asBoolean()).as("the unsigned write must fail, got %s", envelope).isFalse();
        assertThat(envelope.path("data").isMissingNode()).isTrue();
        assertThat(envelope.path("error").path("code").asString()).isEqualTo("HOST_ATTESTATION_REQUIRED");
        assertThat(owner.historyIds(schema)).hasSize(historyRows);
        assertThat(owner.requestReceiptKeys(schema)).hasSize(receipts);

        // a plain author, as the hooks of the versions 4 to 10 sent it, is not proven by anything
        Map<String, Object> plain = new LinkedHashMap<>(Map.of("operationKey", UUID.randomUUID().toString(),
                "project_id", projectId, "title", "plain", "category", "ARC", "severity", "P2", "symptom", "b",
                "root_cause", "c", "reason", REASON));
        plain.put("_hostAttestation", writer.author());
        assertThat(refusal("ledger_issue_save", plain)).isEqualTo("ATTESTATION_UNSIGNED");
        assertThat(owner.historyIds(schema)).hasSize(historyRows);
        assertThat(owner.requestReceiptKeys(schema)).hasSize(receipts);

        assertThat(refusal("ledger_projects", Map.of())).isEqualTo("HOST_ATTESTATION_REQUIRED");
    }

    // ---- the server ----------------------------------------------------------------------------------------------

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0016")
    @Test
    @DisplayName("SYS-006: the packaged server starts with the registered driver, the schema guard and the application account; mcp-check passes")
    void serverStartsAndMcpCheckPasses() throws Exception {
        awaitHealthy(server().process(), port, server().log());
        JavaProcess.Result check = succeeds(cli(false, null, "mcp-check", "--url=" + address()));
        assertThat(check.out()).contains("/mcp");
    }

    @VeridgerCase({"PG_LEDGER_MCP-TC-E2E-0017", "PG_LEDGER_MCP-TC-E2E-0022"})
    @Test
    @DisplayName("SYS-007 / SYS-008: direct hook-stamped writes, independent spec verification across two sessions, whoami and read tools work against the packaged server, and the rows, one receipt per write and the before_data are in the database as the writes made them")
    void signedWritesAreReadBackFromTheServerAndTheDatabase() throws Exception {
        // a project and sessions of its own: the history and the rows of them are those of these writes and no others
        String own = UUID.randomUUID().toString().substring(0, 8);
        projectId = "own" + own;
        writer = new Writer("claude", "own" + own);
        secondWriter = new Writer("codex", "peer" + own);
        succeeds(cli(true, null, "project-add", projectId, "SYSOWN", "SystemTest writes"));
        grantWriters();

        assertThat(server().process().isAlive()).as("the server runs").isTrue();

        JsonNode created = write("ledger_issue_save", Map.of("project_id", projectId, "title", "first title",
                "category", "ARC", "severity", "P2", "symptom", "symptom of the issue",
                "root_cause", "cause of the issue", "reason", REASON));
        String issueId = created.path("id").asString();
        assertThat(created.path("version").asLong()).isEqualTo(1);
        assertThat(created.path("author").asString()).isEqualTo(writer.author());
        Map<String, String> issueBefore = owner.issueSnapshot(schema, issueId);

        JsonNode edited = write("ledger_issue_save", Map.of("id", issueId, "expected_version", 1,
                "title", "second title", "reason", REASON));
        assertThat(edited.path("version").asLong()).isEqualTo(2);

        JsonNode task = write("ledger_task_save", Map.of("project_id", projectId, "title", "the task",
                "purpose", "purpose of the task", "success_condition", "success of the task", "reason", REASON));
        String taskId = task.path("id").asString();
        assertThat(task.path("version").asLong()).isEqualTo(1);
        Map<String, String> taskBefore = owner.taskSnapshot(schema, taskId);

        JsonNode transitioned = write("ledger_transition", Map.of("entity", "task", "id", taskId, "expected_version", 1,
                "to", "ACTIVE", "reason", REASON));
        assertThat(transitioned.path("to").asString()).isEqualTo("ACTIVE");
        assertThat(transitioned.path("version").asLong()).isEqualTo(2);

        JsonNode secondWho = data("ledger_whoami", hookedAs(secondWriter, "ledger_whoami", Map.of()));
        assertThat(secondWho.path("author").asString()).isEqualTo(secondWriter.author());
        assertThat(secondWho.path("grants").toString()).contains("spec_update", "deliverable_create", projectId);

        // Antigravity names the call and takes the answer in a way of its own
        String conversation = UUID.randomUUID().toString();
        JavaProcess.Result signed = hook(keys(), mapper.writeValueAsString(Map.of("conversationId", conversation,
                "toolCall", Map.of("name", "mcp:ledger:ledger_whoami", "args", Map.of()))), "antigravity");
        assertThat(signed.exit()).as(signed.streams()).isZero();
        assertThat(data("ledger_whoami", mapper.readTree(signed.out()).path("overwrite")).path("author").asString())
                .isEqualTo("gemini:" + conversation);

        JsonNode spec = writeAs(secondWriter, "ledger_spec_save", Map.of("project_id", projectId,
                "title", "scene lighting spec", "summary", "universal spec summary",
                "acceptance_criteria", "approved lighting cue sheet", "reason", REASON));
        String specId = spec.path("id").asString();
        assertThat(spec.path("version").asLong()).isEqualTo(1);
        assertThat(spec.path("author").asString()).isEqualTo(secondWriter.author());
        Map<String, String> specBeforeItWasCompleted = owner.specSnapshot(schema, specId);

        String cueSheet = "Cue sheet for the final scene.";
        String cueSheetAttachment = archiveCueSheet(secondWriter, cueSheet);
        JsonNode deliverable = writeAs(secondWriter, "ledger_record_deliverable", Map.of("target_entity", "spec",
                "target_id", specId, "kind", "document", "deliverable_ref", "doc:lighting-sheet-v1",
                "summary", "final lighting cue sheet", "mark_done", true, "expected_version", 1, "reason", REASON,
                "attachment_id", cueSheetAttachment));
        assertThat(deliverable.path("target_state").asString()).isEqualTo("COMPLETED");
        assertThat(deliverable.path("version").asLong()).isEqualTo(2);
        Map<String, String> specBeforeItWasVerified = owner.specSnapshot(schema, specId);

        JsonNode files = data("artifact_status", hooked("artifact_status",
                Map.of("attachmentId", cueSheetAttachment))).path("files");
        assertThat(files).hasSize(1);
        Path savedCue = work.resolve("downloaded-cues.txt");
        download(cueSheetAttachment, files.get(0).path("seq").asInt(), savedCue);
        assertThat(Files.readString(savedCue)).isEqualTo(cueSheet);
        String reviewAttachment = reviewNotes();
        JsonNode verifiedSpec = write("ledger_review", Map.of("entity", "spec", "id", specId, "expected_version", 2,
                "to", "VERIFIED", "attachment_id", reviewAttachment, "reason", REASON));
        assertThat(verifiedSpec.path("to").asString()).isEqualTo("VERIFIED");
        assertThat(verifiedSpec.path("version").asLong()).isEqualTo(3);

        JsonNode who = data("ledger_whoami", hooked("ledger_whoami", Map.of()));
        assertThat(who.path("author").asString()).isEqualTo(writer.author());
        assertThat(who.path("grants").toString()).contains("issue_create", "spec_update", "task_create", "deliverable_create", "verify",
                "read", projectId);

        JsonNode specDetail = data("ledger_spec", hooked("ledger_spec", Map.of("id", specId)));
        assertThat(specDetail.path("status").asString()).isEqualTo("VERIFIED");
        assertThat(specDetail.path("deliverables")).hasSize(1);
        assertThat(specDetail.path("deliverables").get(0).path("attachment_id").asString()).isEqualTo(cueSheetAttachment);

        assertThat(refusal("ledger_spec", hookedAs(secondWriter, "ledger_spec", Map.of("id", specId))))
                .isEqualTo("SESSION_NOT_GRANTED");

        JsonNode told = data("ledger_history", hooked("ledger_history", Map.of("project", projectId, "include_before", true)));
        List<String> ops = new ArrayList<>();
        told.path("items").forEach(item -> ops.add(item.path("op").asString()));
        assertThat(ops).containsExactly("CREATE", "EDIT", "CREATE", "TRANSITION", "CREATE", "CREATE",
                "TRANSITION", "TRANSITION");
        assertThat(told.path("items").get(1).path("before_data").path("title").asString()).isEqualTo("first title");
        assertThat(told.path("items").get(7).path("attachment_id").asString()).isEqualTo(reviewAttachment);
        assertThat(data("ledger_projects", hooked("ledger_projects", Map.of())).path("items").toString()).contains(projectId);

        assertThat(owner.issuesSummary(schema, projectId)).containsExactly(
                Map.of("title", "second title", "version", "2"));
        assertThat(owner.tasksSummary(schema, projectId)).containsExactly(
                Map.of("state", "ACTIVE", "version", "2"));
        assertThat(owner.specsSummary(schema, projectId)).containsExactly(
                Map.of("status", "VERIFIED", "version", "3"));
        assertThat(owner.deliverablesSummary(schema, projectId)).containsExactly(
                Map.of("target_entity", "SPEC", "kind", "document", "deliverable_ref", "doc:lighting-sheet-v1"));

        List<Map<String, String>> history = owner.historyEntries(schema, writer.author(), secondWriter.author());
        assertThat(history).extracting(row -> row.get("op")).containsExactly("CREATE", "EDIT", "CREATE", "TRANSITION",
                "CREATE", "CREATE", "TRANSITION", "TRANSITION");
        List<String> expectedHistoryOpKeys = List.of(sentOperationKeys.get(0), sentOperationKeys.get(1),
                sentOperationKeys.get(2), sentOperationKeys.get(3), sentOperationKeys.get(4), sentOperationKeys.get(5),
                sentOperationKeys.get(5), sentOperationKeys.get(6));
        assertThat(history).extracting(row -> row.get("operation_key")).containsExactlyElementsOf(expectedHistoryOpKeys);
        assertThat(history.get(0).get("before_data")).isNull();
        assertThat(history.get(2).get("before_data")).isNull();
        assertThat(history.get(4).get("before_data")).isNull();
        assertThat(history.get(5).get("before_data")).isNull();
        assertThat(beforeValues(history.get(1).get("before_data"), "title", "status", "severity", "category", "version"))
                .isEqualTo(issueBefore);
        assertThat(beforeValues(history.get(3).get("before_data"), "title", "state", "version"))
                .isEqualTo(taskBefore);
        assertThat(beforeValues(history.get(6).get("before_data"), "title", "status", "version"))
                .isEqualTo(specBeforeItWasCompleted);
        assertThat(beforeValues(history.get(7).get("before_data"), "title", "status", "version"))
                .isEqualTo(specBeforeItWasVerified);

        List<Map<String, String>> receipts = owner.requestReceiptsSummary(schema, writer.author(), secondWriter.author());
        assertThat(receipts).extracting(row -> row.get("operation_key")).containsExactlyInAnyOrderElementsOf(sentOperationKeys);
        assertThat(receipts).extracting(row -> row.get("operation")).containsExactlyInAnyOrder("SAVE", "SAVE", "SAVE",
                "TRANSITION", "SAVE", "RECORD_DELIVERABLE", "TRANSITION");
    }

    // ---- the deployed server: secrets, restarts, races and logs (E2E-001 .. E2E-013, SEC-009, ADM-025) ----------------------

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0025")
    @Test
    @DisplayName("E2E-005: the token of the admin web and the bearer token of the MCP server are different values, and the admin token is refused by the MCP server (401) while its own bearer is not")
    void adminTokenAndBearerDiffer() throws Exception {
        assertThat(server().process().isAlive()).as("the server runs").isTrue();
        String ofTheAdminWeb = secret("admin", "ledger.admin.token");

        assertThat(ofTheAdminWeb.length()).isGreaterThanOrEqualTo(16);
        assertThat(ofTheAdminWeb).isNotEqualTo(token());
        assertThat(bearerStatus(ofTheAdminWeb)).as("the admin token as a bearer of the MCP server").isEqualTo(401);
        assertThat(bearerStatus(token())).as("the bearer token of the MCP server").isNotEqualTo(401);
    }

    @VeridgerCase({"PG_LEDGER_MCP-TC-E2E-0026", "PG_LEDGER_MCP-TC-E2E-0027", "PG_LEDGER_MCP-TC-E2E-0028"})
    @Test
    @DisplayName("SEC-009 / E2E-013 / E2E-007: after a secret is rotated with secret-set, setup is run again and the server restarts while a client holds a session, the old bearer is refused (401) and the new one accepted, a session with it works, no row is lost or written twice, the rows of every table and the admin token are unchanged, and the same operation key replays the first answer")
    void aRotatedSecretAndARestartKeepEverything() throws Exception {
        String old = token();
        String ofTheAdminWeb = secret("admin", "ledger.admin.token");
        String rotated = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
        assertThat(rotated).isNotEqualTo(ofTheAdminWeb);
        JavaProcess.Result stored = succeeds(cli(false, rotated + "\n", "secret-set", "ledger.mcp.token", "--stdin"));
        assertThat(stored.out() + stored.err()).doesNotContain(rotated);
        assertThat(secret("mcp", "ledger.mcp.token")).isEqualTo(rotated);
        retiredTokens.add(old);

        // the last write before the restart, then setup once more, as an update of the product does, and the restart
        String key = UUID.randomUUID().toString();
        String title = "written before the restart " + key;
        Map<String, Object> input = issueInput(title);
        JsonNode written = writeIssueKeyed(key, input);
        assertThat(written.path("version").asLong()).isEqualTo(1);
        List<Map<String, String>> history = owner.historyIdsAndOperationKeys(schema);
        List<Map<String, String>> receipts = owner.requestReceiptKeysOrdered(schema);
        Map<String, String> digests = tableDigests();
        succeeds(runSetup());
        restartServer();
        assertThat(tableDigests()).as("the digest of every table").isEqualTo(digests);

        assertThat(bearerStatus(old)).as("the old bearer after the restart").isEqualTo(401);
        assertThat(bearerStatus(rotated)).as("the new bearer after the restart").isNotEqualTo(401);
        // the client held its session all the time; a new one works
        closeSession();
        session = McpConnection.open(address(), rotated);
        JsonNode who = data("ledger_whoami", hooked("ledger_whoami", Map.of()));
        assertThat(who.path("author").asString()).isEqualTo(writer.author());

        assertThat(owner.historyIdsAndOperationKeys(schema)).as("no write is lost").isEqualTo(history);
        JsonNode replayed = writeIssueKeyed(key, input);
        assertThat(replayed.path("id").asString()).isEqualTo(written.path("id").asString());
        assertThat(replayed.path("version").asLong()).isEqualTo(written.path("version").asLong());
        assertThat(replayed.path("history_id").asLong()).isEqualTo(written.path("history_id").asLong());
        assertThat(owner.historyIdsAndOperationKeys(schema)).as("no duplicate write").isEqualTo(history);
        assertThat(owner.requestReceiptKeysOrdered(schema)).isEqualTo(receipts);
        assertThat(owner.issuesSummary(schema, projectId)).filteredOn(row -> title.equals(row.get("title"))).hasSize(1);
        assertThat(secret("mcp", "ledger.mcp.token")).isEqualTo(rotated);
        assertThat(secret("admin", "ledger.admin.token")).isEqualTo(ofTheAdminWeb);
        assertThat(tableDigests()).as("the replay writes nothing").isEqualTo(digests);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0029")
    @Test
    @DisplayName("ADM-025: a code set by another process (here code-set of the command line tool) while an MCP session is open is announced to the session as tools/list_changed, and the new tools/list shows UI_UX in the schema of ledger_issue_save")
    void aCodeOfAnotherProcessIsAnnounced() throws Exception {
        assertThat(server().process().isAlive()).as("the server runs").isTrue();
        CountDownLatch changed = new CountDownLatch(1);
        McpConnection watching = McpConnection.open(address(),
                Map.of("Authorization", "Bearer " + token()), _ -> changed.countDown());
        try {
            JavaProcess.Result set = cli(true, null, "code-set", "ISSUE_CATEGORY", "UI_UX", "Interface");
            assertThat(set.exit()).as(set.streams()).isZero();

            // the server looks for a code change of another process every few seconds (ledger.mcp.code-poll-interval); the bound
            // here only ends a run that never gets the notification
            assertThat(changed.await(60, TimeUnit.SECONDS)).as("notifications/tools/list_changed").isTrue();
            Tool issueSave = watching.tools().stream().filter(tool -> "ledger_issue_save".equals(tool.name()))
                    .findFirst().orElseThrow();
            assertThat(String.valueOf(issueSave.inputSchema())).contains("UI_UX");
        } finally {
            closeQuietly(watching);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0030")
    @Test
    @DisplayName("E2E-006: a case that was recorded on an issue is a case of the target after the merge of the issue, and a case that comes after the merge is refused with MERGED_ISSUE")
    void theCasesOfAMergedIssueBelongToTheTarget() throws Exception {
        String target = write("ledger_issue_save", issueInput("merge target")).path("id").asString();
        String source = write("ledger_issue_save", issueInput("merge source")).path("id").asString();
        long recorded = write("ledger_record_case", recurrence(source)).path("case_id").asLong();
        write("ledger_transition", Map.of("entity", "issue", "id", source, "expected_version", 1, "to", "MERGED",
                "merged_into", target, "reason", REASON));

        assertThat(data("ledger_issue", hooked("ledger_issue", Map.of("id", target))).path("cases"))
                .filteredOn(item -> item.path("case_id").asLong() == recorded).singleElement().satisfies(item -> {
                    assertThat(item.path("issue").asString()).isEqualTo(source);
                    assertThat(item.path("observation").asString()).isEqualTo("seen again");
                });

        Map<String, Object> late = new LinkedHashMap<>(recurrence(source));
        late.put("operationKey", UUID.randomUUID().toString());
        assertThat(refusal("ledger_record_case", hooked("ledger_record_case", late))).isEqualTo("MERGED_ISSUE");
    }

    private static Map<String, Object> recurrence(String issue) {
        return Map.of("issue_id", issue, "observation", "seen again", "reason", REASON);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0031")
    @Test
    @DisplayName("E2E-001 / E2E-011: with the settings, the registered driver and the secrets of the instance both the MCP server and the admin web start and answer UP on /healthz, and neither listens on an address other than loopback")
    void bothServicesAreUpOnLoopbackOnly() throws Exception {
        RunningServer running = server();
        List<String> unit = instance.serverArguments(true);
        List<String> arguments = new ArrayList<>();
        for (int i = 0; i < unit.size(); i++) {
            arguments.add(i > 0 && "-jar".equals(unit.get(i - 1)) ? adminJar.toString() : unit.get(i));
        }
        int adminPort = LoopbackPorts.next();
        arguments.add("--server.port=" + adminPort);
        arguments.add("--ledger.jdbc.pool-size=2");
        arguments.addAll(instance.attachmentArguments());
        Path log = work.resolve("admin.log");
        Process adminServer = JavaProcess.start(runs, appEnvironment(), log, arguments);
        processes.add(adminServer);

        awaitHealthy(adminServer, adminPort, log);
        awaitHealthy(running.process(), port, running.log());
        assertLoopbackOnly(port);
        assertLoopbackOnly(adminPort);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0032")
    @Test
    @DisplayName("E2E-012: after refusals that are expected errors (an unsigned write, a wrong bearer, a migrate by the application account) no log and no output of a process holds a token or a password, and none holds a stack trace")
    void logsHoldNoSecretAndNoStackTrace() throws Exception {
        assertThat(refusal("ledger_projects", Map.of())).isEqualTo("HOST_ATTESTATION_REQUIRED");
        assertThat(bearerStatus(UUID.randomUUID().toString())).isEqualTo(401);
        assertThat(cli(true, null, "migrate", "--app-account=" + database.appUser(), "--ledger.schema.name=" + otherSchema).exit())
                .isNotZero();
        Process ofTheServer = server().process();
        close();
        assertThat(ofTheServer.isAlive()).as("the server ended, so its log is complete").isFalse();
        assertLogsAreClean();
        RunningServer started = startServer();
        awaitHealthy(started.process(), port, started.log());
    }

    private void assertLogsAreClean() throws IOException {
        List<String> secrets = new ArrayList<>(retiredTokens);
        secrets.add(token());
        secrets.add(secret("admin", "ledger.admin.token"));
        database.ownerPassword().ifPresent(secrets::add);
        database.appPassword().ifPresent(secrets::add);
        ProgramLogs.assertClean(work, secrets);
    }

    /** The service answers on the loopback address, and on no other address of this host (an own address is refused or unreachable). */
    private static void assertLoopbackOnly(int onPort) throws IOException {
        assertThat(connects(InetAddress.getLoopbackAddress(), onPort)).as("loopback port %d", onPort).isTrue();
        List<InetAddress> others = new ArrayList<>();
        for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!network.isUp()) {
                continue;
            }
            for (InetAddress address : Collections.list(network.getInetAddresses())) {
                if (!address.isLoopbackAddress() && !address.isLinkLocalAddress() && !address.isAnyLocalAddress()) {
                    others.add(address);
                }
            }
        }
        for (InetAddress address : others) {
            assertThat(connects(address, onPort)).as("%s port %d", address.getHostAddress(), onPort).isFalse();
        }
    }

    private static boolean connects(InetAddress address, int onPort) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(address, onPort), 2000);
            return true;
        } catch (IOException refusedOrUnreachable) {
            return false;
        }
    }

    // ---- the end -------------------------------------------------------------------------------------------------

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0034")
    @Test
    @DisplayName("SYS-012: no file of the instance and no output of a process holds a password")
    void noPasswordOnDisk() throws IOException {
        assertNoPasswordOnDisk();
    }

    private void assertNoPasswordOnDisk() throws IOException {
        List<String> offenders = new ArrayList<>();
        List<String> passwords = new ArrayList<>();
        database.ownerPassword().ifPresent(passwords::add);
        database.appPassword().ifPresent(passwords::add);
        try (Stream<Path> files = Files.walk(work)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                // The resident hook program is still alive here (cleanUp ends it) and holds instance.lock for its whole life: on
                // Windows a locked file cannot be read, whatever the reader. A file of no bytes holds no password, and the size
                // of a locked file can be read, so only an empty file is left out; every file with content is read, so a locked
                // file that someone fills fails this test instead of being skipped. The address file with its secret and the
                // log of the program are read while it runs.
                if (Files.size(file) == 0) {
                    continue;
                }
                String content = Files.readString(file, StandardCharsets.ISO_8859_1);
                for (String password : passwords) {
                    if (content.contains(new String(password.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1))) {
                        offenders.add(work.relativize(file).toString());
                    }
                }
            }
        }
        // the paths only: a password is never part of a message
        assertThat(offenders).as("files that hold a password").isEmpty();
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    /**
     * Runs the command line tool as a process. The settings of the instance are the ones the services use: the home of the
     * installation and a pool of two connections. {@code asApplication} puts the password of the application account into
     * the environment of this one process (the owner of {@code migrate} gives its password on the standard input).
     */
    private JavaProcess.Result cli(boolean asApplication, @Nullable String stdin, String... arguments) {
        List<String> all = new ArrayList<>(List.of(arguments));
        all.add("--ledger.secrets.home=" + slash(etc));
        all.add("--ledger.jdbc.pool-size=2");
        all.addAll(instance.attachmentArguments());
        try {
            return JavaProcess.runCli(runs, work.resolve("hook-home"), keys(), asApplication ? appEnvironment() : Map.of(), stdin,
                    PROCESS_SECONDS, cliJar, all.toArray(String[]::new));
        } catch (IOException failure) {
            throw new IllegalStateException("the process of ledger-cli could not be run", failure);
        }
    }

    /**
     * The hook as a host starts it: the light client, whose word start starts the resident program of this test. The home folder
     * of the process is a folder of the test, so the real home folder is never touched and the program is found again by the next
     * call; {@link #cleanUp} ends it.
     */
    private JavaProcess.Result hook(Path keyFolder, String stdin, String... arguments) throws IOException {
        return JavaProcess.runHook(runs, work.resolve("hook-home"), keyFolder, stdin, 60, hookJar, arguments);
    }

    /** The password of the owner account, which migrate and setup read from their standard input. */
    private String ownerPassword() {
        return database.ownerPassword().orElseThrow(() -> new IllegalStateException(
                "the system test needs the password file of the owner (ledger.test.jdbc-password-file)"));
    }

    /** The bearer token of the MCP server that is in force. */
    private String token() throws IOException {
        return secret("mcp", "ledger.mcp.token");
    }

    /** The secret as the file of the installation holds it. */
    private String secret(String folder, String name) throws IOException {
        return Files.readString(etc.resolve("secrets").resolve(folder).resolve(name), StandardCharsets.UTF_8).strip();
    }

    /** The environment of a process that connects as the application account: its password, as the settings bind it. */
    private Map<String, String> appEnvironment() {
        Map<String, String> environment = new LinkedHashMap<>();
        database.appPassword().ifPresent(password -> environment.put(PASSWORD_VARIABLE, password));
        return environment;
    }

    /** The call as the model makes it, run through the hook jar as Claude Code does: what comes back is what is sent. */
    private Map<String, Object> hooked(String tool, Map<String, Object> input) throws IOException {
        return hookedAs(writer, tool, input);
    }

    private Map<String, Object> hookedAs(Writer as, String tool, Map<String, Object> input) throws IOException {
        String event = mapper.writeValueAsString(Map.of("tool_name", "mcp__ledger__" + tool, "tool_input", input,
                "session_id", as.sessionId()));
        JavaProcess.Result run = hook(keys(), event, as.hookClient());
        assertThat(run.exit()).as(run.streams()).isZero();
        JsonNode updated = mapper.readTree(run.out()).path("hookSpecificOutput").path("updatedInput");
        assertThat(updated.isObject()).as("the hook answered %s", run.out()).isTrue();
        Map<String, Object> sent = members(updated);
        // the hook signs: the token is ala5.<version>.<author>.<tool>... with the version of the hook build and the author as
        // unpadded base64url in its second and third parts
        String token = String.valueOf(sent.get("_hostAttestation"));
        String[] parts = token.split("[.]", -1);
        assertThat(parts).hasSize(9);
        assertThat(parts[0]).isEqualTo("ala5");
        assertThat(new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8))
                .isEqualTo(System.getProperty("ledger.test.project-version"));
        assertThat(new String(Base64.getUrlDecoder().decode(parts[2]), StandardCharsets.UTF_8)).isEqualTo(as.author());
        assertThat(new String(Base64.getUrlDecoder().decode(parts[3]), StandardCharsets.UTF_8)).isEqualTo(tool);
        return sent;
    }

    /** The value of the line of the output of the hook command host-key that starts with {@code prefix}. */
    private static String printedLine(String output, String prefix) {
        return output.lines().filter(line -> line.startsWith(prefix)).findFirst()
                .orElseThrow(() -> new AssertionError("no line " + prefix + " in: " + output)).substring(prefix.length()).strip();
    }

    private JsonNode write(String tool, Map<String, Object> input) throws IOException {
        return writeAs(writer, tool, input);
    }

    /** Archives the cue sheet as a file that a session of Codex sends with the attachment commands; answers the attachment. */
    private String archiveCueSheet(Writer as, String text) throws IOException {
        Path file = Files.writeString(work.resolve("cue-sheet.txt"), text, StandardCharsets.UTF_8);
        JavaProcess.Result prepared = cli(false, null, "attachments-prepare", file.toString());
        assertThat(prepared.exit()).as(prepared.streams()).isZero();
        JsonNode begun = data("artifact_begin", hookedAs(as,
                "artifact_begin", Map.of("operationKey", UUID.randomUUID().toString(),
                        "files", List.of(mapper.readTree(prepared.out())))));
        String uploadId = begun.path("files").get(0).path("uploadId").asString();
        String uploadTicket = begun.path("files").get(0).path("uploadTicket").asString();
        Path ticketFile = Files.writeString(work.resolve("cue-sheet.txt.ticket"), uploadTicket + "\n", StandardCharsets.UTF_8);
        JavaProcess.Result sent = cli(false, null, "attachments-send", file.toString(), "--upload-id=" + uploadId,
                "--upload-ticket-file=" + ticketFile,
                "--url=" + address());
        assertThat(sent.exit()).as(sent.streams()).isZero();
        String attachmentId = begun.path("attachmentId").asString();
        JsonNode finished = data("artifact_finish", hookedAs(as,
                "artifact_finish", Map.of("attachmentId", attachmentId)));
        assertThat(finished.path("attachmentId").asString()).isEqualTo(attachmentId);
        return attachmentId;
    }

    /** The notes of the first author on the review, sent as text through the MCP tool. */
    private String reviewNotes() throws IOException {
        byte[] notes = "The cue sheet was checked.".getBytes(StandardCharsets.UTF_8);
        String sha256;
        try {
            sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(notes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("every Java has SHA-256", impossible);
        }
        JsonNode begun = data("artifact_begin", hooked("artifact_begin", Map.of("operationKey", UUID.randomUUID().toString(),
                "files", List.of(Map.of("fileName", "review.txt", "mediaType", "text/plain", "size", notes.length, "sha256", sha256)))));
        data("artifact_chunk", Map.of("uploadId", begun.path("files").get(0).path("uploadId").asString(), "sequence", 0,
                "data", Base64.getEncoder().encodeToString(notes), "chunkSha256", sha256));
        String attachmentId = begun.path("attachmentId").asString();
        data("artifact_finish", hooked("artifact_finish", Map.of("attachmentId", attachmentId)));
        return attachmentId;
    }

    private JsonNode writeAs(Writer as, String tool, Map<String, Object> input) throws IOException {
        String operationKey = UUID.randomUUID().toString();
        Map<String, Object> keyed = new LinkedHashMap<>(input);
        keyed.put("operationKey", operationKey);
        Map<String, Object> sent = hookedAs(as, tool, keyed);
        assertThat(sent.get("operationKey")).as("the hook leaves the operationKey as given").isEqualTo(operationKey);
        sentOperationKeys.add(operationKey);
        return data(tool, sent);
    }

    /** Closes the clients and ends the server processes; safe to call again. */
    private void close() {
        closeSession();
        processes.reversed().forEach(JavaProcess::stop);
    }

    /** Closes the session of the first author, if there is one. */
    private void closeSession() {
        if (session != null) {
            closeQuietly(session);
            session = null;
        }
    }

    private static void closeQuietly(McpConnection mcp) {
        try {
            mcp.client().closeGracefully();
        } catch (RuntimeException failure) {
            // the server is stopped next, or stopped already; a client that cannot close gracefully holds nothing the test needs
            System.err.println("an MCP client of the test did not close gracefully: " + failure);
        }
    }

    /**
     * Starts the packaged MCP server with the arguments of its rendered service definition and the log file of this start. A start
     * writes a log of its own: an earlier log is never truncated, so the logs of the whole run can be read at its end.
     */
    private RunningServer startServer() throws IOException {
        List<String> rendered = renderedArguments();
        List<String> arguments = new ArrayList<>();
        for (int i = 0; i < rendered.size(); i++) {
            String argument = rendered.get(i);
            // the jar of the rendered service definition is the built jar; every other argument is the service's own
            arguments.add(i > 0 && "-jar".equals(rendered.get(i - 1)) ? mcpJar.toString() : argument);
        }
        arguments.add("--ledger.jdbc.pool-size=2");
        arguments.addAll(instance.attachmentArguments());
        arguments.addAll(instance.mcpChunkArguments());
        Path log = work.resolve(serverStarts == 0 ? "server.log" : "server-" + serverStarts + ".log");
        serverStarts++;
        RunningServer started = new RunningServer(JavaProcess.start(runs, appEnvironment(), log, arguments), log);
        processes.add(started.process());
        server = started;
        return started;
    }

    /** Ends the MCP server (the sessions of its clients stay open on the client side) and starts it again with the same settings. */
    private void restartServer() throws Exception {
        Process running = server().process();
        JavaProcess.stop(running);
        assertThat(running.isAlive()).as("the server process has ended").isFalse();
        RunningServer started = startServer();
        awaitHealthy(started.process(), port, started.log());
    }

    /** The status code of an MCP request with this bearer token and no session: 401 for a token the server does not know. */
    private int bearerStatus(String bearer) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(address())
                .timeout(Waits.STUCK).header("Authorization", "Bearer " + bearer)
                .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}")).build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    /** Saves an issue with {@code input} under an operation key of the caller's choice, signed by the hook as the author of the first host. */
    private JsonNode writeIssueKeyed(String operationKey, Map<String, Object> input) throws IOException {
        String tool = "ledger_issue_save";
        Map<String, Object> keyed = new LinkedHashMap<>(input);
        keyed.put("operationKey", operationKey);
        return data(tool, hooked(tool, keyed));
    }

    /** The input that creates an issue with this title in the project of the test. */
    private Map<String, Object> issueInput(String title) {
        return new LinkedHashMap<>(Map.of("project_id", projectId, "title", title, "category", "ARC", "severity", "P2",
                "symptom", "symptom of the issue", "root_cause", "cause of the issue", "reason", REASON));
    }

    /** The digest of the rows of every table of the schema (the rows as text, in the order of that text), by table. */
    private Map<String, String> tableDigests() {
        Map<String, String> digests = new LinkedHashMap<>();
        for (String name : owner.baseTableNames(schema)) {
            // the open uploads expire by themselves (the reaper of the server removes them after their time to live), so
            // their table is no state of the data that a restart must keep
            if ("upload_staging".equals(name)) {
                continue;
            }
            digests.put(name, owner.tableDigest(schema, name));
        }
        return digests;
    }

    /** Polls {@code /healthz} of the process on the port until it answers UP; fails at once when the process ends (with its log). */
    private void awaitHealthy(Process process, int onPort, Path log) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + onPort + "/healthz"))
                .timeout(Waits.STUCK).build();
        AtomicReference<String> last = new AtomicReference<>("no answer yet");
        boolean healthy;
        try (HttpClient http = HttpClient.newHttpClient()) {
            healthy = Waits.until(Duration.ofSeconds(PROCESS_SECONDS), () -> {
                assertThat(process.isAlive()).as("the process ended with exit %s; its log:\n%s", process.isAlive() ? "-" : process.exitValue(),
                        JavaProcess.tail(JavaProcess.text(log)))
                        .isTrue();
                try {
                    HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                    last.set(response.statusCode() + " " + response.body());
                    return response.statusCode() == 200 && response.body().contains("UP");
                } catch (IOException notYet) {
                    last.set(notYet.getClass().getSimpleName());
                    return false;
                }
            });
        }
        if (healthy) {
            return;
        }
        throw new AssertionError("the process was not healthy in " + PROCESS_SECONDS + " seconds (last: " + last.get()
                + "); its log:\n" + JavaProcess.tail(JavaProcess.text(log)));
    }

    private List<Map<String, String>> schemaHistory(String name) {
        return owner.schemaHistory(name);
    }

    /** The privileges the application account holds on a table of the schema (information_schema, ANSI). */
    private List<String> privileges(String table) {
        return owner.tablePrivileges(schema, table, database.appUser());
    }

    /** The named keys of the JSON text of a before_data, as text. */
    private Map<String, String> beforeValues(String json, String... keys) {
        assertThat(json).as("the before_data of the history row of a change").isNotNull();
        JsonNode node = mapper.readTree(json);
        Map<String, String> values = new LinkedHashMap<>();
        for (String key : keys) {
            values.put(key, node.path(key).asString());
        }
        return values;
    }

    private static String slash(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/');
    }

    private static Path jar(String property) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("the system property " + property + " is not set (the build of ledger-system-test passes it)");
        }
        Path path = Path.of(value);
        assertThat(path).as("the jar of %s", property).isRegularFile();
        return path;
    }
}
