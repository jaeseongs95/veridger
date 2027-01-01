// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import lombok.Getter;
import org.jspecify.annotations.Nullable;
import org.veridger.testing.Waits;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestDatabaseSettings;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * An installation of the packaged product for the tests that need none of their own, those of its purposes first: the jars
 * installed in the order of the guide on a schema of its own, with the MCP server, the admin web and the resident hook running. A
 * test reaches it as people and agents do: with a command of the owner ({@link #cli}), a signed tool call of a session
 * ({@link #call}) and the pages of the admin web, where the owner may also let in a program that signs in with OAuth instead of a
 * hook ({@link #connect}).
 *
 * <p>Tests may use one installation at the same time: once it is installed, only the connections of the OAuth sessions change here.
 *
 * <p>It gives out no way to the database: it knows the accounts only to install, and to drop the schema when it is closed.
 */
public final class InstalledProduct implements AutoCloseable {

    /** The program of the sessions that signed in with OAuth: they have a connection of their own and no hook. */
    public static final String OAUTH = "oauth";

    private static final int PROCESS_SECONDS = 120;

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final TestDatabaseSettings database = TestDatabaseSettings.fromSystemProperties();
    private final String schema = TestDatabase.shared().reserveSchemaName();
    private final Path work;
    private final Path runs;
    private final InstalledInstance instance;
    private final int mcpPort = LoopbackPorts.next();
    private final int adminPort = LoopbackPorts.next();
    private final List<Process> servers = new ArrayList<>();
    /** The tools that the server offers, by name: the names of the arguments that each takes. */
    @Getter
    private final Map<String, Set<String>> tools = new TreeMap<>();
    /** The connections of the sessions that signed in with OAuth, by the name of the session. */
    private final Map<String, McpConnection> connections = new ConcurrentHashMap<>();
    /** The token that the owner signs in to the admin web with. */
    @Getter
    private String adminToken = "";
    /** The token that every agent of this computer reaches the MCP server with. */
    @Getter
    private String agentToken = "";
    /** The computer that the product is installed for; it is stopped with the product. */
    private final Computer own;
    private final StepFact<McpConnection> client = new StepFact<>("the start of the MCP server");

    private InstalledProduct(Path work) throws IOException {
        this.work = work;
        own = new Computer(work.resolve("hook-home"), work.resolve("keys"));
        runs = Files.createDirectories(work.resolve("runs"));
        instance = InstalledInstance.on(work);
    }

    /** Installs the product in a temporary folder of its own and starts it; a failed installation leaves nothing behind. */
    public static InstalledProduct install() throws Exception {
        InstalledProduct product = prepared(Files.createTempDirectory("installed-product"));
        try {
            product.start();
            return product;
        } catch (Exception | AssertionError failure) {
            try (product) {
                throw failure;
            }
        }
    }

    /** The installation before anything of it is started; the folder goes again when this host cannot hold it. */
    private static InstalledProduct prepared(Path work) throws IOException {
        try {
            return new InstalledProduct(work);
        } catch (IOException | RuntimeException failure) {
            FolderTree.delete(work);
            throw failure;
        }
    }

    private void start() throws Exception {
        List<String> render = new ArrayList<>(List.of("render-deploy"));
        render.addAll(instance.renderArguments(InstalledInstance.slash(JavaProcess.java()), database.url(), database.appUser(),
                schema, mcpPort));
        cli(render.toArray(String[]::new));
        Together.run(
                () -> cli("token-generate", "ledger.mcp.token", "--copy-to=ledger.admin.agent-token")
                        + cli("token-generate", "ledger.admin.token"),
                this::registerDriver);
        agentToken = secret("mcp", "ledger.mcp.token");
        adminToken = secret("admin", "ledger.admin.token");
        String ownerPassword = database.ownerPassword().orElseThrow(() -> new IllegalStateException(
                "the installation needs the password file of the owner (ledger.test.jdbc-password-file)"));
        succeeded(run(ownerPassword + "\n", "setup", "--owner-account=" + database.user(), "--stdin",
                "--app-account=" + database.appUser()));
        Together.run(this::registerHostKey, this::startServers);
        client.set(McpConnection.open(mcpAddress(), agentToken));
        for (Tool tool : client.get().tools()) {
            JsonNode schema = mapper.valueToTree(tool.inputSchema());
            tools.put(tool.name(), Set.copyOf(schema.path("properties").propertyNames()));
        }
    }

    private String registerDriver() throws IOException {
        Path driver = Path.of(System.getProperty("ledger.test.postgres-jar"));
        Path copy = Files.createDirectories(instance.etc().resolve("drivers")).resolve(driver.getFileName());
        Files.write(copy, Files.readAllBytes(driver));
        return cli("driver-register", "--jar=" + copy, "--class=org.postgresql.Driver");
    }

    /** Starts the MCP server and the admin web and waits until both answer. */
    private List<Process> startServers() throws Exception {
        List<String> mcp = serverArguments(false, "ledger.mcp.jar");
        mcp.addAll(instance.mcpChunkArguments());
        mcp.addAll(List.of("--ledger.mcp.oauth.enabled=true", "--ledger.mcp.oauth.dcr-enabled=true",
                "--ledger.mcp.oauth.public-url=" + mcpAddress(),
                "--ledger.mcp.oauth.authorization-url=" + adminAddress() + "/oauth/authorize",
                "--ledger.mcp.oauth.key-directory=" + InstalledInstance.slash(work.resolve("oauth-keys"))));
        List<String> admin = serverArguments(true, "ledger.admin.jar");
        admin.addAll(List.of("--server.port=" + adminPort, "--server.servlet.session.cookie.secure=false",
                "--ledger.admin.sign-in=token", "--ledger.admin.oauth.enabled=true",
                "--ledger.admin.oauth.mcp-resource-url=" + mcpAddress()));
        Path mcpLog = work.resolve("mcp.log");
        Path adminLog = work.resolve("admin.log");
        servers.add(JavaProcess.start(runs, appEnvironment(), mcpLog, mcp));
        servers.add(JavaProcess.start(runs, appEnvironment(), adminLog, admin));
        awaitHealthy(servers.getFirst(), mcpPort, mcpLog);
        awaitHealthy(servers.getLast(), adminPort, adminLog);
        return servers;
    }

    private String registerHostKey() {
        succeeded(hook("start"));
        String printed = succeeded(hook("host-key", "ledger"));
        return cli("host-key-register", "purpose-pc", printedLine(printed, "public-key: "), printedLine(printed, "fingerprint: "));
    }

    /** Runs a command of the owner to its end and answers what it printed; a refused command fails the test. */
    public String cli(String... arguments) {
        return succeeded(run(null, arguments));
    }

    /** Runs a command of the owner to its end and answers how it ended and what it wrote, a refused command included. */
    public Ended cliEnded(String... arguments) {
        JavaProcess.Result result = run(null, arguments);
        return new Ended(result.exit(), result.out() + result.err());
    }

    /**
     * One tool call of the session {@code sessionId} of the program {@code vendor}, signed by the installed hook, or sent
     * over the connection of a session that signed in with OAuth: the envelope of the answer, a refusal included.
     */
    public JsonNode call(String vendor, String sessionId, String tool, Map<String, Object> input) {
        return vendor.equals(OAUTH) ? Objects.requireNonNull(connections.get(sessionId), sessionId).envelope(tool, input)
                : send(tool, signed(vendor, sessionId, tool, input));
    }

    /**
     * The input of a tool call as the installed hook signs it for the session: the packaged jar of the hook runs as a process, as a
     * host starts it for each call. A session of {@link #OAUTH} needs none of that, so tests in which the hook is not the subject use one.
     */
    public JsonNode signed(String vendor, String sessionId, String tool, Map<String, Object> input) {
        return computer().signed(vendor, sessionId, tool, input);
    }

    /** Sends a tool call with exactly this input, signed or not, as any program on this computer can that holds the agent token. */
    public JsonNode send(String tool, Object input) {
        return client.get().envelope(tool, input);
    }

    /** Opens the connection of the session {@code sessionId} of the program {@link #OAUTH} with the token that it was given. */
    public void connect(String sessionId, String accessToken) {
        McpConnection earlier = connections.put(sessionId, McpConnection.open(mcpAddress(), accessToken));
        if (earlier != null) {
            earlier.close();
        }
    }

    /**
     * Connects this computer with the server through the resident program of the hook, as its owner does, and starts the command that is
     * printed for the agents, as an agent starts it. The agent does not have the token of the server.
     */
    public McpConnection connectThroughTheHook() {
        return computer().connect(mcpAddress());
    }

    /** The computer that the product is installed for: its hook signs the calls of its sessions. */
    public Computer computer() {
        return own;
    }

    /** One more computer, with a hook and keys of its own; it is stopped by the one who asked for it. */
    public Computer anotherComputer(String name) {
        return new Computer(work.resolve(name + "-home"), work.resolve(name + "-keys"));
    }

    /** One computer of a user with the installed hook: the home folder that its programs see and the folder of its keys. */
    public final class Computer implements AutoCloseable {

        private final Path home;
        @Getter
        private final Path keys;

        private Computer(Path home, Path keys) {
            this.home = home;
            this.keys = keys;
        }

        /** The input of a tool call as the hook of this computer signs it for the session. */
        public JsonNode signed(String vendor, String sessionId, String tool, Map<String, Object> input) {
            String event = mapper.writeValueAsString(Map.of("tool_name", "mcp__ledger__" + tool, "tool_input", input,
                    "session_id", sessionId));
            String signed = succeeded(hook(event, vendor));
            JsonNode sent = mapper.readTree(signed).path("hookSpecificOutput").path("updatedInput");
            assertThat(sent.isObject()).as("the hook answered %s", signed).isTrue();
            return sent;
        }

        /**
         * Connects this computer with a server through the resident program of the hook, as its owner does, and starts the
         * command that is printed for the agents, as an agent starts it. The agent does not have the token of the server.
         */
        public McpConnection connect(URI server) {
            String printed = succeeded(hook(agentToken + "\n", "connect", server.toString()));
            String command = printedLine(printed, "command: java -jar ");
            assertThat(command).matches("\".+\" mcp");
            return McpConnection.ofCommand(JavaProcess.java(), JavaProcess.hookOptions(home),
                    Path.of(command.substring(1, command.lastIndexOf('"'))), Map.of("LEDGER_HOOK_KEY_DIR", keys.toString()));
        }

        /** The process of the resident program that serves this computer, as the program itself wrote it down. */
        public long residentProcess() throws IOException {
            try (Stream<Path> files = Files.walk(home.resolve(".veridger").resolve("resident"))) {
                Path address = files.filter(file -> file.endsWith("address")).findFirst()
                        .orElseThrow(() -> new AssertionError("no resident program runs for " + home));
                return Long.parseLong(printedLine(Files.readString(address), "pid="));
            }
        }

        private JavaProcess.Result hook(String stdin, String... arguments) {
            try {
                return JavaProcess.runHook(runs, home, keys, stdin, PROCESS_SECONDS, jar("ledger.hook.jar"), arguments);
            } catch (IOException failure) {
                throw new IllegalStateException("the process of the hook could not be run", failure);
            }
        }

        /** Ends the resident program; with none running, this does nothing. */
        @Override
        public void close() {
            succeeded(hook("", "stop"));
        }
    }

    /** How a program of the installation ended and what it wrote. */
    public record Ended(int exit, String log) {
    }

    /**
     * Starts one more MCP server, with these settings in the place of the installed ones, and answers how it ended: the settings are
     * of a kind that the server must not serve with, so one that stays up fails the test.
     */
    public Ended serverWith(Map<String, String> settings) throws IOException, InterruptedException {
        Map<String, String> all = new LinkedHashMap<>(settings);
        all.put("server.port", Integer.toString(LoopbackPorts.next()));
        List<String> arguments = serverArguments(false, "ledger.mcp.jar");
        all.forEach((name, value) -> {
            arguments.removeIf(argument -> argument.startsWith("--" + name + "="));
            arguments.add("--" + name + "=" + value);
        });
        Path log = Files.createTempFile(work, "mcp-refused", ".log");
        Process server = JavaProcess.start(runs, appEnvironment(), log, arguments);
        try {
            assertThat(server.waitFor(PROCESS_SECONDS, TimeUnit.SECONDS)).as("the server ended; its log:\n%s",
                    JavaProcess.tail(JavaProcess.text(log))).isTrue();
            return new Ended(server.exitValue(), JavaProcess.text(log));
        } finally {
            JavaProcess.stop(server);
        }
    }

    /**
     * Runs a Java program of a user of the product to its end, with the arguments of the {@code java} command, and answers what it
     * printed; how it ended is not judged (a run of tests that fail is a run).
     */
    public String java(List<String> arguments) throws IOException, InterruptedException {
        // no .log: it is no program of the installation, whose logs are checked at the end
        Path log = Files.createTempFile(runs, "java", ".txt");
        Process program = JavaProcess.start(runs, Map.of(), log, arguments);
        try {
            assertThat(program.waitFor(PROCESS_SECONDS, TimeUnit.SECONDS)).as("the program ended; its log:\n%s",
                    JavaProcess.tail(JavaProcess.text(log))).isTrue();
        } finally {
            JavaProcess.stop(program);
        }
        return JavaProcess.text(log);
    }

    /** The jar of the test adapter that a user puts on the class path of their JUnit tests. */
    public Path testAdapter() {
        return jar("ledger.test-adapter.jar");
    }

    /** The address that agents and the commands which send files reach the server at. */
    public URI mcpAddress() {
        return URI.create("http://127.0.0.1:" + mcpPort + "/mcp");
    }

    /** The address of the admin web, without a slash at its end. */
    public URI adminAddress() {
        return URI.create("http://127.0.0.1:" + adminPort);
    }

    @Override
    public void close() {
        assertAll("the clean-up of the installation",
                () -> connections.values().forEach(McpConnection::close),
                () -> client.take().ifPresent(McpConnection::close),
                () -> servers.reversed().forEach(JavaProcess::stop),
                // always: a call of the hook starts the resident program when none runs; with none running, stop does nothing
                own::close,
                this::checkLogs,
                () -> new OwnerDatabase(database).dropSchemaIfExists(schema),
                () -> FolderTree.delete(work));
    }

    private void checkLogs() throws IOException {
        List<String> secrets = new ArrayList<>(List.of(agentToken, adminToken));
        database.ownerPassword().ifPresent(secrets::add);
        database.appPassword().ifPresent(secrets::add);
        // an installation that failed before it made the tokens has none
        secrets.removeIf(String::isEmpty);
        ProgramLogs.assertClean(work, secrets);
    }

    private String secret(String folder, String name) throws IOException {
        return Files.readString(instance.etc().resolve("secrets").resolve(folder).resolve(name), StandardCharsets.UTF_8).strip();
    }

    private JavaProcess.Result run(@Nullable String stdin, String... arguments) {
        List<String> all = new ArrayList<>(Arrays.asList(arguments));
        all.add("--ledger.secrets.home=" + InstalledInstance.slash(instance.etc()));
        all.add("--ledger.jdbc.pool-size=2");
        all.addAll(instance.attachmentArguments());
        try {
            return JavaProcess.runCli(runs, work.resolve("hook-home"), work.resolve("keys"), appEnvironment(), stdin, PROCESS_SECONDS,
                    jar("ledger.cli.jar"), all.toArray(String[]::new));
        } catch (IOException failure) {
            throw new IllegalStateException("the process of ledger-cli could not be run", failure);
        }
    }

    private JavaProcess.Result hook(String... arguments) {
        return hookWithInput("", arguments);
    }

    private JavaProcess.Result hookWithInput(String stdin, String... arguments) {
        try {
            return JavaProcess.runHook(runs, work.resolve("hook-home"), work.resolve("keys"), stdin, PROCESS_SECONDS,
                    jar("ledger.hook.jar"), arguments);
        } catch (IOException failure) {
            throw new IllegalStateException("the process of the hook could not be run", failure);
        }
    }

    private static String succeeded(JavaProcess.Result result) {
        assertThat(result.exit()).as(result.streams()).isZero();
        return result.out();
    }

    private Map<String, String> appEnvironment() {
        Map<String, String> environment = new LinkedHashMap<>();
        database.appPassword().ifPresent(password -> environment.put("LEDGER_JDBC_PASSWORD", password));
        return environment;
    }

    /** The arguments of the rendered service definition with the built jar in the place of the installed one. */
    private List<String> serverArguments(boolean admin, String jarProperty) throws IOException {
        List<String> arguments = new ArrayList<>(instance.serverArguments(admin));
        arguments.set(arguments.indexOf("-jar") + 1, jar(jarProperty).toString());
        arguments.add("--ledger.jdbc.pool-size=2");
        arguments.addAll(instance.attachmentArguments());
        return arguments;
    }

    private static void awaitHealthy(Process process, int port, Path log) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/healthz"))
                .timeout(Waits.STUCK).build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            boolean healthy = Waits.until(Duration.ofSeconds(PROCESS_SECONDS), () -> {
                assertThat(process.isAlive()).as("the server runs; its log:\n%s", JavaProcess.tail(JavaProcess.text(log))).isTrue();
                try {
                    HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                    return response.statusCode() == 200 && response.body().contains("UP");
                } catch (IOException _) {
                    return false;
                }
            });
            assertThat(healthy).as("the server is healthy; its log:\n%s", JavaProcess.tail(JavaProcess.text(log))).isTrue();
        }
    }

    private static String printedLine(String output, String prefix) {
        return output.lines().filter(line -> line.startsWith(prefix)).findFirst()
                .orElseThrow(() -> new AssertionError("no line " + prefix + " in: " + output)).substring(prefix.length()).strip();
    }

    private static Path jar(String property) {
        return Path.of(System.getProperty(property));
    }
}
