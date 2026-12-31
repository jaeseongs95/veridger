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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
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

/**
 * The installation on a real Windows host: the installer registers the two services, and both answer their health check. It
 * installs services and writes below {@code C:/ProgramData}, so it runs only where the environment says that the host is thrown
 * away afterwards ({@code VERIDGER_DISPOSABLE_HOST=true} on a file system with ACLs), and it needs the WinSW 2.12.0 executable
 * that {@code VERIDGER_WINSW} names.
 */
@VeridgerKind("E2E")
class WindowsInstallSystemTest {

    private static final int INSTALL_SECONDS = 600;
    private static final String NAME = "vsinstall";
    /** The line of {@code install.cmd} that lists the digests of the WinSW 2.12.0 executables that it accepts. */
    private static final Pattern ACCEPTED_WINSW = Pattern.compile("(?m)^for %%H in \\(([0-9a-f ]+)\\) do if /i \"%VI_ACTUAL%\"");
    /** The line of an installer that shows a new token once. */
    private static final Pattern SHOWN_TOKEN = Pattern.compile("(?m)(shown only now[^:\\r\\n]*: ).*");
    private static final int LOG_LINES = 100;

    @TempDir
    Path work;

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-NEWHF1")
    @Test
    @DisplayName("a new installation on Windows starts both services as LocalService, and both answer their health check")
    void aNewInstallationStartsBothServices() throws Exception {
        assumeTrue("true".equals(System.getenv("VERIDGER_DISPOSABLE_HOST"))
                && !FileSystems.getDefault().supportedFileAttributeViews().contains("posix"),
                "installs services: only on a Windows host that is thrown away");
        TestDatabaseSettings database = TestDatabaseSettings.fromSystemProperties();
        String schema = TestDatabase.shared().reserveSchemaName();
        Path home = Path.of("C:/ProgramData").resolve(NAME);
        assertThat(home).as("no earlier installation is in the way").doesNotExist();
        Path jars = Files.createDirectories(work.resolve("jars"));
        Map<String, String> released = Map.of("ledger.cli.jar", "ledger-cli.jar", "ledger.server-tool.jar",
                "ledger-server-tool.jar", "ledger.mcp.jar", "ledger-mcp-server.jar", "ledger.admin.jar", "ledger-admin-web.jar",
                "ledger.test.postgres-jar", "postgresql.jar");
        for (Map.Entry<String, String> jar : released.entrySet()) {
            Files.copy(Path.of(System.getProperty(jar.getKey())), jars.resolve(jar.getValue()),
                    StandardCopyOption.REPLACE_EXISTING);
        }
        int mcpPort = LoopbackPorts.next();
        int adminPort = LoopbackPorts.next();
        List<String> arguments = new ArrayList<>(List.of("install", "--platform=windows", "--name=" + NAME,
                "--jars=" + slash(jars), "--winsw=" + slash(winsw()), "--driver-jar=" + slash(jars.resolve("postgresql.jar")),
                "--driver-class=org.postgresql.Driver", "--java=" + slash(JavaProcess.java()), "--jdbc-url=" + database.url(),
                "--app-account=" + database.appUser(), "--owner-account=" + database.user(), "--schema=" + schema,
                "--mcp-port=" + mcpPort, "--admin-port=" + adminPort, "--stdin", "--non-interactive"));
        String passwords = database.appPassword().orElseThrow() + "\n" + database.ownerPassword().orElseThrow() + "\n";
        try {
            JavaProcess.Result installed = JavaProcess.run(Files.createDirectories(work.resolve("runs")), Map.of(), passwords,
                    INSTALL_SECONDS, jars.resolve("ledger-server-tool.jar"), arguments.toArray(String[]::new));
            // the output goes to a public log: the tokens that the installer shows once are hidden
            assertThat(installed.exit())
                    .as(() -> SHOWN_TOKEN.matcher(installed.streams()).replaceAll("$1(hidden)") + serviceLogs(home)).isZero();

            for (int port : List.of(mcpPort, adminPort)) {
                HttpResponse<String> answer = HttpClient.newHttpClient().send(HttpRequest
                        .newBuilder(URI.create("http://127.0.0.1:" + port + "/healthz")).timeout(Duration.ofSeconds(60)).build(),
                        HttpResponse.BodyHandlers.ofString());
                assertThat(answer.body()).as("the service on %s", port).contains("UP");
            }
        } finally {
            remove(home);
            new OwnerDatabase(database).dropSchemaIfExists(schema);
        }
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

    /** Why a service does not answer: the end of what it and its wrapper wrote. */
    private static String serviceLogs(Path home) {
        StringBuilder found = new StringBuilder();
        try (Stream<Path> logs = Files.list(home.resolve("logs"))) {
            for (Path log : logs.toList()) {
                List<String> lines = Files.readAllLines(log, StandardCharsets.ISO_8859_1);
                found.append("\n==== ").append(log).append('\n')
                        .append(String.join("\n", lines.subList(Math.max(0, lines.size() - LOG_LINES), lines.size())));
            }
        } catch (IOException unreadable) {
            found.append("\nno service log: ").append(unreadable);
        }
        return found.toString();
    }

    private static void remove(Path home) throws IOException, InterruptedException {
        for (String service : List.of(NAME, NAME + "-admin")) {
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

    private static boolean delete(Path folder) {
        try {
            FolderTree.delete(folder);
            return true;
        } catch (IOException held) {
            return false;
        }
    }

    private static void tool(String... command) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        process.getInputStream().readAllBytes();
        assertThat(process.waitFor(INSTALL_SECONDS, TimeUnit.SECONDS)).as("%s ended", command[0]).isTrue();
    }

    private static String slash(Path path) {
        return path.toString().replace('\\', '/');
    }
}
