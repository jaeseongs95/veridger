// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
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
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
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

/**
 * SYS-001 .. SYS-012 (docs/testing/TEST_CASES.md section 21): the packaged product against the real DBMS along the install
 * path. Every product jar runs as a separate Java process (see {@link JavaProcess} for why); the steps depend on each other
 * and run in the order of their ids, the way an installation does, and one temporary instance home holds what the product
 * writes. The platform of the host chooses the layout of {@code render-deploy} ({@link InstalledInstance}): on Windows it
 * needs drive paths and is skipped without them. No test profile is activated.
 *
 * <p>Install steps that are not run here are listed in section 21 of the test cases ({@code prepare-host} needs an elevated
 * prompt for the ACLs, WinSW and {@code sc.exe} are not run).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PackagedProductSystemTest {

    private static final Pattern SCHEMA_ACCOUNT = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,29}");
    private static final String REASON = "a reason that is long enough";
    /** The environment variable of the product that binds to {@code ledger.jdbc.password} (Spring relaxed binding). */
    private static final String PASSWORD_VARIABLE = "LEDGER_JDBC_PASSWORD";
    private static final int PROCESS_SECONDS = 180;

    /** The directory of the whole class (a static field is injected before the {@code @BeforeAll} method). */
    @TempDir
    static Path work;

    private final JsonMapper mapper = JsonMapper.builder().build();
    private TestDatabaseSettings database;
    private OwnerDatabase owner;
    private Path cliJar;
    private Path mcpJar;
    private Path hookJar;
    private InstalledInstance instance;
    private Path etc;
    private Path runs;
    private String schema;
    private String otherSchema;
    private int port;
    private List<String> serverArguments;
    private String token;
    private String secondHostId;
    private String secondAuthor;
    private Process server;
    private McpSyncClient client;

    // the facts of the steps that later steps need
    private String projectId;
    private String author;
    private Path keys;
    private String hostId;
    private String issueId;
    private String specId;
    private String taskId;
    private final List<String> sentOperationKeys = new ArrayList<>();
    private Map<String, String> issueBeforeEdit;
    private Map<String, String> taskBeforeTransition;
    private Map<String, String> specBeforeComplete;
    private Map<String, String> specBeforeVerify;
    private List<Map<String, String>> schemaHistoryAfterMigrate;
    private int historyRowsAfterWrites;
    private int receiptsAfterWrites;

    @BeforeAll
    void prepare() throws IOException {
        // the platform of the host (Linux or Windows) decides how the instance is rendered (W7-SYS-03); the test is skipped
        // where the temporary directory cannot hold the Windows layout
        instance = InstalledInstance.on(work);
        etc = instance.etc();
        runs = Files.createDirectories(work.resolve("runs"));
        database = TestDatabaseSettings.fromSystemProperties();
        owner = new OwnerDatabase(database);
        cliJar = jar("ledger.cli.jar");
        mcpJar = jar("ledger.mcp.jar");
        hookJar = jar("ledger.hook.jar");
        // only the names: the schemas are made by the product, and the leftover sweep of TestDatabase cleans a name that a
        // killed run leaves (the shared pool of TestDatabase is not opened here)
        schema = TestDatabase.shared().reserveSchemaName();
        otherSchema = TestDatabase.shared().reserveSchemaName();
        assertThat(SCHEMA_ACCOUNT.matcher(database.appUser()).matches()).as("the application account is a plain name").isTrue();
        port = freePort();
    }

    @AfterAll
    void cleanUp() throws IOException {
        // also when a step failed: no process and no schema is left (SYS-011 does the same and checks it)
        if (keys != null && hookJar != null) {
            // the resident program of the hook that the steps started (nothing happens if there is none)
            assertThat(hook(keys, "", "stop").exit()).as("the resident hook program is stopped").isZero();
        }
        close();
        if (owner != null && schema != null) {
            for (String name : List.of(schema, otherSchema)) {
                try {
                    owner.execute("DROP SCHEMA IF EXISTS " + name + " CASCADE");
                } catch (RuntimeException failure) {
                    System.err.println("the schema " + name + " could not be dropped; the next run sweeps it: "
                            + failure.getMessage());
                }
            }
        }
    }

    // ---- the install path ----------------------------------------------------------------------------------------

    @Test
    @Order(1)
    @DisplayName("SYS-001: render-deploy writes the settings and the service definition of an instance")
    void renderDeploy() throws IOException {
        List<String> command = new ArrayList<>(List.of("render-deploy"));
        command.addAll(instance.renderArguments(slash(JavaProcess.java()), database.url(), database.appUser(), schema, port));
        JavaProcess.Result result = cli(false, null, command.toArray(String[]::new));
        assertThat(result.exit()).as(result.streams()).isZero();
        String application = Files.readString(etc.resolve("application.yaml"));
        assertThat(application).contains(database.url()).contains(database.appUser()).contains(schema);
        assertThat(Files.readString(etc.resolve("mcp.yaml"))).contains("port: " + port);
        serverArguments = instance.serverArguments();
        assertThat(serverArguments).contains("-jar");
        assertThat(serverArguments.getLast()).startsWith("--spring.config.import=").contains("optional:configtree:");
        // SPL-008: the MCP server imports the folders common and mcp of the secrets as trees of their own, not the secret directory
        // and not the folder of the admin web; the key files of the attachments are beside the secrets, in no tree
        assertThat(serverArguments.getLast()).contains(slash(etc) + "/secrets/common/,optional:configtree:" + slash(etc) + "/secrets/mcp/")
                .doesNotContain("/secrets/admin").doesNotContain("/secrets/tool").doesNotEndWith("/secrets/");
        // the file names the path of a real installation on Linux (the files are below a root), not the path of this host
        assertThat(application).contains(instance.renderedEtc() + "/attachment-keys").doesNotContain("/secrets/attachment-keys");
    }

    @Test
    @Order(2)
    @DisplayName("SYS-002: token-generate stores the token of the agents in the secret directory and keeps it")
    void tokenGenerate() throws IOException {
        JavaProcess.Result first = cli(false, null, "token-generate", "ledger.mcp.token");
        assertThat(first.exit()).as(first.streams()).isZero();
        Path file = etc.resolve("secrets").resolve("mcp").resolve("ledger.mcp.token");
        assertThat(file).isRegularFile();
        token = Files.readString(file, StandardCharsets.UTF_8).strip();
        assertThat(token.length()).isGreaterThanOrEqualTo(16);
        assertThat(first.out() + first.err()).doesNotContain(token);
        JavaProcess.Result again = cli(false, null, "token-generate", "ledger.mcp.token");
        assertThat(again.exit()).as(again.streams()).isZero();
        assertThat(Files.readString(file, StandardCharsets.UTF_8).strip()).isEqualTo(token);
    }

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
        List<String> tables = owner.rows("SELECT table_name FROM information_schema.tables WHERE table_schema = '"
                + schema + "'").stream().map(row -> row.get("table_name")).toList();
        assertThat(tables).contains("project", "issue", "spec", "task", "milestone_criterion", "deliverable", "history",
                "request_receipt", "session_key", "session_token", "session_grant", "host_key", "schema_history");
        schemaHistoryAfterMigrate = schemaHistory(schema);
        assertThat(schemaHistoryAfterMigrate).hasSize(ShippedMigrations.count()).allSatisfy(row -> assertThat(row.get("outcome"))
                .isEqualTo("SUCCEEDED"));
        assertThat(privileges("history")).containsExactlyInAnyOrder("SELECT", "INSERT");
        assertThat(privileges("issue")).contains("SELECT", "INSERT", "UPDATE").doesNotContain("DELETE");
        assertThat(privileges("spec")).contains("SELECT", "INSERT", "UPDATE").doesNotContain("DELETE");
        // the step of the DBMS that the grant template leaves to the operator: the account may look into the schema
        owner.execute("GRANT USAGE ON SCHEMA " + schema + " TO " + database.appUser());
    }

    @Test
    @Order(5)
    @DisplayName("SYS-005: the owner sets up the project, registers the host key that the hook printed and grants directly for two sessions with the commands of the product")
    void ownerSetup() throws IOException {
        // The real install in its order (ATA-036, ATA-037): prepare-host makes the folders (it is not run here: it needs an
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

        projectId = "sysproj";
        JavaProcess.Result project = cli(true, null, "project-add", projectId, "SYSTEST", "SystemTest");
        assertThat(project.exit()).as(project.streams()).isZero();
        // setup added the seed codes; the owner sets the one the issues use (a new name of the seed code ARC)
        JavaProcess.Result code = cli(true, null, "code-set", "ISSUE_CATEGORY", "ARC", "Architecture");
        assertThat(code.exit()).as(code.streams()).isZero();

        hostId = "sys" + UUID.randomUUID().toString().substring(0, 8);
        author = "claude:" + hostId;
        keys = work.resolve("keys");

        JavaProcess.Result granted = cli(true, null, "grant", author, projectId, "issue", "spec", "task",
                "deliverable", "verify");
        assertThat(granted.exit()).as(granted.streams()).isZero();
        JavaProcess.Result listed = cli(true, null, "grants", author);
        assertThat(listed.exit()).as(listed.streams()).isZero();
        assertThat(listed.out()).contains(author, projectId, "issue", "spec", "task", "deliverable", "verify");

        // the hook of this PC prints the host key for the server name of the host (ledger); the owner compares the fingerprint
        // and registers the key. Every session of this PC is proven by it, the grants decide what a session may do
        JavaProcess.Result printed = hook(keys, "", "host-key", "ledger");
        assertThat(printed.exit()).as(printed.streams()).isZero();
        String publicKey = printedLine(printed.out(), "public-key: ");
        String fingerprint = printedLine(printed.out(), "fingerprint: ");
        assertThat(printedLine(printed.out(), "server: ")).isEqualTo("ledger");
        JavaProcess.Result registered = cli(true, null, "host-key-register", "system-pc", publicKey, fingerprint);
        assertThat(registered.exit()).as(registered.streams()).isZero();
        JavaProcess.Result keyList = cli(true, null, "host-key-list");
        assertThat(keyList.exit()).as(keyList.streams()).isZero();
        assertThat(keyList.out()).contains("system-pc", fingerprint);

        secondHostId = "rev" + UUID.randomUUID().toString().substring(0, 8);
        secondAuthor = "claude:" + secondHostId;
        JavaProcess.Result secondGranted = cli(true, null, "grant", secondAuthor, projectId, "spec", "deliverable");
        assertThat(secondGranted.exit()).as(secondGranted.streams()).isZero();
    }

    // ---- the server ----------------------------------------------------------------------------------------------

    @Test
    @Order(6)
    @DisplayName("SYS-006: the packaged server starts with the registered driver, the schema guard and the application account; mcp-check passes")
    void serverStartsAndMcpCheckPasses() throws Exception {
        require(serverArguments, "SYS-001");
        List<String> arguments = new ArrayList<>();
        for (int i = 0; i < serverArguments.size(); i++) {
            String argument = serverArguments.get(i);
            // the jar of the rendered service definition is the built jar; every other argument is the service's own
            arguments.add(i > 0 && serverArguments.get(i - 1).equals("-jar") ? mcpJar.toString() : argument);
        }
        arguments.add("--ledger.jdbc.pool-size=2");
        arguments.addAll(instance.attachmentArguments());
        server = JavaProcess.start(runs, appEnvironment(), work.resolve("server.log"), arguments);

        awaitHealthy();
        JavaProcess.Result check = cli(false, null, "mcp-check", "--url=http://127.0.0.1:" + port + "/mcp");
        assertThat(check.exit()).as(check.streams()).isZero();
        assertThat(check.out()).contains("/mcp");
    }

    @Test
    @Order(7)
    @DisplayName("SYS-007: direct hook-stamped writes, independent spec verification across two sessions, whoami and read tools work against the packaged server")
    void signedWritesAndReads() throws IOException {
        require(server, "SYS-006");
        client = openClientWithBearer(token);

        JsonNode created = write("ledger_issue_save", Map.of("project_id", projectId, "title", "first title",
                "category", "ARC", "severity", "P2", "symptom", "symptom of the issue",
                "root_cause", "cause of the issue", "reason", REASON));
        issueId = created.path("id").asString();
        assertThat(created.path("version").asLong()).isEqualTo(1);
        assertThat(created.path("author").asString()).isEqualTo(author);
        issueBeforeEdit = row("SELECT title, status, severity, category, version FROM " + schema + ".issue WHERE id = '"
                + issueId + "'");

        JsonNode edited = write("ledger_issue_save", Map.of("id", issueId, "expected_version", 1,
                "title", "second title", "reason", REASON));
        assertThat(edited.path("version").asLong()).isEqualTo(2);

        JsonNode task = write("ledger_task_save", Map.of("project_id", projectId, "title", "the task",
                "purpose", "purpose of the task", "success_condition", "success of the task", "reason", REASON));
        taskId = task.path("id").asString();
        assertThat(task.path("version").asLong()).isEqualTo(1);
        taskBeforeTransition = row("SELECT title, state, version FROM " + schema + ".task WHERE id = '" + taskId + "'");

        JsonNode transitioned = write("ledger_transition", Map.of("entity", "task", "id", taskId, "expected_version", 1,
                "to", "ACTIVE", "reason", REASON));
        assertThat(transitioned.path("to").asString()).isEqualTo("ACTIVE");
        assertThat(transitioned.path("version").asLong()).isEqualTo(2);

        JsonNode secondWho = call(client, "ledger_whoami", hookedAs("claude", secondHostId, secondAuthor, "ledger_whoami", Map.of()));
        assertThat(secondWho.path("author").asString()).isEqualTo(secondAuthor);
        assertThat(secondWho.path("grants").toString()).contains("spec", "deliverable", projectId);

        JsonNode spec = writeAs("claude", secondHostId, secondAuthor, "ledger_spec_save", Map.of("project_id", projectId,
                "title", "scene lighting spec", "summary", "universal spec summary",
                "acceptance_criteria", "approved lighting cue sheet", "reason", REASON));
        specId = spec.path("id").asString();
        assertThat(spec.path("version").asLong()).isEqualTo(1);
        assertThat(spec.path("author").asString()).isEqualTo(secondAuthor);
        specBeforeComplete = row("SELECT title, status, version FROM " + schema + ".spec WHERE id = '" + specId + "'");

        String cueSheet = "Cue sheet for the final scene.";
        String cueSheetAttachment = archiveEvidence("claude", secondHostId, secondAuthor, "cue-sheet.txt", cueSheet);
        JsonNode deliverable = writeAs("claude", secondHostId, secondAuthor, "ledger_record_deliverable", Map.of("target_entity", "spec",
                "target_id", specId, "kind", "document", "deliverable_ref", "doc:lighting-sheet-v1",
                "summary", "final lighting cue sheet", "mark_done", true, "reason", REASON,
                "attachment_id", cueSheetAttachment));
        assertThat(deliverable.path("target_state").asString()).isEqualTo("COMPLETED");
        assertThat(deliverable.path("version").asLong()).isEqualTo(2);
        specBeforeVerify = row("SELECT title, status, version FROM " + schema + ".spec WHERE id = '" + specId + "'");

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
        assertThat(who.path("grants").toString()).contains("issue", "spec", "task", "deliverable", "verify", projectId);

        JsonNode specDetail = call(client, "ledger_spec", Map.of("id", specId));
        assertThat(specDetail.path("status").asString()).isEqualTo("VERIFIED");
        assertThat(specDetail.path("deliverables")).hasSize(1);
        assertThat(specDetail.path("deliverables").get(0).path("attachment_id").asString()).isEqualTo(cueSheetAttachment);

        JsonNode history = call(client, "ledger_history", Map.of("project", projectId, "include_before", true));
        List<String> ops = new ArrayList<>();
        history.path("items").forEach(item -> ops.add(item.path("op").asString()));
        assertThat(ops).containsExactly("CREATE", "EDIT", "CREATE", "TRANSITION", "CREATE", "CREATE",
                "TRANSITION", "TRANSITION");
        assertThat(history.path("items").get(1).path("before_data").path("title").asString()).isEqualTo("first title");
        assertThat(history.path("items").get(7).path("attachment_id").asString()).isEqualTo(reviewAttachment);
        assertThat(call(client, "ledger_projects", Map.of()).path("items").toString()).contains(projectId);
    }

    @Test
    @Order(8)
    @DisplayName("Uploads 95 original files through Spring Boot multipart and seals one attachment with MCP")
    void uploadsOriginalFilesAsOneAttachment() throws Exception {
        require(client, "SYS-007");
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
        assertThat(plan.exit()).as(plan.streams()).isZero();
        Map<String, Object> declaration = new LinkedHashMap<>();
        mapper.readTree(plan.out()).properties()
                .forEach(field -> declaration.put(field.getKey(), mapper.convertValue(field.getValue(), Object.class)));
        JsonNode begun = call(client, "artifact_begin", hooked("artifact_begin", declaration));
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
        JsonNode plan = call(client, "artifact_read", hooked("artifact_read", Map.of("attachmentId", attachmentId, "seq", seq)));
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
            HttpResponse<String> bearerOnly = http.send(request.header("Authorization", "Bearer " + token).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(bearerOnly.statusCode()).isEqualTo(403);
            HttpResponse<String> wrongHash = http.send(request.header("X-Veridger-Upload", uploadTicket).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(wrongHash.statusCode()).isEqualTo(409);
            assertThat(mapper.readTree(wrongHash.body()).path("code").asString()).isEqualTo("CHUNK_HASH_MISMATCH");
        }
        JsonNode status = call(client, "artifact_status", Map.of("uploadId", uploadId));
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

    @Test
    @Order(9)
    @DisplayName("SYS-008: the rows, one receipt per write and the before_data are in the database as the writes made them")
    void rowsReceiptsAndBeforeData() throws IOException {
        require(issueId, "SYS-007");
        assertThat(rows("SELECT title, version FROM " + schema + ".issue")).containsExactly(
                Map.of("title", "second title", "version", "2"));
        assertThat(rows("SELECT state, version FROM " + schema + ".task")).containsExactly(
                Map.of("state", "ACTIVE", "version", "2"));
        assertThat(rows("SELECT status, version FROM " + schema + ".spec")).containsExactly(
                Map.of("status", "VERIFIED", "version", "3"));
        assertThat(rows("SELECT target_entity, kind, deliverable_ref FROM " + schema + ".deliverable")).containsExactly(
                Map.of("target_entity", "SPEC", "kind", "document", "deliverable_ref", "doc:lighting-sheet-v1"));

        List<Map<String, String>> history = rows("SELECT op, entity, operation_key, before_data FROM " + schema
                + ".history ORDER BY id");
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
                .isEqualTo(issueBeforeEdit);
        assertThat(beforeValues(history.get(3).get("before_data"), "title", "state", "version"))
                .isEqualTo(taskBeforeTransition);
        assertThat(beforeValues(history.get(6).get("before_data"), "title", "status", "version"))
                .isEqualTo(specBeforeComplete);
        assertThat(beforeValues(history.get(7).get("before_data"), "title", "status", "version"))
                .isEqualTo(specBeforeVerify);

        List<Map<String, String>> receipts = rows("SELECT operation_key, operation FROM " + schema
                + ".request_receipt ORDER BY created_at, operation_key");
        assertThat(receipts).extracting(row -> row.get("operation_key")).containsExactlyInAnyOrderElementsOf(sentOperationKeys);
        assertThat(receipts).extracting(row -> row.get("operation")).containsExactlyInAnyOrder("SAVE", "SAVE", "SAVE",
                "TRANSITION", "SAVE", "RECORD_DELIVERABLE", "TRANSITION");
        historyRowsAfterWrites = history.size();
        receiptsAfterWrites = receipts.size();
    }

    @Test
    @Order(10)
    @DisplayName("SYS-009: migrate as the application account is refused, nothing is created and schema_history does not change")
    void migrateAsApplicationAccountIsRefused() {
        require(schemaHistoryAfterMigrate, "SYS-004");
        JavaProcess.Result result = cli(true, null, "migrate", "--app-account=" + database.appUser(),
                "--ledger.schema.name=" + otherSchema);
        assertThat(result.exit()).as(result.streams()).isNotZero();
        assertThat(owner.schemaExists(otherSchema)).as("the second schema must not exist").isFalse();
        assertThat(schemaHistory(schema)).isEqualTo(schemaHistoryAfterMigrate);
    }

    @Test
    @Order(11)
    @DisplayName("SYS-010: a write with the shared gate token and without the attestation of the hook, and one with a plain <vendor>:<session-id>, are refused by the packaged server and write nothing")
    void unsignedWriteIsRefused() throws IOException {
        require(client, "SYS-007");
        CallToolResult result = send(client, "ledger_issue_save", Map.of("operationKey", UUID.randomUUID().toString(),
                "project_id", projectId, "title", "unsigned", "category", "ARC", "severity", "P2", "symptom", "b",
                "root_cause", "c", "reason", REASON));
        assertThat(result.isError()).as("the unsigned write must fail, got %s", result.content()).isTrue();
        JsonNode envelope = mapper.valueToTree(result.structuredContent());
        assertThat(envelope.path("schemaVersion").asString()).isEqualTo("1.0.0");
        assertThat(envelope.path("ok").asBoolean()).isFalse();
        assertThat(envelope.path("data").isNull()).isTrue();
        assertThat(envelope.path("error").path("code").asString()).isEqualTo("HOST_ATTESTATION_REQUIRED");
        assertThat(rows("SELECT id FROM " + schema + ".history")).hasSize(historyRowsAfterWrites);
        assertThat(rows("SELECT operation_key FROM " + schema + ".request_receipt")).hasSize(receiptsAfterWrites);

        // a plain author, as the hooks of the versions 4 to 10 sent it, is not proven by anything
        Map<String, Object> plain = new LinkedHashMap<>(Map.of("operationKey", UUID.randomUUID().toString(),
                "project_id", projectId, "title", "plain", "category", "ARC", "severity", "P2", "symptom", "b",
                "root_cause", "c", "reason", REASON));
        plain.put("_hostAttestation", author);
        CallToolResult unsigned = send(client, "ledger_issue_save", plain);
        assertThat(unsigned.isError()).as("the plain author must fail, got %s", unsigned.content()).isTrue();
        assertThat(mapper.valueToTree(unsigned.structuredContent()).path("error").path("code").asString())
                .isEqualTo("ATTESTATION_UNSIGNED");
        assertThat(rows("SELECT id FROM " + schema + ".history")).hasSize(historyRowsAfterWrites);
        assertThat(rows("SELECT operation_key FROM " + schema + ".request_receipt")).hasSize(receiptsAfterWrites);
    }

    // ---- the end -------------------------------------------------------------------------------------------------

    @Test
    @Order(12)
    @DisplayName("SYS-011: the server process ends and the schemas are dropped")
    void stopAndDrop() {
        close();
        assertThat(server == null || !server.isAlive()).as("the server process has ended").isTrue();
        for (String name : List.of(schema, otherSchema)) {
            owner.execute("DROP SCHEMA IF EXISTS " + name + " CASCADE");
            assertThat(owner.schemaExists(name)).as("the schema %s is dropped", name).isFalse();
        }
    }

    @Test
    @Order(13)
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
                String content = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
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
    private JavaProcess.Result cli(boolean asApplication, String stdin, String... arguments) {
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
     * The hook as a host starts it: the light client, whose first call starts the resident program of this test. The home folder
     * of the process is a folder of the test, so the real home folder is never touched and the program is found again by the next
     * call; {@link #cleanUp} ends it.
     */
    private JavaProcess.Result hook(Path keyFolder, String stdin, String... arguments) throws IOException {
        return JavaProcess.run(runs, List.of("-Duser.home=" + work.resolve("hook-home")),
                Map.of("LEDGER_HOOK_KEY_DIR", keyFolder.toString(), "LEDGER_HOOK_RESIDENT_IDLE_TIMEOUT", "PT2M"), stdin, 60,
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
        JavaProcess.Result run = hook(keys, event, hookClient);
        assertThat(run.exit()).as(run.streams()).isZero();
        JsonNode updated = mapper.readTree(run.out()).path("hookSpecificOutput").path("updatedInput");
        assertThat(updated.isObject()).as("the hook answered %s", run.out()).isTrue();
        Map<String, Object> sent = new LinkedHashMap<>();
        updated.properties().forEach(entry -> sent.put(entry.getKey(), mapper.convertValue(entry.getValue(), Object.class)));
        // the hook signs: the token is ala4.<author>.<tool>... with the author as unpadded base64url in its second part
        String token = String.valueOf(sent.get("_hostAttestation"));
        String[] parts = token.split("[.]", -1);
        assertThat(parts).hasSize(8);
        assertThat(parts[0]).isEqualTo("ala4");
        assertThat(new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)).isEqualTo(expectedAuthor);
        assertThat(new String(Base64.getUrlDecoder().decode(parts[2]), StandardCharsets.UTF_8)).isEqualTo(tool);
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
        return call(client, tool, sent);
    }

    private JsonNode call(McpSyncClient mcp, String tool, Map<String, Object> sent) {
        CallToolResult result = send(mcp, tool, sent);
        assertThat(result.isError()).as("%s failed: %s", tool, result.content()).isFalse();
        JsonNode envelope = mapper.valueToTree(result.structuredContent());
        assertThat(envelope.path("schemaVersion").asString()).isEqualTo("1.0.0");
        assertThat(envelope.path("ok").asBoolean()).isTrue();
        assertThat(envelope.path("error").isNull()).isTrue();
        return envelope.path("data");
    }

    private CallToolResult send(McpSyncClient mcp, String tool, Map<String, Object> arguments) {
        return mcp.callTool(CallToolRequest.builder(tool)
                .arguments(new JacksonMcpJsonMapper(mapper), mapper.writeValueAsString(arguments)).build());
    }

    private McpSyncClient openClientWithBearer(String bearer) {
        var transport = HttpClientStreamableHttpTransport.builder("http://127.0.0.1:" + port).endpoint("/mcp")
                .jsonMapper(new JacksonMcpJsonMapper(mapper))
                .addHttpRequestCustomizer((request, method, uri, body, context) ->
                        request.header("Authorization", "Bearer " + bearer))
                .build();
        McpSyncClient mcp = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30))
                .initializationTimeout(Duration.ofSeconds(30)).build();
        mcp.initialize();
        return mcp;
    }

    /** Closes the clients and ends the server process; safe to call again. */
    private void close() {
        for (McpSyncClient mcp : Stream.of(client).filter(java.util.Objects::nonNull).toList()) {
            try {
                mcp.closeGracefully();
            } catch (RuntimeException ignored) {
                // the server is stopped next; a client that cannot close gracefully holds nothing the test needs
            }
        }
        client = null;
        JavaProcess.stop(server);
    }

    /** Polls {@code /healthz} until the server answers UP; fails at once when the process ends (with its log). */
    private void awaitHealthy() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/healthz"))
                .timeout(Duration.ofSeconds(5)).build();
        long deadline = System.nanoTime() + Duration.ofSeconds(PROCESS_SECONDS).toNanos();
        String last = "no answer yet";
        while (System.nanoTime() < deadline) {
            assertThat(server.isAlive()).as("the server ended with exit %s; its log:\n%s", server.isAlive() ? "-" : server.exitValue(),
                    JavaProcess.tail(JavaProcess.text(work.resolve("server.log"))))
                    .isTrue();
            try {
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                last = response.statusCode() + " " + response.body();
                if (response.statusCode() == 200 && response.body().contains("UP")) {
                    return;
                }
            } catch (IOException notYet) {
                last = notYet.getClass().getSimpleName();
            }
            Thread.sleep(500);
        }
        throw new AssertionError("the server was not healthy in " + PROCESS_SECONDS + " seconds (last: " + last
                + "); its log:\n" + JavaProcess.tail(JavaProcess.text(work.resolve("server.log"))));
    }

    private List<Map<String, String>> rows(String sql) {
        return owner.rows(sql);
    }

    private Map<String, String> row(String sql) {
        List<Map<String, String>> rows = owner.rows(sql);
        assertThat(rows).hasSize(1);
        return rows.getFirst();
    }

    private List<Map<String, String>> schemaHistory(String name) {
        return owner.rows("SELECT version, attempt, script, digest, applied_at, outcome FROM " + name
                + ".schema_history ORDER BY version, attempt");
    }

    /** The privileges the application account holds on a table of the schema (information_schema, ANSI). */
    private List<String> privileges(String table) {
        return owner.rows("SELECT privilege_type FROM information_schema.table_privileges WHERE table_schema = '" + schema
                + "' AND table_name = '" + table + "' AND grantee = '" + database.appUser() + "'").stream()
                .map(row -> row.get("privilege_type")).toList();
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

    /** A step that an earlier case makes is missing: say which one instead of a null pointer. */
    private static void require(Object fact, String step) {
        assertThat(fact).as("the fact of %s: that case did not run or failed", step).isNotNull();
    }
}
