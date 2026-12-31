// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.stream.Collectors;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.Waits;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestDatabaseSettings;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The installation on a real Windows host: the installer registers the two services under an account of its own each, and both
 * run, take an attachment and keep the secrets of the other one away; an installation that ran as LocalService is changed to
 * that. It installs services and writes below {@code C:/ProgramData}, so it runs only where the environment says that the host
 * is thrown away afterwards ({@code VERIDGER_DISPOSABLE_HOST=true} on a file system with ACLs), and it needs the WinSW 2.12.0
 * executable that {@code VERIDGER_WINSW} names. On such a host nothing that is missing skips it.
 */
@VeridgerKind("E2E")
class ServiceAccountSystemTest {

    private static final String LOCAL_SERVICE = "NT AUTHORITY\\LocalService";
    private static final int INSTALL_SECONDS = 600;
    /** The line of {@code install.cmd} that lists the digests of the WinSW 2.12.0 executables that it accepts. */
    private static final Pattern ACCEPTED_WINSW = Pattern.compile("(?m)^for %%H in \\(([0-9a-f ]+)\\) do if /i \"%VI_ACTUAL%\"");

    /** The line of an installer that shows a new token once. */
    private static final Pattern SHOWN_TOKEN = Pattern.compile("(?m)(shown only now[^:\\r\\n]*: ).*");
    /** The process of a service in the answer of {@code sc.exe queryex}. */
    private static final Pattern SERVICE_PROCESS = Pattern.compile("PID\\s*:\\s*([1-9]\\d*)");
    /** What says how a service starts and what it wrote. */
    private static final Pattern DIAGNOSTIC = Pattern.compile(".*\\.(args|xml|log)");
    private static final int DIAGNOSTIC_LINES = 150;

    /**
     * Prints the owner of a folder. The MCP server closes the folder of its signing keys to everybody else, administrators
     * included, so it is opened as a backup opens it, which gives the right to read the owner with the backup privilege
     * (17). The script has no double quote, which would not reach PowerShell.
     */
    private static final String OWNER_OF_A_CLOSED_FOLDER = String.join("; ",
            "$n = Add-Type -PassThru -Name N -Namespace W -MemberDefinition ("
                    + "'[DllImport({0}ntdll.dll{0})] public static extern int RtlAdjustPrivilege(int p, bool e, bool t, out bool w);"
                    + " [DllImport({0}kernel32.dll{0}, CharSet=CharSet.Unicode)] public static extern Microsoft.Win32.SafeHandles"
                    + ".SafeFileHandle CreateFileW(string n, uint a, uint s, System.IntPtr p, uint d, uint f, System.IntPtr t);"
                    + " [DllImport({0}advapi32.dll{0})] public static extern int GetSecurityInfo(System.Runtime.InteropServices"
                    + ".SafeHandle h, int k, int i, out System.IntPtr o, System.IntPtr g, System.IntPtr d, System.IntPtr s,"
                    + " out System.IntPtr sd);' -f [char]34)",
            "$was = $false",
            "[void]$n::RtlAdjustPrivilege(17, $true, $false, [ref]$was)",
            "$h = $n::CreateFileW('%s', 0x20000, 7, 0, 3, 0x02000000, 0)",
            "$o = [IntPtr]::Zero",
            "$sd = [IntPtr]::Zero",
            "[void]$n::GetSecurityInfo($h, 1, 1, [ref]$o, 0, 0, 0, [ref]$sd)",
            "(New-Object System.Security.Principal.SecurityIdentifier($o)).Translate([System.Security.Principal.NTAccount]).Value");

    private final JsonMapper mapper = JsonMapper.builder().build();

    @TempDir
    Path work;

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0127")
    @Test
    @DisplayName("a new installation runs each service under its virtual account: both are healthy, an attachment is stored, and "
            + "neither account can read the secrets of the other")
    void aNewInstallationRunsEachServiceUnderItsOwnAccount() throws Exception {
        requireDisposableWindowsHost();
        try (Installation installation = new Installation("vsanew")) {
            installation.install(null);

            installation.assertSeparatedAndWorking();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0128")
    @Test
    @DisplayName("an installation that runs as LocalService keeps it on a run without the option, which also succeeds while a "
            + "service fails and is started again, and is changed to virtual accounts with it")
    void anInstallationOfLocalServiceIsChangedToVirtualAccounts() throws Exception {
        requireDisposableWindowsHost();
        try (Installation installation = new Installation("vsaold")) {
            installation.install(LOCAL_SERVICE);
            String kept = installation.installWhileServicesAreStartedAgain();
            assertThat(kept).contains("--service-account=virtual");
            installation.assertServicesRunAs(LOCAL_SERVICE, LOCAL_SERVICE);

            installation.install("virtual");

            installation.assertSeparatedAndWorking();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0137")
    @Test
    @DisplayName("an installation that runs as LocalService with OAuth on is changed to virtual accounts: the MCP server takes "
            + "the folder of its signing keys over and both services are healthy")
    void anInstallationWithOAuthIsChangedToVirtualAccounts() throws Exception {
        requireDisposableWindowsHost();
        try (Installation installation = new Installation("vsaoauth")) {
            installation.install(LOCAL_SERVICE);
            installation.turnOAuthOn();

            installation.install("virtual");

            installation.assertSeparatedAndWorking();
            installation.assertSigningKeysBelongToTheMcpServer();
        }
    }

    /**
     * The update itself downloads a signed release, which a test cannot make. What the update does with the installation after
     * the swap is run instead: the code of the installed updater, as a task of the scheduler under SYSTEM, the account that the
     * updater's task runs as.
     */
    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0138")
    @Test
    @DisplayName("after an update the account of the updater (SYSTEM) makes the AOT caches from the secrets that it can read, "
            + "and both services start with them")
    void theUpdaterMakesTheCachesThatTheServicesStartWith() throws Exception {
        requireDisposableWindowsHost();
        try (Installation installation = new Installation("vsaupd")) {
            installation.install(null);

            installation.makeCachesAsTheUpdater();

            installation.assertSeparatedAndWorking();
        }
    }

    private static void requireDisposableWindowsHost() {
        assumeTrue("true".equals(System.getenv("VERIDGER_DISPOSABLE_HOST"))
                && !FileSystems.getDefault().supportedFileAttributeViews().contains("posix"),
                "installs services: only on a Windows host that is thrown away");
    }

    private static Path winsw() throws IOException, NoSuchAlgorithmException {
        String named = System.getenv("VERIDGER_WINSW");
        assertThat(named).as("VERIDGER_WINSW names the WinSW 2.12.0 executable on a disposable host").isNotBlank();
        Path winsw = Path.of(named);
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(winsw)));
        Matcher accepted = ACCEPTED_WINSW.matcher(Files.readString(Path.of(System.getProperty("ledger.test.installer"))));
        assertThat(accepted.find()).as("install.cmd lists the digests of WinSW").isTrue();
        assertThat(accepted.group(1).split(" ")).as("the SHA-256 of %s", winsw).contains(digest);
        return winsw;
    }

    private static String slash(Path path) {
        return path.toString().replace('\\', '/');
    }

    /** Runs a tool of Windows to its end and returns what it printed. */
    private static String tool(String... command) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String printed = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(Waits.STUCK.toSeconds(), TimeUnit.SECONDS)).as("%s ended", command[0]).isTrue();
        return printed;
    }

    /** One installation by the installer, removed again with its services, its home and its schema. */
    private final class Installation implements AutoCloseable {

        private final String name;
        private final Path home;
        private final Path etc;
        private final Path runs;
        private final Path jars;
        private final Path winsw;
        private final Path driver;
        private final TestDatabaseSettings database = TestDatabaseSettings.fromSystemProperties();
        private final String schema = TestDatabase.shared().reserveSchemaName();
        private final int mcpPort = LoopbackPorts.next();
        private final int adminPort = LoopbackPorts.next();

        Installation(String name) throws IOException, NoSuchAlgorithmException {
            this.name = name;
            home = Path.of("C:/ProgramData").resolve(name);
            etc = home.resolve("etc");
            assertThat(home).as("no earlier installation is in the way").doesNotExist();
            runs = Files.createDirectories(work.resolve("runs"));
            jars = Files.createDirectories(work.resolve("jars"));
            Map<String, String> released = Map.of("ledger.cli.jar", "ledger-cli.jar", "ledger.server-tool.jar",
                    "ledger-server-tool.jar", "ledger.mcp.jar", "ledger-mcp-server.jar", "ledger.admin.jar",
                    "ledger-admin-web.jar", "ledger.test.postgres-jar", "postgresql.jar");
            for (Map.Entry<String, String> jar : released.entrySet()) {
                Files.copy(Path.of(System.getProperty(jar.getKey())), jars.resolve(jar.getValue()),
                        StandardCopyOption.REPLACE_EXISTING);
            }
            winsw = winsw();
            driver = jars.resolve("postgresql.jar");
        }

        /** Runs the installer, with {@code --service-account} where one is given, and returns what it printed. */
        String install(String account) throws IOException {
            List<String> arguments = new ArrayList<>(List.of("install", "--platform=windows", "--name=" + name,
                    "--jars=" + slash(jars), "--winsw=" + slash(winsw), "--driver-jar=" + slash(driver),
                    "--driver-class=org.postgresql.Driver", "--java=" + slash(JavaProcess.java()),
                    "--jdbc-url=" + database.url(), "--app-account=" + database.appUser(),
                    "--owner-account=" + database.user(), "--schema=" + schema, "--mcp-port=" + mcpPort,
                    "--admin-port=" + adminPort, "--stdin", "--non-interactive"));
            if (account != null) {
                arguments.add("--service-account=" + account);
            }
            // a line each for what is asked: the password of the application account only while it is not stored, then the owner's
            String passwords = (Files.exists(etc.resolve("secrets/common/ledger.jdbc.password"))
                    ? "" : database.appPassword().orElseThrow() + "\n") + database.ownerPassword().orElseThrow() + "\n";
            long began = System.nanoTime();
            JavaProcess.Result installed = JavaProcess.run(runs, Map.of(), passwords, INSTALL_SECONDS,
                    jars.resolve("ledger-server-tool.jar"), arguments.toArray(String[]::new));
            // diagnostic only: nothing but the lines of the steps, which hold no value of the settings
            Files.writeString(Path.of(System.getenv("RUNNER_TEMP"), "install-times.txt"), name + " " + account + " exit "
                    + installed.exit() + " total " + (System.nanoTime() - began) / 1_000_000_000L + " s\n"
                    + installed.out().lines().filter(line -> line.startsWith("install:")).collect(Collectors.joining("\n"))
                    + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            assertThat(installed.exit()).as(() -> withoutSecrets(installed.streams()) + diagnostics()).isZero();
            return installed.out();
        }

        /**
         * Runs the installer as over an installation whose MCP server fails: the process of its service is ended, so Windows
         * has a restart of it due. That restart comes after some seconds; so that a start falls into the run for certain,
         * both services are also started again and again, as a due restart starts them, until Windows refuses because the
         * service is disabled. Returns what the installer printed.
         */
        String installWhileServicesAreStartedAgain() throws Exception {
            Matcher process = SERVICE_PROCESS.matcher(tool("sc.exe", "queryex", name));
            assertThat(process.find()).isTrue();
            tool("taskkill.exe", "/f", "/t", "/pid", process.group(1));
            AtomicBoolean installing = new AtomicBoolean(true);
            Set<String> refused = ConcurrentHashMap.newKeySet();
            try (ExecutorService starter = Executors.newSingleThreadExecutor()) {
                Future<?> started = starter.submit(() -> Waits.until(Duration.ofSeconds(INSTALL_SECONDS), () -> {
                    for (String service : List.of(name, name + "-admin")) {
                        // nothing more is asked of a refused one: an open handle would delay its new registration
                        if (!refused.contains(service) && tool("sc.exe", "start", service).contains(" 1058")) {
                            refused.add(service);
                        }
                    }
                    return !installing.get();
                }));
                try {
                    String printed = install(null);
                    assertThat(refused).as("the services that could not be started during the run")
                            .containsExactlyInAnyOrder(name, name + "-admin");
                    for (String service : refused) {
                        assertThat(tool("sc.exe", "qc", service)).contains("AUTO_START");
                    }
                    return printed;
                } finally {
                    installing.set(false);
                    started.get(Waits.STUCK.toSeconds(), TimeUnit.SECONDS);
                }
            }
        }

        /** What a failed test prints goes to a public log: the tokens that an installer shows once are hidden. */
        private String withoutSecrets(String printed) {
            String shown = SHOWN_TOKEN.matcher(printed).replaceAll("$1(hidden)");
            for (String password : List.of(database.appPassword().orElseThrow(), database.ownerPassword().orElseThrow())) {
                shown = shown.replace(password, "(hidden)");
            }
            return shown;
        }

        /** Why a service does not answer: its state, what starts it, and the end of what it and the host wrote. */
        private String diagnostics() {
            StringBuilder found = new StringBuilder();
            try {
                for (String service : List.of(name, name + "-admin")) {
                    found.append(tool("sc.exe", "queryex", service)).append(tool("sc.exe", "qc", service));
                }
                Path lib = home.resolve("lib");
                for (Path folder : List.of(lib, lib.resolve("run"), home.resolve("logs"))) {
                    if (!Files.isDirectory(folder)) {
                        continue;
                    }
                    try (Stream<Path> files = Files.list(folder)) {
                        for (Path file : files.filter(file -> DIAGNOSTIC.matcher(file.getFileName().toString()).matches())
                                .sorted().toList()) {
                            found.append("\n==== ").append(file).append('\n').append(end(file));
                        }
                    }
                }
                found.append("\n==== events of the service control manager and of Java\n").append(tool("powershell.exe",
                        "-NoProfile", "-Command", "Get-WinEvent -FilterHashtable @{LogName='System','Application'; "
                                + "StartTime=(Get-Date).AddMinutes(-10); Level=1,2,3} -ErrorAction SilentlyContinue | "
                                + "Where-Object { $_.Message -match '" + name + "|java' } | Select-Object -First 20 | "
                                + "Format-List TimeCreated, ProviderName, Id, Message | Out-String -Width 200"));
            } catch (IOException unreadable) {
                found.append("\nthe diagnostics stopped: ").append(unreadable);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return withoutSecrets(found.toString());
        }

        private String end(Path file) throws IOException {
            List<String> lines = Files.readAllLines(file, StandardCharsets.ISO_8859_1);
            return String.join("\n", lines.subList(Math.max(0, lines.size() - DIAGNOSTIC_LINES), lines.size()));
        }

        void assertServicesRunAs(String mcp, String admin) throws IOException, InterruptedException {
            for (Map.Entry<String, String> service : Map.of(name, mcp, name + "-admin", admin).entrySet()) {
                assertThat(tool("sc.exe", "qc", service.getKey())).containsIgnoringCase(service.getValue());
                assertThat(tool("sc.exe", "query", service.getKey())).contains("RUNNING");
            }
        }

        void assertSeparatedAndWorking() throws Exception {
            String mcpAccount = "NT SERVICE\\" + name;
            String adminAccount = mcpAccount + "-admin";
            assertServicesRunAs(mcpAccount, adminAccount);
            // the MCP server answers only with the database, which it reaches through the registered driver
            assertHealthy(mcpPort);
            assertHealthy(adminPort);
            storeAnAttachment();
            assertThat(allowed(etc.resolve("secrets/admin/ledger.admin.token")))
                    .anyMatch(adminAccount::equalsIgnoreCase).noneMatch(mcpAccount::equalsIgnoreCase)
                    .noneMatch(LOCAL_SERVICE::equalsIgnoreCase);
            assertThat(allowed(etc.resolve("secrets/mcp/ledger.mcp.token")))
                    .anyMatch(mcpAccount::equalsIgnoreCase).noneMatch(adminAccount::equalsIgnoreCase)
                    .noneMatch(LOCAL_SERVICE::equalsIgnoreCase);
            assertThat(allowed(etc.resolve("driver-state/jdbc-driver.yaml"))).anyMatch(mcpAccount::equalsIgnoreCase);
            // the installer made a cache for every program while the services ran: they use it from their next start on
            for (String program : List.of("mcp", "admin", "server-tool")) {
                Path arguments = home.resolve("lib/run/" + program + ".args");
                assertThat(Files.readString(arguments, StandardCharsets.ISO_8859_1)).contains("-XX:AOTCache=");
                assertThat(allowed(arguments)).anyMatch(mcpAccount::equalsIgnoreCase).anyMatch(adminAccount::equalsIgnoreCase);
            }
            tool("powershell.exe", "-NoProfile", "-Command", "Restart-Service -Force -Name " + name + "," + name + "-admin");
            assertServicesRunAs(mcpAccount, adminAccount);
            awaitHealthy(mcpPort);
            awaitHealthy(adminPort);
            // the JVM stops here when the cache cannot be used
            assertThat(tool(JavaProcess.java().toString(), "-XX:AOTMode=on",
                    "@" + home.resolve("lib/run/server-tool.args"), "--help")).contains("install");
        }

        /**
         * Turns OAuth on as the owner does, in a document of its own below what the installer wrote, and restarts both
         * services: the MCP server makes the folder of its signing keys and the first key.
         */
        void turnOAuthOn() throws Exception {
            String settings = String.join("\n", "", "---", "ledger:", "  mcp:", "    oauth:", "      enabled: true",
                    "      public-url: http://127.0.0.1:" + mcpPort + "/mcp",
                    "      authorization-url: http://127.0.0.1:" + adminPort + "/oauth/authorize",
                    "      key-directory: " + slash(signingKeys()), "");
            Files.writeString(etc.resolve("local.yaml"), settings, StandardOpenOption.APPEND);
            tool("powershell.exe", "-NoProfile", "-Command", "Restart-Service -Force -Name " + name + "," + name + "-admin");
            awaitHealthy(mcpPort);
            awaitHealthy(adminPort);
        }

        void assertSigningKeysBelongToTheMcpServer() throws IOException, InterruptedException {
            assertThat(tool("powershell.exe", "-NoProfile", "-Command",
                    OWNER_OF_A_CLOSED_FOLDER.formatted(signingKeys().toString().replace("'", "''"))).strip())
                    .isEqualToIgnoringCase("NT SERVICE\\" + name);
        }

        /**
         * The steps of an update on the argument files, under the account of the updater: back to the installed JARs, then new
         * caches. The classes are those of the installed program.
         */
        void makeCachesAsTheUpdater() throws Exception {
            Path lib = home.resolve("lib");
            Path program;
            try (Stream<Path> builds = Files.list(lib.resolve("run/server-tool"))) {
                program = builds.findFirst().orElseThrow();
            }
            // as after an update, which brings other JARs: no earlier cache serves, so this account trains all three
            try (Stream<Path> files = Files.walk(lib.resolve("run"))) {
                for (Path cache : files.filter(file -> file.endsWith("app.aot")).toList()) {
                    Files.delete(cache);
                }
            }
            Path source = Files.writeString(work.resolve("UpdaterCaches.java"), """
                    import java.nio.file.Path;
                    import org.veridger.servertool.deploy.AotStart;
                    import org.veridger.servertool.deploy.HostCommandThreads;
                    import org.veridger.servertool.deploy.SystemHostCommands;

                    class UpdaterCaches {
                        public static void main(String[] args) throws Exception {
                            AotStart.reset(Path.of(args[0]));
                            var commands = new SystemHostCommands(new HostCommandThreads().hostCommandExecutor());
                            var incomplete = AotStart.build(commands, Path.of(args[0]), Path.of(args[1]), args[2]);
                            System.out.println("user " + System.getProperty("user.name") + ", without a cache " + incomplete);
                            System.exit(incomplete.isEmpty() ? 0 : 1);
                        }
                    }
                    """);
            Path printed = work.resolve("updater-caches.out");
            Path exit = work.resolve("updater-caches.exit");
            Path script = Files.writeString(work.resolve("updater-caches.cmd"), "@\"" + JavaProcess.java()
                    + "\" --class-path \"" + program.resolve("ledger-server-tool.jar") + "\" \"" + source + "\" \""
                    + slash(lib) + "\" \"" + slash(etc) + "\" \"" + slash(JavaProcess.java()) + "\" > \"" + printed
                    + "\" 2>&1\r\n"
                    // the redirection first: a digit just before it would be read as the number of a stream
                    + "@> \"" + exit + "\" echo %errorlevel%\r\n");
            String task = name + "-caches";
            try {
                tool("schtasks.exe", "/create", "/f", "/tn", task, "/ru", "SYSTEM", "/sc", "once", "/st", "00:00", "/tr",
                        "\"" + script + "\"");
                tool("schtasks.exe", "/run", "/tn", task);
                assertThat(Waits.until(Duration.ofSeconds(INSTALL_SECONDS),
                        () -> Files.isRegularFile(exit) && !read(exit).isBlank())).as("the task %s ended", task).isTrue();
            } finally {
                tool("schtasks.exe", "/delete", "/f", "/tn", task);
            }
            assertThat(read(exit).strip()).as("%s", read(printed)).isEqualTo("0");
        }

        private String read(Path file) {
            try {
                return Files.readString(file, StandardCharsets.ISO_8859_1);
            } catch (IOException held) {
                return "";
            }
        }

        /** Below the data folder, which the MCP server may write to. */
        private Path signingKeys() {
            return home.resolve("data/oauth-keys");
        }

        private List<String> allowed(Path file) throws IOException {
            AclFileAttributeView view = Files.getFileAttributeView(file, AclFileAttributeView.class);
            return view.getAcl().stream().filter(entry -> entry.type() == AclEntryType.ALLOW)
                    .map(AclEntry::principal).map(principal -> principal.getName()).toList();
        }

        private void awaitHealthy(int port) throws Exception {
            assertThat(Waits.until(Waits.STUCK, () -> {
                try {
                    assertHealthy(port);
                    return true;
                } catch (IOException | AssertionError _) {
                    return false;
                }
            })).as(() -> "the server on " + port + " is healthy after the restart" + diagnostics()).isTrue();
        }

        private void assertHealthy(int port) throws Exception {
            try (HttpClient http = HttpClient.newHttpClient()) {
                HttpResponse<String> response = http.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/healthz")).timeout(Waits.STUCK).build(),
                        HttpResponse.BodyHandlers.ofString());
                assertThat(response.body()).contains("UP");
            }
        }

        /** The hook of this PC signs an upload of a session with a grant; the MCP server writes the file and its key is read. */
        private void storeAnAttachment() throws Exception {
            String project = "vsa" + UUID.randomUUID().toString().substring(0, 8);
            String session = "vsa" + UUID.randomUUID().toString().substring(0, 8);
            cli("project-add", project, "VSA" + project.substring(3).toUpperCase(Locale.ROOT), "Accounts");
            cli("grant", "claude:" + session, project, "deliverable_create", "read");
            hook("", "start");
            String printed = hook("", "host-key", "ledger");
            cli("host-key-register", "account-" + session, line(printed, "public-key: "), line(printed, "fingerprint: "));
            String event = mapper.writeValueAsString(Map.of("tool_name", "mcp__ledger__artifact_begin", "session_id", session,
                    "tool_input", Map.of("operationKey", UUID.randomUUID().toString(), "files", List.of(
                            Map.of("fileName", "note.txt", "mediaType", "text/plain", "text", "stored by " + name)))));
            JsonNode signed = mapper.readTree(hook(event, "claude")).path("hookSpecificOutput").path("updatedInput");
            String token = Files.readString(etc.resolve("secrets/mcp/ledger.mcp.token")).strip();
            try (McpConnection mcp = McpConnection.open(URI.create("http://127.0.0.1:" + mcpPort + "/mcp"), token)) {
                JsonNode answer = mcp.envelope("artifact_begin", signed);
                assertThat(answer.path("ok").asBoolean()).as("%s", answer).isTrue();
                assertThat(answer.path("data").path("sealed").asBoolean()).isTrue();
            }
        }

        private void cli(String... arguments) throws IOException {
            List<String> all = new ArrayList<>(List.of(arguments));
            all.add("--ledger.secrets.home=" + slash(etc));
            JavaProcess.Result result = JavaProcess.runCli(runs, work.resolve("hook-home"), work.resolve("keys"), Map.of(),
                    null, INSTALL_SECONDS, home.resolve("lib").resolve("ledger-cli.jar"), all.toArray(String[]::new));
            assertThat(result.exit()).as(result.streams()).isZero();
        }

        private String hook(String stdin, String... arguments) throws IOException {
            JavaProcess.Result result = JavaProcess.runHook(runs, work.resolve("hook-home"), work.resolve("keys"), stdin,
                    INSTALL_SECONDS, Path.of(System.getProperty("ledger.hook.jar")), arguments);
            assertThat(result.exit()).as(result.streams()).isZero();
            return result.out();
        }

        private String line(String output, String prefix) {
            return output.lines().filter(line -> line.startsWith(prefix)).findFirst().orElseThrow()
                    .substring(prefix.length()).strip();
        }

        @Override
        public void close() throws IOException {
            hook("", "stop");
            try {
                removeServicesAndFiles();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted while the installation was removed", interrupted);
            }
            new OwnerDatabase(database).dropSchemaIfExists(schema);
        }

        private void removeServicesAndFiles() throws IOException, InterruptedException {
            for (String service : List.of(name, name + "-admin")) {
                Path wrapper = home.resolve("lib").resolve(service + ".exe");
                if (Files.exists(wrapper)) {
                    tool(wrapper.toString(), "stop", "/stopwait");
                }
                tool("sc.exe", "delete", service);
            }
            if (Files.exists(home)) {
                // the files that the services made belong to them alone: the administrators take them back first
                tool("takeown.exe", "/f", home.toString(), "/a", "/r", "/d", "y");
                tool("icacls.exe", home.toString(), "/grant", "*S-1-5-32-544:F", "/t", "/c");
                // a service that is gone holds its files a moment longer
                assertThat(Waits.until(Duration.ofSeconds(60), () -> delete(home))).as("%s is removed", home).isTrue();
            }
        }

        private boolean delete(Path folder) {
            try {
                FolderTree.delete(folder);
                return true;
            } catch (IOException held) {
                return false;
            }
        }
    }
}
