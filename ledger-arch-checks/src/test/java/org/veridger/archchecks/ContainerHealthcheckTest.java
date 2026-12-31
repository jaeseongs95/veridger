// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.HostShells;

/**
 * The health check of the container image, for each component that the image runs. The script runs in the Bash of this host, with a
 * server of this test at a port of its own in the place of each default port.
 */
@VeridgerKind("UNIT")
class ContainerHealthcheckTest {

    private static final String PROC_DIR = "PROC_DIR=\"/proc\"";

    /** What the servers were asked. */
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private final HttpServer mcp = server("mcp");
    private final HttpServer admin = server("admin");
    /** The status that both servers answer. */
    private volatile int answer;

    @TempDir
    private Path work;

    ContainerHealthcheckTest() throws IOException {
        // the servers start with the fields above
    }

    /** Puts a process of the container that runs the JAR of the component into the folder that the check reads. */
    private void running(int process, String component, String... arguments) throws IOException {
        Path folder = Files.createDirectories(work.resolve("proc").resolve(String.valueOf(process)));
        Files.writeString(folder.resolve("cmdline"), "java\0-jar\0/opt/veridger/lib/ledger-" + component + ".jar\0"
                + String.join("", Stream.of(arguments).map(argument -> argument + "\0").toList()));
    }

    /** What was asked of the servers, what the check printed, and whether the component is healthy. */
    private record Outcome(List<String> asked, String output, boolean healthy) {}

    private HttpServer server(String name) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/", exchange -> {
            asked.add(name + " " + exchange.getRequestMethod() + " " + exchange.getRequestURI());
            exchange.sendResponseHeaders(answer, -1);
            exchange.close();
        });
        server.start();
        return server;
    }

    @AfterEach
    void stopTheServers() {
        mcp.stop(0);
        admin.stop(0);
    }

    private Outcome check(int status, Map<String, String> environment) throws IOException, InterruptedException {
        answer = status;
        Path shell = HostShells.findBash().orElse(null);
        Assumptions.assumeTrue(shell != null, "no Bash on this host");
        String script = Files.readString(BuildScriptRulesTest.repoRoot().resolve("deploy/docker/healthcheck.sh"));
        assertThat(script).contains(PROC_DIR, "{SERVER_PORT:-8765}", "{SERVER_PORT:-8865}");
        // the whole default is replaced: the port that the system gave one server may hold the digits of the other default
        Files.writeString(work.resolve("healthcheck.sh"), script.replace(PROC_DIR, "PROC_DIR=\"./proc\"")
                .replace("{SERVER_PORT:-8765}", "{SERVER_PORT:-" + mcp.getAddress().getPort() + "}")
                .replace("{SERVER_PORT:-8865}", "{SERVER_PORT:-" + admin.getAddress().getPort() + "}"));
        ProcessBuilder builder = new ProcessBuilder(shell.toString(), "healthcheck.sh").directory(work.toFile())
                .redirectErrorStream(true);
        ChildEnvironment.remove(builder.environment(), "VERIDGER_COMPONENT", "SERVER_PORT");
        environment.forEach((name, value) -> ChildEnvironment.put(builder.environment(), name, value));
        try (ChildProcesses children = new ChildProcesses()) {
            Process process = children.start(builder);
            process.getOutputStream().close();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return new Outcome(List.copyOf(asked), output, process.waitFor() == 0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7010")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("Without a setting the check asks the MCP server on its default port")
    void theMcpServerIsTheDefault() throws IOException, InterruptedException {
        assertThat(check(200, Map.of())).isEqualTo(new Outcome(List.of("mcp GET /healthz"), "", true));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7011")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("The admin web is asked on its default port, and the check fails when it answers that it is not healthy")
    void theAdminWebThatIsDownIsUnhealthy() throws IOException, InterruptedException {
        assertThat(check(503, Map.of("VERIDGER_COMPONENT", "admin-web")))
                .isEqualTo(new Outcome(List.of("admin GET /healthz"), "", false));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7012")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("SERVER_PORT names the port that the check asks, and a port where no server listens is unhealthy")
    void thePortOfTheServerIsAsked() throws IOException, InterruptedException {
        Map<String, String> environment = Map.of("VERIDGER_COMPONENT", "admin-web",
                "SERVER_PORT", String.valueOf(mcp.getAddress().getPort()));
        assertThat(check(200, environment)).isEqualTo(new Outcome(List.of("mcp GET /healthz"), "", true));

        asked.clear();
        // bound and not listening: nobody answers there, and no server of another test can take the port meanwhile
        try (Socket held = new Socket()) {
            held.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
            Outcome nobody = check(200, Map.of("VERIDGER_COMPONENT", "admin-web",
                    "SERVER_PORT", String.valueOf(held.getLocalPort())));
            assertThat(nobody.healthy()).isFalse();
            assertThat(nobody.asked()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7013")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("The CLI and the server tool are healthy, and no server is asked")
    void theCliIsHealthy() throws IOException, InterruptedException {
        assertThat(check(503, Map.of("VERIDGER_COMPONENT", "cli"))).isEqualTo(new Outcome(List.of(), "", true));
        assertThat(check(503, Map.of("VERIDGER_COMPONENT", "server-tool"))).isEqualTo(new Outcome(List.of(), "", true));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7014")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("An unknown component is unhealthy, and no server is asked")
    void anUnknownComponentIsUnhealthy() throws IOException, InterruptedException {
        assertThat(check(200, Map.of("VERIDGER_COMPONENT", "other"))).isEqualTo(new Outcome(List.of(), "", false));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7015")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("The component that runs is checked when the argument of the entry point chose another one than the variable")
    void theRunningComponentIsChecked() throws IOException, InterruptedException {
        running(1, "admin-web");
        running(7, "server-tool");
        assertThat(check(200, Map.of("VERIDGER_COMPONENT", "mcp-server")))
                .isEqualTo(new Outcome(List.of("admin GET /healthz"), "", true));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8757")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("A component that runs from its extracted copy in the image is found and checked")
    void theExtractedComponentIsChecked() throws IOException, InterruptedException {
        Path folder = Files.createDirectories(work.resolve("proc").resolve("1"));
        Files.writeString(folder.resolve("cmdline"), "java\0-jar\0/opt/veridger/lib/run/admin-web/ledger-admin-web.jar\0");

        assertThat(check(200, Map.of("VERIDGER_COMPONENT", "mcp-server")))
                .isEqualTo(new Outcome(List.of("admin GET /healthz"), "", true));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7016")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("The CLI is healthy also when only the argument of the entry point chose it")
    void theRunningCliIsHealthy() throws IOException, InterruptedException {
        running(1, "cli");
        assertThat(check(503, Map.of())).isEqualTo(new Outcome(List.of(), "", true));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8048")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("Only the status 200 is healthy, with or without a reason, and no status that starts like it")
    void onlyTheStatus200IsHealthy() throws IOException, InterruptedException {
        for (Map.Entry<String, Boolean> answered : Map.of("HTTP/1.1 200 OK", true, "HTTP/1.1 200 ", true, "HTTP/1.0 200", true,
                "HTTP/1.1 2000 Weird", false, "HTTP/1.1 200X Weird", false, "HTTP/2 200", false, "200 OK", false).entrySet()) {
            try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                Thread answering = Thread.ofPlatform().daemon().start(() -> answerOnce(server, answered.getKey()));
                assertThat(check(200, Map.of("SERVER_PORT", String.valueOf(server.getLocalPort())))).as(answered.getKey())
                        .isEqualTo(new Outcome(List.of(), "", answered.getValue()));
                answering.join();
            }
        }
    }

    /** Reads one request to its end and answers with this status line, which the server of the JDK would not send. */
    private static void answerOnce(ServerSocket server, String statusLine) {
        try (Socket connection = server.accept()) {
            BufferedReader request = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8));
            String line = request.readLine();
            while (line != null && !line.isEmpty()) {
                line = request.readLine();
            }
            connection.getOutputStream().write((statusLine + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8049")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("The arguments of a command name no component, whatever JAR they hold")
    void theArgumentsOfACommandNameNoComponent() throws IOException, InterruptedException {
        running(1, "cli", "--note=/ledger-mcp-server.jar", "/opt/veridger/lib/ledger-mcp-server.jar", "-jar",
                "/opt/veridger/lib/ledger-admin-web.jar");
        assertThat(check(503, Map.of())).isEqualTo(new Outcome(List.of(), "", true));
    }
}
