// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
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
 * path. Every product jar runs as a separate Java process (see {@link JavaProcess} for why); the steps depend on each other
 * and run in the order of their ids, the way an installation does, and one temporary instance home holds what the product
 * writes. The platform of the host chooses the layout of {@code render-deploy} ({@link InstalledInstance}): on Windows it
 * needs drive paths and is skipped without them. No test profile is activated.
 *
 * <p>Install steps that are not run here are listed in section 21 of the test cases ({@code prepare-host} needs an elevated
 * prompt for the ACLs, WinSW and {@code sc.exe} are not run).
 */
@VeridgerKind("E2E")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PackagedProductSystemTest {

    private static final Pattern SCHEMA_ACCOUNT = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,29}");
    private static final String REASON = "a reason that is long enough";
    /** The environment variable of the product that binds to {@code ledger.jdbc.password} (Spring relaxed binding). */
    private static final String PASSWORD_VARIABLE = "LEDGER_JDBC_PASSWORD";
    private static final int PROCESS_SECONDS = 180;
    /** The rounds of the race of a merge and a case against the deployed server (E2E-006). */
    private static final int RACE_ROUNDS = 20;

    /** A start of the MCP server and the log of this start. */
    private record RunningServer(Process process, Path log) {}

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
    private final int port = freePort();
    private final StepFact<List<String>> serverArguments = new StepFact<>("SYS-001");
    /** The bearer token of the MCP server that is in force; SEC-009 rotates it. */
    private final StepFact<String> token = new StepFact<>("SYS-002");
    private final String secondHostId = "rev" + UUID.randomUUID().toString().substring(0, 8);
    private final String secondAuthor = "codex:" + secondHostId;
    /** The last start of the MCP server. */
    private final StepFact<RunningServer> server = new StepFact<>("SYS-006");
    /** Every server process of the class in the order of the starts, those that ended included. */
    private final List<Process> processes = new ArrayList<>();
    /** The session of the first author; the cases that restart the server open it again. */
    private final StepFact<McpSyncClient> session = new StepFact<>("SYS-007 (or SEC-009, E2E-013 or E2E-007, which open the session again)");
    private final StepFact<ToolDescriptionContract.Texts> descriptions = new StepFact<>("tool-description-contract");
    /** The log of every start of the MCP server and of the admin web, one file for each start (a start never truncates an earlier log). */
    private final List<Path> serverLogs = new ArrayList<>();
    private int serverStarts;

    // the facts of the steps that later steps need
    private final String projectId = "sysproj";
    private final String hostId = "sys" + UUID.randomUUID().toString().substring(0, 8);
    private final String author = "claude:" + hostId;
    /** Whether a step started the resident program of the hook, which {@link #cleanUp} then ends. */
    private boolean hookStarted;
    private final List<String> sentOperationKeys = new ArrayList<>();
    private final StepFact<Map<String, String>> issueBeforeEdit = new StepFact<>("SYS-007");
    private final StepFact<Map<String, String>> taskBeforeTransition = new StepFact<>("SYS-007");
    private final StepFact<Map<String, String>> specBeforeComplete = new StepFact<>("SYS-007");
    private final StepFact<Map<String, String>> specBeforeVerify = new StepFact<>("SYS-007");
    private final StepFact<List<Map<String, String>>> schemaHistoryAfterMigrate = new StepFact<>("SYS-004");
    private int historyRowsAfterWrites;
    private int receiptsAfterWrites;
    private final StepFact<String> adminToken = new StepFact<>("E2E-005");
    private final List<String> retiredTokens = new ArrayList<>();
    private final String restartKey = UUID.randomUUID().toString();
    private static final String RESTART_TITLE = "written before the restart";
    private final Map<String, Object> restartInput = issueInput(RESTART_TITLE);
    private final StepFact<JsonNode> restartResult = new StepFact<>("E2E-013");

    /** The one instance of the class (its lifecycle is that of the class), over one directory. */
    PackagedProductSystemTest(@TempDir Path work) throws IOException {
        this.work = work;
        // the platform of the host (Linux or Windows) decides how the instance is rendered; the test is skipped
        // where the temporary directory cannot hold the Windows layout
        instance = InstalledInstance.on(work);
        etc = instance.etc();
        runs = Files.createDirectories(work.resolve("runs"));
    }

    @BeforeAll
    void theApplicationAccountIsAPlainName() {
        assertThat(SCHEMA_ACCOUNT.matcher(database.appUser()).matches()).as("the application account is a plain name").isTrue();
    }

    @AfterAll
    void cleanUp() {
        // also when a step failed: no process and no schema is left (SYS-011 does the same and checks it); every part is
        // tried, and what could not be cleaned fails the class
        assertAll("the clean-up",
                () -> {
                    if (hookStarted) {
                        assertThat(hook(keys(), "", "stop").exit()).as("the resident hook program is stopped").isZero();
                    }
                },
                this::close,
                () -> owner.dropSchemaIfExists(schema),
                () -> owner.dropSchemaIfExists(otherSchema));
    }

    /** The folder of the keys of the hook. */
    private Path keys() {
        return work.resolve("keys");
    }

    // ---- the installation path -----------------------------------------------------------------------------------

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0011")
    @Test
    @Order(1)
    @DisplayName("SYS-001 / SPL-008: render-deploy writes the settings and the service definition of an instance")
    void renderDeploy() throws IOException {
        List<String> command = new ArrayList<>(List.of("render-deploy"));
        command.addAll(instance.renderArguments(slash(JavaProcess.java()), database.url(), database.appUser(), schema, port));
        JavaProcess.Result result = cli(false, null, command.toArray(String[]::new));
        assertThat(result.exit()).as(result.streams()).isZero();
        String application = Files.readString(etc.resolve("application.yaml"));
        assertThat(application).contains(database.url()).contains(database.appUser()).contains(schema);
        assertThat(Files.readString(etc.resolve("mcp.yaml"))).contains("port: " + port);
        List<String> rendered = instance.serverArguments();
        assertThat(rendered).contains("-jar");
        assertThat(rendered.getLast()).startsWith("--spring.config.import=").contains("optional:configtree:");
        // SPL-008: the MCP server imports the folders common and mcp of the secrets as trees of their own, not the secret directory
        // and not the folder of the admin web; the key files of the attachments are beside the secrets, in no tree
        assertThat(rendered.getLast()).contains(slash(etc) + "/secrets/common/,optional:configtree:" + slash(etc) + "/secrets/mcp/")
                .doesNotContain("/secrets/admin").doesNotContain("/secrets/tool").doesNotEndWith("/secrets/");
        // the file names the path of a real installation on Linux (the files are below a root), not the path of this host
        assertThat(application).contains(instance.renderedEtc() + "/attachment-keys").doesNotContain("/secrets/attachment-keys");
        serverArguments.set(rendered);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0012")
    @Test
    @Order(2)
    @DisplayName("SYS-002 / SPL-008: token-generate stores the token of the agents in the secret directory and keeps it")
    void tokenGenerate() throws IOException {
        JavaProcess.Result first = cli(false, null, "token-generate", "ledger.mcp.token");
        assertThat(first.exit()).as(first.streams()).isZero();
        Path file = etc.resolve("secrets").resolve("mcp").resolve("ledger.mcp.token");
        assertThat(file).isRegularFile();
        String generated = Files.readString(file, StandardCharsets.UTF_8).strip();
        assertThat(generated.length()).isGreaterThanOrEqualTo(16);
        assertThat(first.out() + first.err()).doesNotContain(generated);
        JavaProcess.Result again = cli(false, null, "token-generate", "ledger.mcp.token");
        assertThat(again.exit()).as(again.streams()).isZero();
        assertThat(Files.readString(file, StandardCharsets.UTF_8).strip()).isEqualTo(generated);
        token.set(generated);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0013")
    @Test
    @Order(3)
    @DisplayName("SYS-003: driver-register registers the PostgreSQL driver jar from the driver directory")
    void driverRegister() throws Exception {
        Path source = Path.of(System.getProperty("ledger.test.postgres-jar"));
        // prepare-host puts the driver jar into this directory on a host (it needs an elevated prompt for the ACLs). The product
        // does not look at who may write the jar or its directory (the personal edition trusts the whole PC), so the directory and
        // the jar are plain files of the temporary folder.
        Path drivers = Files.createDirectories(etc.resolve("drivers"));
        Path copy = Files.createFile(drivers.resolve(source.getFileName()));
        Files.write(copy, Files.readAllBytes(source));
        JavaProcess.Result result = cli(false, null, "driver-register", "--jar=" + copy, "--class=org.postgresql.Driver");
        assertThat(result.exit()).as(result.streams()).isZero();
        String registration = Files.readString(etc.resolve("driver-state").resolve("jdbc-driver.yaml"));
        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(copy)));
        assertThat(registration).contains("org.postgresql.Driver").containsIgnoringCase(sha256);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0014")
    @Test
    @Order(4)
    @DisplayName("SYS-004: migrate as the owner account creates the schema, applies the files and grants the application account")
    void migrateAsOwner() {
        String ownerPassword = database.ownerPassword().orElseThrow(() -> new IllegalStateException(
                "the system test needs the password file of the owner (ledger.test.jdbc-password-file): migrate reads "
                        + "the password of the owner account from its standard input"));
        JavaProcess.Result result = cli(false, ownerPassword + "\n", "migrate", "--owner-account=" + database.user(),
                "--stdin", "--app-account=" + database.appUser());
        assertThat(result.exit()).as(result.streams()).isZero();

        assertThat(owner.schemaExists(schema)).isTrue();
        List<String> tables = owner.tableNames(schema);
        assertThat(tables).contains("project", "issue", "spec", "task", "milestone_criterion", "deliverable", "history",
                "request_receipt", "session_key", "session_token", "session_grant", "host_key", "schema_history");
        List<Map<String, String>> migrated = schemaHistory(schema);
        assertThat(migrated).hasSize(ShippedMigrations.count()).allSatisfy(row -> assertThat(row.get("outcome"))
                .isEqualTo("SUCCEEDED"));
        schemaHistoryAfterMigrate.set(migrated);
        assertThat(privileges("history")).containsExactlyInAnyOrder("SELECT", "INSERT");
        assertThat(privileges("issue")).contains("SELECT", "INSERT", "UPDATE").doesNotContain("DELETE");
        assertThat(privileges("spec")).contains("SELECT", "INSERT", "UPDATE").doesNotContain("DELETE");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0015")
    @Test
    @Order(5)
    @DisplayName("SYS-005: the owner sets up the project, registers the host key that the hook printed and grants directly for two sessions with the commands of the product")
    void ownerSetup() throws IOException {
        // The real installation in its order (ATA-036, ATA-037): prepare-host makes the folders (it is not run here: it needs an
        // elevated prompt for the ACLs, section 21), then setup makes the first attachment key (its folder, owner-only, if it is not
        // there), writes ledger.attachments.active-key-id into local.yaml and adds the seed codes. The server makes neither the key
        // folder nor a key, so without this step the packaged server stops at its start check with ARTIFACT_KEY_MISSING.
        String ownerPassword = database.ownerPassword().orElseThrow(() -> new IllegalStateException(
                "the system test needs the password file of the owner (ledger.test.jdbc-password-file): setup reads "
                        + "the password of the owner account from its standard input"));
        JavaProcess.Result setup = cli(true, ownerPassword + "\n", "setup", "--owner-account=" + database.user(), "--stdin",
                "--app-account=" + database.appUser());
        assertThat(setup.exit()).as(setup.streams()).isZero();
        assertThat(Files.readString(etc.resolve("local.yaml"))).contains("ledger.attachments.active-key-id");

        JavaProcess.Result project = cli(true, null, "project-add", projectId, "SYSTEST", "SystemTest");
        assertThat(project.exit()).as(project.streams()).isZero();
        // setup added the seed codes; the owner sets the one the issues use (a new name of the seed code ARC)
        JavaProcess.Result code = cli(true, null, "code-set", "ISSUE_CATEGORY", "ARC", "Architecture");
        assertThat(code.exit()).as(code.streams()).isZero();

        JavaProcess.Result granted = cli(true, null, "grant", author, projectId, "issue_create",
                "issue_update", "milestone_create", "milestone_update", "spec_create", "spec_update", "adr_create",
                "adr_update", "task_create", "task_update", "criterion_create", "criterion_update", "deliverable_create",
                "deliverable_update", "verification_record", "verify", "read");
        assertThat(granted.exit()).as(granted.streams()).isZero();
        JavaProcess.Result listed = cli(true, null, "grants", author);
        assertThat(listed.exit()).as(listed.streams()).isZero();
        assertThat(listed.out()).contains(author, projectId, "issue_create", "spec_update", "task_create",
                "deliverable_create", "verify", "read");

        // the hook of this PC prints the host key for the server name of the host (ledger); the owner compares the fingerprint
        // and registers the key. Every session of this PC is proven by it, the grants decide what a session may do
        // the installation starts the resident program of the hook (the word start) before the first call, which then finds it
        // running: no step depends on how long a cold start takes on a loaded machine
        hookStarted = true;
        JavaProcess.Result started = hook(keys(), "", "start");
        assertThat(started.exit()).as(started.streams()).isZero();
        JavaProcess.Result printed = hook(keys(), "", "host-key", "ledger");
        assertThat(printed.exit()).as(printed.streams()).isZero();
        String publicKey = printedLine(printed.out(), "public-key: ");
        String fingerprint = printedLine(printed.out(), "fingerprint: ");
        assertThat(printedLine(printed.out(), "server: ")).isEqualTo("ledger");
        JavaProcess.Result registered = cli(true, null, "host-key-register", "system-pc", publicKey, fingerprint);
        assertThat(registered.exit()).as(registered.streams()).isZero();
        JavaProcess.Result keyList = cli(true, null, "host-key-list");
        assertThat(keyList.exit()).as(keyList.streams()).isZero();
        assertThat(keyList.out()).contains("system-pc", fingerprint);

        JavaProcess.Result secondGranted = cli(true, null, "grant", secondAuthor, projectId, "spec_create",
                "spec_update", "deliverable_create");
        assertThat(secondGranted.exit()).as(secondGranted.streams()).isZero();
    }

    // ---- the server ----------------------------------------------------------------------------------------------

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0016")
    @Test
    @Order(6)
    @DisplayName("SYS-006: the packaged server starts with the registered driver, the schema guard and the application account; mcp-check passes")
    void serverStartsAndMcpCheckPasses() throws Exception {
        RunningServer started = startServer();

        awaitHealthy(started.process(), port, started.log());
        JavaProcess.Result check = cli(false, null, "mcp-check", "--url=http://127.0.0.1:" + port + "/mcp");
        assertThat(check.exit()).as(check.streams()).isZero();
        assertThat(check.out()).contains("/mcp");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0017")
    @Test
    @Order(7)
    @DisplayName("SYS-007: direct hook-stamped writes, independent spec verification across two sessions, whoami and read tools work against the packaged server")
    void signedWritesAndReads() throws IOException {
        assertThat(server.get().process().isAlive()).as("the server runs").isTrue();
        McpSyncClient client = openClientWithBearer(token.get());
        session.set(client);

        JsonNode created = write("ledger_issue_save", Map.of("project_id", projectId, "title", "first title",
                "category", "ARC", "severity", "P2", "symptom", "symptom of the issue",
                "root_cause", "cause of the issue", "reason", REASON));
        String issueId = created.path("id").asString();
        assertThat(created.path("version").asLong()).isEqualTo(1);
        assertThat(created.path("author").asString()).isEqualTo(author);
        issueBeforeEdit.set(owner.issueSnapshot(schema, issueId));

        JsonNode edited = write("ledger_issue_save", Map.of("id", issueId, "expected_version", 1,
                "title", "second title", "reason", REASON));
        assertThat(edited.path("version").asLong()).isEqualTo(2);

        JsonNode task = write("ledger_task_save", Map.of("project_id", projectId, "title", "the task",
                "purpose", "purpose of the task", "success_condition", "success of the task", "reason", REASON));
        String taskId = task.path("id").asString();
        assertThat(task.path("version").asLong()).isEqualTo(1);
        taskBeforeTransition.set(owner.taskSnapshot(schema, taskId));

        JsonNode transitioned = write("ledger_transition", Map.of("entity", "task", "id", taskId, "expected_version", 1,
                "to", "ACTIVE", "reason", REASON));
        assertThat(transitioned.path("to").asString()).isEqualTo("ACTIVE");
        assertThat(transitioned.path("version").asLong()).isEqualTo(2);

        JsonNode secondWho = call(client, "ledger_whoami", hookedAs("codex", secondHostId, secondAuthor, "ledger_whoami", Map.of()));
        assertThat(secondWho.path("author").asString()).isEqualTo(secondAuthor);
        assertThat(secondWho.path("grants").toString()).contains("spec_update", "deliverable_create", projectId);

        JsonNode spec = writeAs("codex", secondHostId, secondAuthor, "ledger_spec_save", Map.of("project_id", projectId,
                "title", "scene lighting spec", "summary", "universal spec summary",
                "acceptance_criteria", "approved lighting cue sheet", "reason", REASON));
        String specId = spec.path("id").asString();
        assertThat(spec.path("version").asLong()).isEqualTo(1);
        assertThat(spec.path("author").asString()).isEqualTo(secondAuthor);
        specBeforeComplete.set(owner.specSnapshot(schema, specId));

        String cueSheet = "Cue sheet for the final scene.";
        String cueSheetAttachment = archiveEvidence("codex", secondHostId, secondAuthor, "cue-sheet.txt", cueSheet);
        JsonNode deliverable = writeAs("codex", secondHostId, secondAuthor, "ledger_record_deliverable", Map.of("target_entity", "spec",
                "target_id", specId, "kind", "document", "deliverable_ref", "doc:lighting-sheet-v1",
                "summary", "final lighting cue sheet", "mark_done", true, "reason", REASON,
                "attachment_id", cueSheetAttachment));
        assertThat(deliverable.path("target_state").asString()).isEqualTo("COMPLETED");
        assertThat(deliverable.path("version").asLong()).isEqualTo(2);
        specBeforeVerify.set(owner.specSnapshot(schema, specId));

        JsonNode files = call(client, "artifact_status", hooked("artifact_status",
                Map.of("attachmentId", cueSheetAttachment))).path("files");
        assertThat(files).hasSize(1);
        Path savedCue = work.resolve("downloaded-cues.txt");
        download(cueSheetAttachment, files.get(0).path("seq").asInt(), savedCue);
        assertThat(Files.readString(savedCue)).isEqualTo(cueSheet);
        String reviewAttachment = archiveEvidence("claude", hostId, author, "review.txt", "The cue sheet was checked.");
        JsonNode verifiedSpec = write("ledger_review", Map.of("entity", "spec", "id", specId, "expected_version", 2,
                "to", "VERIFIED", "attachment_id", reviewAttachment, "reason", REASON));
        assertThat(verifiedSpec.path("to").asString()).isEqualTo("VERIFIED");
        assertThat(verifiedSpec.path("version").asLong()).isEqualTo(3);

        JsonNode who = call(client, "ledger_whoami", hooked("ledger_whoami", Map.of()));
        assertThat(who.path("author").asString()).isEqualTo(author);
        assertThat(who.path("grants").toString()).contains("issue_create", "spec_update", "task_create", "deliverable_create", "verify",
                "read", projectId);

        JsonNode specDetail = call(client, "ledger_spec", hooked("ledger_spec", Map.of("id", specId)));
        assertThat(specDetail.path("status").asString()).isEqualTo("VERIFIED");
        assertThat(specDetail.path("deliverables")).hasSize(1);
        assertThat(specDetail.path("deliverables").get(0).path("attachment_id").asString()).isEqualTo(cueSheetAttachment);

        assertThat(failureCode("ledger_spec", hookedAs("codex", secondHostId, secondAuthor, "ledger_spec", Map.of("id", specId))))
                .isEqualTo("SESSION_NOT_GRANTED");

        JsonNode history = call(client, "ledger_history", hooked("ledger_history", Map.of("project", projectId, "include_before", true)));
        List<String> ops = new ArrayList<>();
        history.path("items").forEach(item -> ops.add(item.path("op").asString()));
        assertThat(ops).containsExactly("CREATE", "EDIT", "CREATE", "TRANSITION", "CREATE", "CREATE",
                "TRANSITION", "TRANSITION");
        assertThat(history.path("items").get(1).path("before_data").path("title").asString()).isEqualTo("first title");
        assertThat(history.path("items").get(7).path("attachment_id").asString()).isEqualTo(reviewAttachment);
        assertThat(call(client, "ledger_projects", hooked("ledger_projects", Map.of())).path("items").toString()).contains(projectId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0018")
    @Test
    @Order(8)
    @DisplayName("Uploads 95 original files through Spring Boot multipart and seals one attachment with MCP")
    void uploadsOriginalFilesAsOneAttachment() throws Exception {
        McpSyncClient client = session.get();
        Path originals = Files.createDirectory(work.resolve("originals"));
        List<String> names = new ArrayList<>();
        List<byte[]> bytes = new ArrayList<>();
        for (int seq = 0; seq < 95; seq++) {
            String name = "근거 " + seq + ".bin";
            byte[] contents = sampleBytes(seq);
            Files.write(originals.resolve(name), contents);
            names.add(name);
            bytes.add(contents);
        }
        Path list = Files.writeString(originals.resolve("paths.txt"), "\uFEFF" + String.join("\n", names));
        JavaProcess.Result plan = cli(false, null, "attachments-upload", "plan", "--file-list=" + list,
                "--operation-key=" + UUID.randomUUID());
        JsonNode begun = begin(plan);
        assertThat(begun.path("files").size()).isEqualTo(95);

        String attachmentId = begun.path("attachmentId").asString();
        String uploadId = begun.path("files").get(0).path("uploadId").asString();
        String uploadTicket = begun.path("files").get(0).path("uploadTicket").asString();
        assertThat(uploadTicket).isNotBlank();
        byte[] first = Arrays.copyOf(bytes.getFirst(), 2);
        assertMultipartGuards(uploadId, uploadTicket, first);
        call(client, "artifact_chunk", Map.of("uploadId", uploadId, "sequence", 0,
                "data", Base64.getEncoder().encodeToString(first), "chunkSha256", sha(first)));

        Path staging = originals.resolve("staging.json");
        Files.writeString(staging, mapper.writeValueAsString(begun));
        String[] send = {"attachments-upload", "send", "--file-list=" + list, "--staging=" + staging,
                "--url=http://127.0.0.1:" + port + "/mcp"};
        JavaProcess.Result uploaded = cli(false, null, send);
        assertThat(uploaded.exit()).as(uploaded.streams()).isZero();
        assertThat(uploaded.out()).doesNotContain(uploadId, uploadTicket);
        JsonNode receipt = mapper.readTree(uploaded.out());
        assertThat(receipt.path("attachmentId").asString()).isEqualTo(attachmentId);
        assertThat(receipt.path("files").size()).isEqualTo(95);
        JavaProcess.Result retried = cli(false, null, send);
        assertThat(retried.exit()).as(retried.streams()).isZero();
        assertThat(mapper.readTree(retried.out())).isEqualTo(receipt);
        JsonNode sealed = call(client, "artifact_finish", hooked("artifact_finish", Map.of("attachmentId", attachmentId)));
        assertThat(sealed.path("attachmentId").asString()).isEqualTo(attachmentId);
        assertThat(sealed.path("files").size()).isEqualTo(95);
        for (int seq = 0; seq < bytes.size(); seq++) {
            JsonNode file = sealed.path("files").get(seq);
            assertThat(file.path("fileName").asString()).isEqualTo(names.get(seq));
            assertThat(file.path("sha256").asString()).isEqualTo(sha(bytes.get(seq)));
            assertThat(file.path("size").asLong()).isEqualTo(bytes.get(seq).length);
        }
        for (int seq : List.of(0, 1, 94)) {
            Path saved = work.resolve("downloaded-" + seq + ".bin");
            download(attachmentId, seq, saved);
            assertThat(Files.readAllBytes(saved)).isEqualTo(bytes.get(seq));
        }
        // a file of 0 bytes goes through attachments-send as no chunk at all and is sealed by artifact_finish
        String emptyAttachment = archiveEvidence("claude", hostId, author, "empty.txt", "");
        Path emptySaved = work.resolve("downloaded-empty.bin");
        download(emptyAttachment, 0, emptySaved);
        assertThat(Files.readAllBytes(emptySaved)).isEmpty();
    }

    private void download(String attachmentId, int seq, Path target) throws IOException {
        JsonNode plan = call(session.get(), "artifact_read",
                hooked("artifact_read", Map.of("attachmentId", attachmentId, "seq", seq)));
        assertThat(plan.has("text")).isFalse();
        assertThat(plan.has("data")).isFalse();
        Path serialized = Files.writeString(work.resolve("download-plan.json"), mapper.writeValueAsString(plan));
        try {
            JavaProcess.Result result = cli(false, null, "attachments-download", "--plan=" + serialized, "--out=" + target,
                    "--url=http://127.0.0.1:" + port + "/mcp");
            assertThat(result.exit()).as(result.streams()).isZero();
            assertThat(result.out()).doesNotContain(plan.path("downloadTicket").asString());
            JsonNode receipt = mapper.readTree(result.out());
            assertThat(receipt.path("path").asString()).isEqualTo(target.toString());
            assertThat(receipt.path("sha256").asString()).isEqualTo(plan.path("sha256").asString());
        } finally {
            Files.deleteIfExists(serialized);
        }
    }

    private void assertMultipartGuards(String uploadId, String uploadTicket, byte[] part) throws Exception {
        String boundary = "test-" + UUID.randomUUID();
        String invalidSha = sha(new byte[0]);
        String requestData = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"uploadId\"\r\n\r\n"
                + uploadId + "\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"sequence\"\r\n\r\n0"
                + "\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"chunkSha256\"\r\n\r\n"
                + invalidSha + "\r\n--" + boundary
                + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"part.bin\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n";
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/attachments/upload-chunk"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(requestData),
                        HttpRequest.BodyPublishers.ofByteArray(part),
                        HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n")));
        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpResponse<String> unauthenticated = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(unauthenticated.statusCode()).isEqualTo(403);
            HttpResponse<String> bearerOnly = http.send(request.header("Authorization", "Bearer " + token.get()).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(bearerOnly.statusCode()).isEqualTo(403);
            HttpResponse<String> unversioned = http.send(TransferHeader.UPLOAD.on(request, uploadTicket).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(unversioned.statusCode()).isEqualTo(400);
            assertThat(mapper.readTree(unversioned.body()).path("code").asString()).isEqualTo("CLIENT_VERSION_UNSUPPORTED");
            HttpResponse<String> wrongHash = http.send(TransferHeader.CLIENT_VERSION.on(request,
                    System.getProperty("ledger.test.project-version")).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(wrongHash.statusCode()).isEqualTo(409);
            assertThat(mapper.readTree(wrongHash.body()).path("code").asString()).isEqualTo("CHUNK_HASH_MISMATCH");
        }
        JsonNode status = call(session.get(), "artifact_status", Map.of("uploadId", uploadId));
        assertThat(status.path("received").asLong(-1)).isZero();
    }

    private static byte[] sampleBytes(int sequence) {
        byte[] contents = new byte[sequence == 0 ? 262147 : sequence == 1 ? 0 : 32];
        new Random(sequence).nextBytes(contents);
        return contents;
    }

    private static String sha(byte[] bytes) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    // ---- the descriptions of the tools against what the server does -------------------------------------------------

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0019")
    @Test
    @Order(9)
    @DisplayName("tools/list of the packaged server, in English and in Korean locale, gives the same descriptions of the attachment tools, each starting with the marker of the version of the build, and the Korean bundle quotes the same numbers")
    void descriptionsComeFromToolsList() throws Exception {
        McpSyncClient client = session.get();
        String build = System.getProperty("ledger.test.project-version");
        ToolDescriptionContract.Texts served = ToolDescriptionContract.read(client);

        McpSyncClient korean = openKoreanClientWithBearer(token.get());
        try {
            // the server answers the model in English whatever the locale of the request is (McpMessagesConfiguration)
            assertThat(ToolDescriptionContract.read(korean)).isEqualTo(served);
            assertThat(korean.getCurrentInitializationResult().instructions())
                    .isEqualTo(client.getCurrentInitializationResult().instructions());
        } finally {
            korean.closeGracefully();
        }

        assertThat(client.getCurrentInitializationResult().serverInfo().version()).isEqualTo(build);
        assertThat(client.getCurrentInitializationResult().instructions()).startsWith("Veridger " + build + ".");
        served.tools().forEach((name, text) -> assertThat(ToolDescriptionContract.markerVersion(text))
                .as("the marker of %s", name).contains(build));

        // the Korean text is packaged but not served: it has to quote what the served text quotes
        Properties koreanBundle = koreanMessagesOfMcpJar();
        served.tools().forEach((name, text) -> assertThat(ToolDescriptionContract.bigNumbers(koreanBundle.getProperty("tool." + name)))
                .as("the numbers of tool.%s in the Korean bundle", name).isEqualTo(ToolDescriptionContract.bigNumbers(text)));
        ToolDescriptionContract.PROPERTY_KEYS.forEach((property, key) -> assertThat(
                ToolDescriptionContract.bigNumbers(koreanBundle.getProperty(key)))
                .as("the numbers of %s in the Korean bundle", key)
                .isEqualTo(ToolDescriptionContract.bigNumbers(served.properties().get(property))));

        descriptions.set(ToolDescriptionContract.contract(served));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0020")
    @Test
    @Order(10)
    @DisplayName("the limits that the attachment descriptions quote are the limits the server applies: the bytes of a chunk and of a page, the characters of a base64 chunk, the size of a file, the minutes of the upload and of the two tickets, the error codes")
    void quotedLimitsAreTheLimitsOfTheServer() throws Exception {
        ToolDescriptionContract.Texts contract = descriptions.get();
        McpSyncClient client = session.get();
        Set<Long> chunkNumbers = ToolDescriptionContract.bigNumbers(contract.tool("artifact_chunk"));
        assertThat(chunkNumbers).as("artifact_chunk quotes the largest chunk in bytes").hasSize(1);
        long limit = chunkNumbers.iterator().next();
        long base64Length = (limit + 2) / 3 * 4;
        assertThat(ToolDescriptionContract.bigNumbers(contract.properties().get("artifact_chunk.data")))
                .as("param data quotes the chunk and its base64 length").containsExactlyInAnyOrder(limit, base64Length);
        assertThat(ToolDescriptionContract.bigNumbers(contract.tool("artifact_download_chunk")))
                .as("artifact_download_chunk quotes the largest page").containsExactly(limit);
        assertThat(ToolDescriptionContract.bigNumbers(contract.properties().get("artifact_download_chunk.maxBytes")))
                .as("param maxBytes quotes the largest page").containsExactly(limit);
        assertThat(contract.all().flatMap(text -> ToolDescriptionContract.bigNumbers(text).stream()).distinct().toList())
                .as("every number of four digits that a description quotes").isSubsetOf(limit, base64Length);
        Set<String> quoted = new TreeSet<>();
        contract.all().forEach(text -> quoted.addAll(ToolDescriptionContract.quantities(text)));
        assertThat(quoted).as("the sizes and the times that the descriptions quote are all checked below")
                .isSubsetOf("64 MiB", "10 minutes", "70 minutes", "5 minutes");

        // a file of limit + 1 bytes: a chunk of limit + 1 is refused, one of limit is taken, and the one byte left completes it
        byte[] body = new byte[Math.toIntExact(limit) + 1];
        new Random(9).nextBytes(body);
        Instant before = Instant.now();
        JsonNode begun = call(client, "artifact_begin", hooked("artifact_begin", Map.of("operationKey", UUID.randomUUID().toString(),
                "files", List.of(declaration("limits.bin", body)))));
        Instant after = Instant.now();
        assertThat(begun.path("maxChunkBytes").asLong()).as("maxChunkBytes of artifact_begin").isEqualTo(limit);
        String attachmentId = begun.path("attachmentId").asString();
        String uploadId = begun.path("files").get(0).path("uploadId").asString();
        if (quoted.contains("10 minutes")) {
            assertThat(Instant.parse(begun.path("expiresAt").asString())).as("the upload expires 10 minutes after the begin")
                    .isBetween(before.plus(Duration.ofMinutes(10)).minusSeconds(5), after.plus(Duration.ofMinutes(10)).plusSeconds(5));
        }
        if (quoted.contains("70 minutes")) {
            long ticketExpiry = mapper.readTree(Base64.getUrlDecoder().decode(
                    begun.path("files").get(0).path("uploadTicket").asString().split("[.]")[0])).path("expiry").asLong();
            assertThat(Instant.ofEpochSecond(ticketExpiry)).as("the upload ticket lasts about 70 minutes")
                    .isBetween(before.plus(Duration.ofMinutes(69)), after.plus(Duration.ofMinutes(71)));
        }
        assertThat(send(client, "artifact_chunk", chunkArguments(uploadId, 0, body)).isError())
                .as("a chunk of %d bytes is refused", limit + 1).isTrue();
        byte[] first = Arrays.copyOf(body, Math.toIntExact(limit));
        assertThat(Base64.getEncoder().encodeToString(first)).as("the base64 text of a chunk of %d bytes", limit)
                .hasSize(Math.toIntExact(base64Length));
        assertThat(call(client, "artifact_chunk", chunkArguments(uploadId, 0, first)).path("received").asLong()).isEqualTo(limit);
        call(client, "artifact_chunk", chunkArguments(uploadId, 1, Arrays.copyOfRange(body, first.length, body.length)));
        call(client, "artifact_finish", hooked("artifact_finish", Map.of("attachmentId", attachmentId)));

        // the pages: the default and the largest are limit bytes, one more is refused
        Instant asked = Instant.now();
        JsonNode plan = call(client, "artifact_read", hooked("artifact_read", Map.of("attachmentId", attachmentId, "seq", 0)));
        if (quoted.contains("5 minutes")) {
            assertThat(Instant.parse(plan.path("expiresAt").asString())).as("the download ticket lasts five minutes")
                    .isBetween(asked.plus(Duration.ofMinutes(5)).minusSeconds(10), Instant.now().plus(Duration.ofMinutes(5)).plusSeconds(10));
        }
        String ticket = plan.path("downloadTicket").asString();
        assertThat(call(client, "artifact_download_chunk", Map.of("downloadTicket", ticket, "offsetBytes", 0)).path("size").asLong())
                .as("the default page").isEqualTo(limit);
        assertThat(call(client, "artifact_download_chunk", Map.of("downloadTicket", ticket, "offsetBytes", 0, "maxBytes", limit))
                .path("size").asLong()).as("the largest page").isEqualTo(limit);
        assertThat(send(client, "artifact_download_chunk", Map.of("downloadTicket", ticket, "offsetBytes", 0, "maxBytes", limit + 1))
                .isError()).as("a page of %d bytes is refused", limit + 1).isTrue();

        // the error codes that the descriptions name are codes of the server (its table), and some of them are made here
        Set<String> named = new TreeSet<>();
        contract.all().forEach(text -> named.addAll(ToolDescriptionContract.errorCodes(text)));
        assertThat(named).as("the error codes that the descriptions name").isNotEmpty().isSubsetOf(mcpErrorCodes());
        long maxFile = 64L * 1024 * 1024;
        String keyAtLimit = UUID.randomUUID().toString();
        if (quoted.contains("64 MiB")) {
            call(client, "artifact_begin", hooked("artifact_begin", Map.of("operationKey", keyAtLimit,
                    "files", List.of(declared("at-limit.bin", maxFile, sha(new byte[0]))))));
            assertThat(failureCode("artifact_begin", hooked("artifact_begin", Map.of("operationKey", UUID.randomUUID().toString(),
                    "files", List.of(declared("over-limit.bin", maxFile + 1, sha(new byte[0])))))))
                    .as("a file of 64 MiB + 1 byte is refused").isEqualTo("ARTIFACT_LIMIT").isIn(named);
            assertThat(failureCode("artifact_begin", hooked("artifact_begin", Map.of("operationKey", keyAtLimit,
                    "files", List.of(declared("other.bin", 1, sha(new byte[1])))))))
                    .as("an operation key that is open for another file").isEqualTo("ARTIFACT_OPERATION_CONFLICT")
                    .isIn(mcpErrorCodes());
        }
        assertThat(declaredButOtherBytes()).as("finish of bytes that are not the declared ones")
                .isEqualTo("ARTIFACT_HASH_MISMATCH").isIn(named);
        assertThat(incompleteFinish()).as("finish of an upload that lacks its bytes").isEqualTo("ARTIFACT_INCOMPLETE").isIn(named);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0021")
    @Test
    @Order(11)
    @DisplayName("the ledger-cli commands and options that the descriptions tell to run exist in the packaged CLI, and the steps in the order of the descriptions (plan, artifact_begin, send, artifact_finish; artifact_read, attachments-download) upload and return the same bytes, with the fields that the descriptions name")
    void followingTheDescriptionsWorks() throws Exception {
        ToolDescriptionContract.Texts contract = descriptions.get();
        McpSyncClient client = session.get();
        String begin = contract.tool("artifact_begin");
        String read = contract.tool("artifact_read");
        ToolDescriptionContract.CliCall plan = ToolDescriptionContract.cliCall("artifact_begin", begin, "attachments-upload plan");
        ToolDescriptionContract.CliCall send = ToolDescriptionContract.cliCall("artifact_begin", begin, "attachments-upload send");
        ToolDescriptionContract.CliCall download = ToolDescriptionContract.cliCall("artifact_read", read, "attachments-download");

        // the order of the steps in the description of artifact_begin
        assertThat(List.of(begin.indexOf("attachments-upload plan"), begin.indexOf("attachments-upload send"),
                begin.lastIndexOf("artifact_finish"))).as("plan, send and artifact_finish in this order in the description")
                .isSorted().doesNotContain(-1);
        // the chunk tools are the way for a client without an HTTP path only
        assertThat(contract.tool("artifact_chunk")).containsIgnoringCase("no HTTP path");
        assertThat(contract.tool("artifact_download_chunk")).containsIgnoringCase("no HTTP path");

        // the commands and the options are those of the packaged CLI
        // a call without a command is refused with the usage of every command (on the standard error), which names the options
        JavaProcess.Result help = JavaProcess.run(runs, Map.of(), null, PROCESS_SECONDS, cliJar);
        assertThat(help.exit()).as("a call without a command is refused").isNotZero();
        String helpText = help.out() + System.lineSeparator() + help.err();
        for (ToolDescriptionContract.CliCall call : List.of(plan, send, download)) {
            String command = call.command().split(" ")[0];
            Set<String> usage = ToolDescriptionContract.usageOptions(helpText, command);
            assertThat(usage).as("the options of ledger-cli %s", command).containsAll(call.options());
            if (call.namesUrl()) {
                assertThat(usage).contains("--url");
            }
        }

        // the steps of the description, in order, with three files (one of them larger than a chunk, one empty)
        Path folder = Files.createDirectory(work.resolve("described"));
        List<String> names = List.of("alpha.bin", "베타 파일.bin", "empty.bin");
        List<byte[]> contents = List.of(sampleBytes(0), sampleBytes(7), new byte[0]);
        for (int i = 0; i < names.size(); i++) {
            Files.write(folder.resolve(names.get(i)), contents.get(i));
        }
        Path paths = Files.writeString(folder.resolve("paths.txt"), String.join("\n", names), StandardCharsets.UTF_8);
        Map<String, String> values = new LinkedHashMap<>();
        values.put("--file-list", paths.toString());
        values.put("--operation-key", UUID.randomUUID().toString());
        values.put("--url", "http://127.0.0.1:" + port + "/mcp");

        JavaProcess.Result planned = cli(false, null, plan.arguments(values).toArray(String[]::new));
        JsonNode begun = begin(planned);
        values.put("--staging", Files.writeString(folder.resolve("staging.json"), mapper.writeValueAsString(begun)).toString());
        JavaProcess.Result sent = cli(false, null, send.arguments(values).toArray(String[]::new));
        assertThat(sent.exit()).as(sent.streams()).isZero();
        String attachmentId = begun.path("attachmentId").asString();
        JsonNode sealed = call(client, "artifact_finish", hooked("artifact_finish", Map.of("attachmentId", attachmentId)));
        assertThat(sealed.path("attachmentId").asString()).isEqualTo(attachmentId);
        assertThat(sealed.path("files").size()).isEqualTo(names.size());

        Set<String> used = new TreeSet<>(responseNames(begun));
        used.addAll(responseNames(sealed));
        for (int seq = 0; seq < names.size(); seq++) {
            JsonNode downloadPlan = call(client, "artifact_read", hooked("artifact_read", Map.of("attachmentId", attachmentId, "seq", seq)));
            used.addAll(responseNames(downloadPlan));
            values.put("--plan", Files.writeString(folder.resolve("plan-" + seq + ".json"), mapper.writeValueAsString(downloadPlan)).toString());
            values.put("--out", folder.resolve("saved-" + seq + ".bin").toString());
            JavaProcess.Result saved = cli(false, null, download.arguments(values).toArray(String[]::new));
            assertThat(saved.exit()).as(saved.streams()).isZero();
            assertThat(Files.readAllBytes(folder.resolve("saved-" + seq + ".bin"))).as(names.get(seq)).isEqualTo(contents.get(seq));
        }
        used.addAll(responseNames(call(client, "artifact_status", hooked("artifact_status", Map.of("attachmentId", attachmentId)))));
        String ticket = call(client, "artifact_read", hooked("artifact_read", Map.of("attachmentId", attachmentId, "seq", 0)))
                .path("downloadTicket").asString();
        used.addAll(responseNames(call(client, "artifact_download_chunk",
                Map.of("downloadTicket", ticket, "offsetBytes", 0, "maxBytes", 16))));

        // the field names that the descriptions use are properties of a schema or keys of a response of this walk
        Set<String> known = new TreeSet<>(ToolDescriptionContract.schemaNames(client));
        known.addAll(used);
        Set<String> fields = new TreeSet<>();
        contract.all().forEach(text -> fields.addAll(ToolDescriptionContract.fieldNames(text)));
        assertThat(fields).as("the field names that the descriptions use").isNotEmpty().isSubsetOf(known);
    }

    /** Calls {@code artifact_begin} with the arguments that {@code attachments-upload plan} printed. */
    private JsonNode begin(JavaProcess.Result plan) throws IOException {
        assertThat(plan.exit()).as(plan.streams()).isZero();
        return call(session.get(), "artifact_begin", hooked("artifact_begin", members(mapper.readTree(plan.out()))));
    }

    /** The members of a JSON object as the arguments of a tool, in their order. */
    private Map<String, Object> members(JsonNode object) {
        Map<String, Object> members = new LinkedHashMap<>();
        object.properties().forEach(member -> members.put(member.getKey(), mapper.convertValue(member.getValue(), Object.class)));
        return members;
    }

    /** The keys of a response at any depth. */
    private static Set<String> responseNames(JsonNode node) {
        Set<String> names = new TreeSet<>();
        node.properties().forEach(field -> {
            names.add(field.getKey());
            names.addAll(responseNames(field.getValue()));
        });
        node.forEach(element -> names.addAll(responseNames(element)));
        return names;
    }

    private static Map<String, Object> declared(String name, long size, String sha256) {
        return Map.of("fileName", name, "mediaType", "application/octet-stream", "size", size, "sha256", sha256);
    }

    private static Map<String, Object> declaration(String name, byte[] bytes) throws NoSuchAlgorithmException {
        return declared(name, bytes.length, sha(bytes));
    }

    private static Map<String, Object> chunkArguments(String uploadId, long sequence, byte[] bytes) throws NoSuchAlgorithmException {
        return Map.of("uploadId", uploadId, "sequence", sequence, "data", Base64.getEncoder().encodeToString(bytes),
                "chunkSha256", sha(bytes));
    }

    /** The error code of a call that is refused (the call fails the test when it is not). */
    private String failureCode(String tool, Map<String, Object> sent) {
        CallToolResult result = send(session.get(), tool, sent);
        assertThat(result.isError()).as("%s is refused: %s", tool, result.content()).isTrue();
        return mapper.valueToTree(result.structuredContent()).path("error").path("code").asString();
    }

    /** The error code of {@code artifact_finish} for 16 bytes that are not the declared ones. */
    private String declaredButOtherBytes() throws Exception {
        McpSyncClient client = session.get();
        byte[] other = new byte[16];
        other[0] = 1;
        JsonNode begun = call(client, "artifact_begin", hooked("artifact_begin", Map.of("operationKey", UUID.randomUUID().toString(),
                "files", List.of(declaration("declared.bin", new byte[16])))));
        call(client, "artifact_chunk", chunkArguments(begun.path("files").get(0).path("uploadId").asString(), 0, other));
        return failureCode("artifact_finish", hooked("artifact_finish", Map.of("attachmentId", begun.path("attachmentId").asString())));
    }

    /** The error code of {@code artifact_finish} for an upload whose second chunk is missing. */
    private String incompleteFinish() throws Exception {
        McpSyncClient client = session.get();
        JsonNode begun = call(client, "artifact_begin", hooked("artifact_begin", Map.of("operationKey", UUID.randomUUID().toString(),
                "files", List.of(declaration("short.bin", new byte[32])))));
        call(client, "artifact_chunk", chunkArguments(begun.path("files").get(0).path("uploadId").asString(), 0, new byte[16]));
        return failureCode("artifact_finish", hooked("artifact_finish", Map.of("attachmentId", begun.path("attachmentId").asString())));
    }

    /** The Korean messages of the packaged MCP server jar (UTF-8), read from the folder of its classes. */
    private Properties koreanMessagesOfMcpJar() throws IOException {
        String name = "BOOT-INF/classes/messages/mcp_ko.properties";
        try (ZipFile jar = new ZipFile(mcpJar.toFile())) {
            ZipEntry entry = jar.getEntry(name);
            assertThat(entry).as("%s in %s", name, mcpJar).isNotNull();
            try (Reader reader = new InputStreamReader(jar.getInputStream(entry), StandardCharsets.UTF_8)) {
                Properties properties = new Properties();
                properties.load(reader);
                return properties;
            }
        }
    }

    /** The error codes of the table of the packaged server (the bundle of the domain library inside its jar). */
    private Set<String> mcpErrorCodes() throws IOException {
        try (ZipFile jar = new ZipFile(mcpJar.toFile())) {
            ZipEntry library = jar.stream().filter(entry -> entry.getName().startsWith("BOOT-INF/lib/ledger-domain-")
                    && entry.getName().endsWith(".jar") && !entry.getName().contains("test-fixtures")).findFirst().orElseThrow();
            try (ZipInputStream inner = new ZipInputStream(jar.getInputStream(library))) {
                for (ZipEntry entry = inner.getNextEntry(); entry != null; entry = inner.getNextEntry()) {
                    if (entry.getName().equals("messages/ledger-errors.properties")) {
                        Properties properties = new Properties();
                        properties.load(new InputStreamReader(inner, StandardCharsets.UTF_8));
                        Set<String> codes = new TreeSet<>();
                        properties.stringPropertyNames().stream().filter(key -> key.startsWith("error."))
                                .forEach(key -> codes.add(key.substring("error.".length())));
                        return codes;
                    }
                }
            }
        }
        throw new AssertionError("messages/ledger-errors.properties is not in the domain library of " + mcpJar);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0022")
    @Test
    @Order(12)
    @DisplayName("SYS-008: the rows, one receipt per write and the before_data are in the database as the writes made them")
    void rowsReceiptsAndBeforeData() {
        Map<String, String> issueBefore = issueBeforeEdit.get();
        Map<String, String> taskBefore = taskBeforeTransition.get();
        Map<String, String> specBeforeItWasCompleted = specBeforeComplete.get();
        Map<String, String> specBeforeItWasVerified = specBeforeVerify.get();
        assertThat(owner.issuesSummary(schema)).containsExactly(
                Map.of("title", "second title", "version", "2"));
        assertThat(owner.tasksSummary(schema)).containsExactly(
                Map.of("state", "ACTIVE", "version", "2"));
        assertThat(owner.specsSummary(schema)).containsExactly(
                Map.of("status", "VERIFIED", "version", "3"));
        assertThat(owner.deliverablesSummary(schema)).containsExactly(
                Map.of("target_entity", "SPEC", "kind", "document", "deliverable_ref", "doc:lighting-sheet-v1"));

        List<Map<String, String>> history = owner.historyEntries(schema);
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

        List<Map<String, String>> receipts = owner.requestReceiptsSummary(schema);
        assertThat(receipts).extracting(row -> row.get("operation_key")).containsExactlyInAnyOrderElementsOf(sentOperationKeys);
        assertThat(receipts).extracting(row -> row.get("operation")).containsExactlyInAnyOrder("SAVE", "SAVE", "SAVE",
                "TRANSITION", "SAVE", "RECORD_DELIVERABLE", "TRANSITION");
        historyRowsAfterWrites = history.size();
        receiptsAfterWrites = receipts.size();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0023")
    @Test
    @Order(13)
    @DisplayName("SYS-009: migrate as the application account is refused, nothing is created and schema_history does not change")
    void migrateAsApplicationAccountIsRefused() {
        List<Map<String, String>> before = schemaHistoryAfterMigrate.get();
        JavaProcess.Result result = cli(true, null, "migrate", "--app-account=" + database.appUser(),
                "--ledger.schema.name=" + otherSchema);
        assertThat(result.exit()).as(result.streams()).isNotZero();
        assertThat(owner.schemaExists(otherSchema)).as("the second schema must not exist").isFalse();
        assertThat(schemaHistory(schema)).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0024")
    @Test
    @Order(14)
    @DisplayName("SYS-010: a write with the shared gate token and without the attestation of the hook, and one with a plain <vendor>:<session-id>, are refused by the packaged server and write nothing")
    void unsignedWriteIsRefused() {
        McpSyncClient client = session.get();
        CallToolResult result = send(client, "ledger_issue_save", Map.of("operationKey", UUID.randomUUID().toString(),
                "project_id", projectId, "title", "unsigned", "category", "ARC", "severity", "P2", "symptom", "b",
                "root_cause", "c", "reason", REASON));
        assertThat(result.isError()).as("the unsigned write must fail, got %s", result.content()).isTrue();
        JsonNode envelope = mapper.valueToTree(result.structuredContent());
        assertThat(envelope.path("schemaVersion").asString()).isEqualTo("1.0.0");
        assertThat(envelope.path("ok").asBoolean()).isFalse();
        assertThat(envelope.path("data").isMissingNode()).isTrue();
        assertThat(envelope.path("error").path("code").asString()).isEqualTo("HOST_ATTESTATION_REQUIRED");
        assertThat(owner.historyIds(schema)).hasSize(historyRowsAfterWrites);
        assertThat(owner.requestReceiptKeys(schema)).hasSize(receiptsAfterWrites);

        // a plain author, as the hooks of the versions 4 to 10 sent it, is not proven by anything
        Map<String, Object> plain = new LinkedHashMap<>(Map.of("operationKey", UUID.randomUUID().toString(),
                "project_id", projectId, "title", "plain", "category", "ARC", "severity", "P2", "symptom", "b",
                "root_cause", "c", "reason", REASON));
        plain.put("_hostAttestation", author);
        CallToolResult unsigned = send(client, "ledger_issue_save", plain);
        assertThat(unsigned.isError()).as("the plain author must fail, got %s", unsigned.content()).isTrue();
        assertThat(mapper.valueToTree(unsigned.structuredContent()).path("error").path("code").asString())
                .isEqualTo("ATTESTATION_UNSIGNED");
        assertThat(owner.historyIds(schema)).hasSize(historyRowsAfterWrites);
        assertThat(owner.requestReceiptKeys(schema)).hasSize(receiptsAfterWrites);

        CallToolResult unsignedRead = send(client, "ledger_projects", Map.of());
        assertThat(unsignedRead.isError()).as("an unsigned read must fail, got %s", unsignedRead.content()).isTrue();
        assertThat(mapper.valueToTree(unsignedRead.structuredContent()).path("error").path("code").asString())
                .isEqualTo("HOST_ATTESTATION_REQUIRED");
    }

    // ---- the deployed server: secrets, restarts, races and logs (E2E-001 .. E2E-013, SEC-009, ADM-025) ----------------------

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0025")
    @Test
    @Order(15)
    @DisplayName("E2E-005: the token of the admin web and the bearer token of the MCP server are different values, and the admin token is refused by the MCP server (401) while its own bearer is not")
    void adminTokenAndBearerDiffer() throws Exception {
        assertThat(server.get().process().isAlive()).as("the server runs").isTrue();
        JavaProcess.Result generated = cli(false, null, "token-generate", "ledger.admin.token");
        assertThat(generated.exit()).as(generated.streams()).isZero();
        Path file = etc.resolve("secrets").resolve("admin").resolve("ledger.admin.token");
        assertThat(file).isRegularFile();
        String ofTheAdminWeb = Files.readString(file, StandardCharsets.UTF_8).strip();
        adminToken.set(ofTheAdminWeb);

        assertThat(ofTheAdminWeb.length()).isGreaterThanOrEqualTo(16);
        assertThat(ofTheAdminWeb).isNotEqualTo(token.get());
        assertThat(bearerStatus(ofTheAdminWeb)).as("the admin token as a bearer of the MCP server").isEqualTo(401);
        assertThat(bearerStatus(token.get())).as("the bearer token of the MCP server").isNotEqualTo(401);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0026")
    @Test
    @Order(16)
    @DisplayName("SEC-009: a secret rotated with secret-set is in force after the restart: the old bearer is refused (401), the new one is accepted, and a session with it works")
    void rotatedBearerIsInForceAfterTheRestart() throws Exception {
        String old = token.get();
        String rotated = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
        assertThat(rotated).isNotEqualTo(adminToken.get());
        JavaProcess.Result stored = cli(false, rotated + "\n", "secret-set", "ledger.mcp.token", "--stdin");
        assertThat(stored.exit()).as(stored.streams()).isZero();
        assertThat(stored.out() + stored.err()).doesNotContain(rotated);
        Path file = etc.resolve("secrets").resolve("mcp").resolve("ledger.mcp.token");
        assertThat(Files.readString(file, StandardCharsets.UTF_8).strip()).isEqualTo(rotated);

        closeSession();
        restartServer();

        assertThat(bearerStatus(old)).as("the old bearer after the restart").isEqualTo(401);
        assertThat(bearerStatus(rotated)).as("the new bearer after the restart").isNotEqualTo(401);
        retiredTokens.add(old);
        token.set(rotated);
        McpSyncClient client = openClientWithBearer(rotated);
        session.set(client);
        JsonNode who = call(client, "ledger_whoami", hooked("ledger_whoami", Map.of()));
        assertThat(who.path("author").asString()).isEqualTo(author);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0027")
    @Test
    @Order(17)
    @DisplayName("E2E-013: the server stops and starts while a client holds a session: a new session works, no row is lost or written twice, and the same operation key replays the first answer")
    void restartDuringTraffic() throws Exception {
        McpSyncClient held = session.get();
        JsonNode written = writeIssueKeyed(restartKey, restartInput);
        restartResult.set(written);
        assertThat(written.path("version").asLong()).isEqualTo(1);
        List<Map<String, String>> historyBefore = owner.historyIdsAndOperationKeys(schema);
        List<Map<String, String>> receiptsBefore = owner.requestReceiptKeysOrdered(schema);

        // the session of the client is open while the server process ends and a new one starts with the same settings
        restartServer();
        closeQuietly(held);
        McpSyncClient client = openClientWithBearer(token.get());
        session.set(client);

        JsonNode who = call(client, "ledger_whoami", hooked("ledger_whoami", Map.of()));
        assertThat(who.path("author").asString()).isEqualTo(author);
        assertThat(owner.historyIdsAndOperationKeys(schema)).as("no write is lost").isEqualTo(historyBefore);
        JsonNode replayed = writeIssueKeyed(restartKey, restartInput);
        assertThat(replayed.path("id").asString()).isEqualTo(written.path("id").asString());
        assertThat(replayed.path("version").asLong()).isEqualTo(written.path("version").asLong());
        assertThat(replayed.path("history_id").asLong()).isEqualTo(written.path("history_id").asLong());
        assertThat(owner.historyIdsAndOperationKeys(schema)).as("no duplicate write").isEqualTo(historyBefore);
        assertThat(owner.requestReceiptKeysOrdered(schema)).isEqualTo(receiptsBefore);
        assertThat(owner.issuesSummary(schema)).filteredOn(row -> RESTART_TITLE.equals(row.get("title"))).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0028")
    @Test
    @Order(18)
    @DisplayName("E2E-007: after migrate and setup are run again and the server is restarted, the rows of every table are identical (digest by table), the bearer token and the admin token are unchanged, the bearer is still accepted and the receipt of the earlier write replays")
    void rerunAndRestartKeepEverything() throws Exception {
        JsonNode written = restartResult.get();
        Path mcpFile = etc.resolve("secrets").resolve("mcp").resolve("ledger.mcp.token");
        Path adminFile = etc.resolve("secrets").resolve("admin").resolve("ledger.admin.token");
        String mcpBefore = Files.readString(mcpFile, StandardCharsets.UTF_8);
        String adminBefore = Files.readString(adminFile, StandardCharsets.UTF_8);
        Map<String, String> digestsBefore = tableDigests();
        String ownerPassword = database.ownerPassword().orElseThrow(() -> new IllegalStateException(
                "the system test needs the password file of the owner (ledger.test.jdbc-password-file)"));

        JavaProcess.Result migrated = cli(true, ownerPassword + "\n", "migrate", "--owner-account=" + database.user(), "--stdin",
                "--app-account=" + database.appUser());
        assertThat(migrated.exit()).as(migrated.streams()).isZero();
        JavaProcess.Result setup = cli(true, ownerPassword + "\n", "setup", "--owner-account=" + database.user(), "--stdin",
                "--app-account=" + database.appUser());
        assertThat(setup.exit()).as(setup.streams()).isZero();
        closeSession();
        restartServer();

        assertThat(tableDigests()).as("the digest of every table").isEqualTo(digestsBefore);
        assertThat(Files.readString(mcpFile, StandardCharsets.UTF_8)).isEqualTo(mcpBefore);
        assertThat(Files.readString(adminFile, StandardCharsets.UTF_8)).isEqualTo(adminBefore);
        assertThat(bearerStatus(token.get())).isNotEqualTo(401);
        session.set(openClientWithBearer(token.get()));
        JsonNode replayed = writeIssueKeyed(restartKey, restartInput);
        assertThat(replayed.path("id").asString()).isEqualTo(written.path("id").asString());
        assertThat(tableDigests()).as("the replay writes nothing").isEqualTo(digestsBefore);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0029")
    @Test
    @Order(19)
    @DisplayName("ADM-025: a code set by another process (here code-set of the command line tool) while an MCP session is open is announced to the session as tools/list_changed, and the new tools/list shows UI_UX in the schema of ledger_issue_save")
    void aCodeOfAnotherProcessIsAnnounced() throws Exception {
        assertThat(server.get().process().isAlive()).as("the server runs").isTrue();
        CountDownLatch changed = new CountDownLatch(1);
        McpSyncClient watching = openClientWithBearer(token.get(), _ -> changed.countDown());
        try {
            JavaProcess.Result set = cli(true, null, "code-set", "ISSUE_CATEGORY", "UI_UX", "Interface");
            assertThat(set.exit()).as(set.streams()).isZero();

            // the server looks for a code change of another process every few seconds (ledger.mcp.code-poll-interval); the bound
            // here only ends a run that never gets the notification
            assertThat(changed.await(60, TimeUnit.SECONDS)).as("notifications/tools/list_changed").isTrue();
            Tool issueSave = watching.listTools().tools().stream().filter(tool -> tool.name().equals("ledger_issue_save"))
                    .findFirst().orElseThrow();
            assertThat(String.valueOf(issueSave.inputSchema())).contains("UI_UX");
        } finally {
            closeQuietly(watching);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0030")
    @Test
    @Order(20)
    @DisplayName("E2E-006: a merge and a case recorded on the same issue from two client connections against the deployed server: the merge always commits, and the case is either refused with MERGED_ISSUE or recorded before the merge and then visible as a case of the target")
    void aMergeAndACaseRaceOnTheDeployedServer() throws Exception {
        McpSyncClient client = session.get();
        McpSyncClient second = openClientWithBearer(token.get());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            String target = write("ledger_issue_save", issueInput("race target")).path("id").asString();
            for (int round = 0; round < RACE_ROUNDS; round++) {
                String source = write("ledger_issue_save", issueInput("race source " + round)).path("id").asString();
                Map<String, Object> mergeInput = new LinkedHashMap<>(Map.of("entity", "issue", "id", source, "expected_version", 1,
                        "to", "MERGED", "merged_into", target, "reason", REASON, "operationKey", UUID.randomUUID().toString()));
                Map<String, Object> caseInput = new LinkedHashMap<>(Map.of("issue_id", source, "observation",
                        "seen in round " + round, "reason", REASON, "operationKey", UUID.randomUUID().toString()));
                Map<String, Object> mergeSent = hookedAs("claude", hostId, author, "ledger_transition", mergeInput);
                Map<String, Object> caseSent = hookedAs("claude", hostId, author, "ledger_record_case", caseInput);
                CountDownLatch go = new CountDownLatch(1);
                Future<CallToolResult> merging = pool.submit(() -> {
                    go.await();
                    return send(client, "ledger_transition", mergeSent);
                });
                Future<CallToolResult> recording = pool.submit(() -> {
                    go.await();
                    return send(second, "ledger_record_case", caseSent);
                });
                go.countDown();
                CallToolResult merged = merging.get(60, TimeUnit.SECONDS);
                CallToolResult recorded = recording.get(60, TimeUnit.SECONDS);

                assertThat(merged.isError()).as("round %d: the merge commits: %s", round, merged.content()).isFalse();
                JsonNode mergeData = mapper.valueToTree(merged.structuredContent()).path("data");
                JsonNode envelope = mapper.valueToTree(recorded.structuredContent());
                if (recorded.isError()) {
                    assertThat(envelope.path("error").path("code").asString()).as("round %d", round).isEqualTo("MERGED_ISSUE");
                } else {
                    JsonNode recordedData = envelope.path("data");
                    assertThat(recordedData.path("history_id").asLong()).as("round %d: the case was recorded before the merge", round)
                            .isLessThan(mergeData.path("history_id").asLong());
                    List<Long> targetCases = new ArrayList<>();
                    call(client, "ledger_issue", hooked("ledger_issue", Map.of("id", target))).path("cases")
                            .forEach(item -> targetCases.add(item.path("case_id").asLong()));
                    assertThat(targetCases).as("round %d: the case is visible as a case of the target", round)
                            .contains(recordedData.path("case_id").asLong());
                }
            }
        } finally {
            pool.shutdownNow();
            closeQuietly(second);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0031")
    @Test
    @Order(21)
    @DisplayName("E2E-001 / E2E-011: with the settings, the registered driver and the secrets of the instance both the MCP server and the admin web start and answer UP on /healthz, mcp-check passes, and neither listens on an address other than loopback")
    void bothServicesAreUpOnLoopbackOnly() throws Exception {
        RunningServer running = server.get();
        // the admin web reads the token of the agents as well: the copy of the bearer token that the installer makes
        JavaProcess.Result copied = cli(false, null, "token-generate", "ledger.mcp.token", "--copy-to=ledger.admin.agent-token");
        assertThat(copied.exit()).as(copied.streams()).isZero();
        List<String> unit = instance.serverArguments(true);
        List<String> arguments = new ArrayList<>();
        for (int i = 0; i < unit.size(); i++) {
            arguments.add(i > 0 && unit.get(i - 1).equals("-jar") ? adminJar.toString() : unit.get(i));
        }
        int adminPort = freePort();
        arguments.add("--server.port=" + adminPort);
        arguments.add("--ledger.jdbc.pool-size=2");
        arguments.addAll(instance.attachmentArguments());
        Path log = work.resolve("admin.log");
        serverLogs.add(log);
        Process adminServer = JavaProcess.start(runs, appEnvironment(), log, arguments);
        processes.add(adminServer);

        awaitHealthy(adminServer, adminPort, log);
        awaitHealthy(running.process(), port, running.log());
        JavaProcess.Result check = cli(false, null, "mcp-check", "--url=http://127.0.0.1:" + port + "/mcp");
        assertThat(check.exit()).as(check.streams()).isZero();
        assertLoopbackOnly(port);
        assertLoopbackOnly(adminPort);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0032")
    @Test
    @Order(22)
    @DisplayName("E2E-012: after the whole run no log and no output of a process holds a token or a password, and none holds a stack trace (the refusals of the run are expected errors: an unsigned write, a wrong bearer, a migrate by the application account)")
    void logsHoldNoSecretAndNoStackTrace() throws IOException {
        Process ofTheServer = server.get().process();
        List<String> secrets = new ArrayList<>(retiredTokens);
        secrets.add(token.get());
        secrets.add(adminToken.get());
        close();
        assertThat(ofTheServer.isAlive()).as("the server ended, so its log is complete").isFalse();
        database.ownerPassword().ifPresent(secrets::add);
        database.appPassword().ifPresent(secrets::add);
        Pattern frame = Pattern.compile("(?m)^\\s+at [A-Za-z_$][\\w$.<>]*\\(.*\\)\\s*$|^Caused by: |Exception in thread ");

        List<Path> logs = new ArrayList<>(serverLogs);
        try (Stream<Path> files = Files.walk(work)) {
            files.filter(Files::isRegularFile).filter(file -> {
                String name = file.getFileName().toString();
                return (name.endsWith(".log") || name.endsWith(".out")) && !serverLogs.contains(file);
            }).forEach(logs::add);
        }
        assertThat(logs).as("the logs of the run").isNotEmpty();
        List<String> withSecret = new ArrayList<>();
        List<String> withTrace = new ArrayList<>();
        for (Path log : logs) {
            String content = Files.readString(log, StandardCharsets.UTF_8);
            for (String secret : secrets) {
                if (!secret.isEmpty() && content.contains(secret)) {
                    withSecret.add(work.relativize(log).toString());
                }
            }
            Matcher found = frame.matcher(content);
            if (found.find()) {
                withTrace.add(work.relativize(log) + ": " + found.group().strip());
            }
        }
        // the paths (and for a trace its first line): a secret is never part of a message
        assertThat(withSecret).as("logs that hold a token or a password").isEmpty();
        assertThat(withTrace).as("logs that hold a stack trace").isEmpty();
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

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0033")
    @Test
    @Order(30)
    @DisplayName("SYS-011: the server process ends and the schemas are dropped")
    void stopAndDrop() {
        Process ofTheServer = server.get().process();
        close();
        assertThat(ofTheServer.isAlive()).as("the server process has ended").isFalse();
        for (String name : List.of(schema, otherSchema)) {
            owner.dropSchemaIfExists(name);
            assertThat(owner.schemaExists(name)).as("the schema %s is dropped", name).isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0034")
    @Test
    @Order(31)
    @DisplayName("SYS-012: no file of the instance and no output of a process holds a password")
    void noPasswordOnDisk() throws IOException {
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
            return JavaProcess.run(runs, asApplication ? appEnvironment() : Map.of(), stdin, PROCESS_SECONDS, cliJar,
                    all.toArray(String[]::new));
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
        return JavaProcess.run(runs, List.of("-Duser.home=" + work.resolve("hook-home")),
                Map.of("LEDGER_HOOK_KEY_DIR", keyFolder.toString()), stdin, 60,
                hookJar, arguments);
    }

    /** The environment of a process that connects as the application account: its password, as the settings bind it. */
    private Map<String, String> appEnvironment() {
        Map<String, String> environment = new LinkedHashMap<>();
        database.appPassword().ifPresent(password -> environment.put(PASSWORD_VARIABLE, password));
        return environment;
    }

    /** The call as the model makes it, run through the hook jar as Claude Code does: what comes back is what is sent. */
    private Map<String, Object> hooked(String tool, Map<String, Object> input) throws IOException {
        return hookedAs("claude", hostId, author, tool, input);
    }

    private Map<String, Object> hookedAs(String hookClient, String sessionId, String expectedAuthor, String tool,
            Map<String, Object> input) throws IOException {
        String event = mapper.writeValueAsString(Map.of("tool_name", "mcp__ledger__" + tool, "tool_input", input,
                "session_id", sessionId));
        JavaProcess.Result run = hook(keys(), event, hookClient);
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
        assertThat(new String(Base64.getUrlDecoder().decode(parts[2]), StandardCharsets.UTF_8)).isEqualTo(expectedAuthor);
        assertThat(new String(Base64.getUrlDecoder().decode(parts[3]), StandardCharsets.UTF_8)).isEqualTo(tool);
        return sent;
    }

    /** The value of the line of the output of the hook command host-key that starts with {@code prefix}. */
    private static String printedLine(String output, String prefix) {
        return output.lines().filter(line -> line.startsWith(prefix)).findFirst()
                .orElseThrow(() -> new AssertionError("no line " + prefix + " in: " + output)).substring(prefix.length()).strip();
    }

    private JsonNode write(String tool, Map<String, Object> input) throws IOException {
        return writeAs("claude", hostId, author, tool, input);
    }

    private String archiveEvidence(String hookClient, String sessionId, String expectedAuthor, String filename,
            String text) throws IOException {
        McpSyncClient client = session.get();
        Path file = Files.writeString(work.resolve(filename), text, StandardCharsets.UTF_8);
        JavaProcess.Result prepared = cli(false, null, "attachments-prepare", file.toString());
        assertThat(prepared.exit()).as(prepared.streams()).isZero();
        JsonNode begun = call(client, "artifact_begin", hookedAs(hookClient, sessionId, expectedAuthor,
                "artifact_begin", Map.of("operationKey", UUID.randomUUID().toString(),
                        "files", List.of(mapper.readTree(prepared.out())))));
        String uploadId = begun.path("files").get(0).path("uploadId").asString();
        String uploadTicket = begun.path("files").get(0).path("uploadTicket").asString();
        Path ticketFile = Files.writeString(work.resolve(filename + ".ticket"), uploadTicket + "\n", StandardCharsets.UTF_8);
        JavaProcess.Result sent = cli(false, null, "attachments-send", file.toString(), "--upload-id=" + uploadId,
                "--upload-ticket-file=" + ticketFile,
                "--url=http://127.0.0.1:" + port + "/mcp");
        assertThat(sent.exit()).as(sent.streams()).isZero();
        String attachmentId = begun.path("attachmentId").asString();
        JsonNode finished = call(client, "artifact_finish", hookedAs(hookClient, sessionId, expectedAuthor,
                "artifact_finish", Map.of("attachmentId", attachmentId)));
        assertThat(finished.path("attachmentId").asString()).isEqualTo(attachmentId);
        return attachmentId;
    }

    private JsonNode writeAs(String hookClient, String sessionId, String expectedAuthor, String tool,
            Map<String, Object> input) throws IOException {
        String operationKey = UUID.randomUUID().toString();
        Map<String, Object> keyed = new LinkedHashMap<>(input);
        keyed.put("operationKey", operationKey);
        Map<String, Object> sent = hookedAs(hookClient, sessionId, expectedAuthor, tool, keyed);
        assertThat(sent.get("operationKey")).as("the hook leaves the operationKey as given").isEqualTo(operationKey);
        sentOperationKeys.add(operationKey);
        return call(session.get(), tool, sent);
    }

    private JsonNode call(McpSyncClient mcp, String tool, Map<String, Object> sent) {
        CallToolResult result = send(mcp, tool, sent);
        assertThat(result.isError()).as("%s failed: %s", tool, result.content()).isFalse();
        JsonNode envelope = mapper.valueToTree(result.structuredContent());
        assertThat(envelope.path("schemaVersion").asString()).isEqualTo("1.0.0");
        assertThat(envelope.path("ok").asBoolean()).isTrue();
        assertThat(envelope.path("error").isMissingNode()).isTrue();
        return envelope.path("data");
    }

    private CallToolResult send(McpSyncClient mcp, String tool, Map<String, Object> arguments) {
        return mcp.callTool(CallToolRequest.builder(tool)
                .arguments(new JacksonMcpJsonMapper(mapper), mapper.writeValueAsString(arguments)).build());
    }

    private McpSyncClient openClientWithBearer(String bearer) {
        return openClientWithBearer(bearer, null, _ -> {
        });
    }

    /** A client of the server that asks for Korean (the header {@code Accept-Language} is {@code ko-KR}). */
    private McpSyncClient openKoreanClientWithBearer(String bearer) {
        return openClientWithBearer(bearer, "ko-KR", _ -> {
        });
    }

    /** A session whose consumer is told every {@code notifications/tools/list_changed} (with the tools of the new list). */
    private McpSyncClient openClientWithBearer(String bearer, Consumer<List<Tool>> toolsChange) {
        return openClientWithBearer(bearer, null, toolsChange);
    }

    /**
     * A session of the server: {@code language} is the value of the header {@code Accept-Language} that it sends, or null, and
     * {@code toolsChange} is told every {@code notifications/tools/list_changed}.
     */
    private McpSyncClient openClientWithBearer(String bearer, @Nullable String language, Consumer<List<Tool>> toolsChange) {
        var transport = HttpClientStreamableHttpTransport.builder("http://127.0.0.1:" + port).endpoint("/mcp")
                .jsonMapper(new JacksonMcpJsonMapper(mapper))
                .addHttpRequestCustomizer((request, _, _, _, _) -> {
                    request.header("Authorization", "Bearer " + bearer);
                    if (language != null) {
                        request.header("Accept-Language", language);
                    }
                })
                .build();
        McpSyncClient mcp = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30))
                .initializationTimeout(Duration.ofSeconds(30)).toolsChangeConsumer(toolsChange).build();
        mcp.initialize();
        return mcp;
    }

    /** Closes the clients and ends the server processes; safe to call again. */
    private void close() {
        closeSession();
        processes.reversed().forEach(JavaProcess::stop);
    }

    /** Closes the session of the first author, if there is one. */
    private void closeSession() {
        session.take().ifPresent(PackagedProductSystemTest::closeQuietly);
    }

    private static void closeQuietly(McpSyncClient mcp) {
        try {
            mcp.closeGracefully();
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
        List<String> rendered = serverArguments.get();
        List<String> arguments = new ArrayList<>();
        for (int i = 0; i < rendered.size(); i++) {
            String argument = rendered.get(i);
            // the jar of the rendered service definition is the built jar; every other argument is the service's own
            arguments.add(i > 0 && rendered.get(i - 1).equals("-jar") ? mcpJar.toString() : argument);
        }
        arguments.add("--ledger.jdbc.pool-size=2");
        arguments.addAll(instance.attachmentArguments());
        arguments.addAll(instance.mcpChunkArguments());
        Path log = work.resolve(serverStarts == 0 ? "server.log" : "server-" + serverStarts + ".log");
        serverStarts++;
        serverLogs.add(log);
        RunningServer started = new RunningServer(JavaProcess.start(runs, appEnvironment(), log, arguments), log);
        processes.add(started.process());
        server.set(started);
        return started;
    }

    /** Ends the MCP server (the sessions of its clients stay open on the client side) and starts it again with the same settings. */
    private void restartServer() throws Exception {
        Process running = server.get().process();
        JavaProcess.stop(running);
        assertThat(running.isAlive()).as("the server process has ended").isFalse();
        RunningServer started = startServer();
        awaitHealthy(started.process(), port, started.log());
    }

    /** The status code of an MCP request with this bearer token and no session: 401 for a token the server does not know. */
    private int bearerStatus(String bearer) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
                .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + bearer)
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
        return call(session.get(), tool, hookedAs("claude", hostId, author, tool, keyed));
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
                .timeout(Duration.ofSeconds(5)).build();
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

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }
}
