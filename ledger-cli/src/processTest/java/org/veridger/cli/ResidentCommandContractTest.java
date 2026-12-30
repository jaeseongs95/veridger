// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.InstalledCli.Run;
import org.veridger.testing.Waits;
import tools.jackson.databind.json.JsonMapper;

/** The command lines that the resident program of the PC runs, as {@code ledger-cli.jar} hands them over. */
@VeridgerKind("CLI")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ResidentCommandContractTest {

    /** A text beyond ASCII that a command line of this machine can hold (ClientCommandProgramTest says why). */
    private static final String BEYOND_ASCII = List.of("결과", "résultat").stream()
            .filter(Charset.forName(System.getProperty("sun.jnu.encoding")).newEncoder()::canEncode).findFirst().orElseThrow();

    private final Path directory;
    private final InstalledCli cli;

    ResidentCommandContractTest(@TempDir Path directory) throws IOException {
        this.directory = directory;
        this.cli = InstalledCli.in(directory);
    }

    /** The program answers {@code stop} before its JVM is gone, and until then the folder of the test cannot be removed. */
    @AfterAll
    void endTheProgram() throws Exception {
        cli.endTheProgram();
        // on Windows a process that ended holds its files a moment longer, so only the files tell when they are free
        Path copies = directory.resolve("home").resolve(".veridger").resolve("resident-runtime");
        Waits.untilOrFail("the copy of the resident program is free", Duration.ofSeconds(30), () -> deletedFiles(copies));
    }

    private static boolean deletedFiles(Path folder) throws IOException {
        try (Stream<Path> paths = Files.walk(folder)) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                Files.deleteIfExists(file);
            }
            return true;
        } catch (IOException inUse) {
            return false;
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-NEWH01")
    @Test
    @DisplayName("the resident program gets the values of a command line as they were given, and two commands that it runs at the same time keep their own folder, arguments and language")
    void commandsKeepTheirOwnValues() throws Exception {
        Path korean = cli.folder();
        Path english = Files.createDirectories(directory.resolve("other folder"));
        // both requests are held until both have come, so the two commands are surely running at once
        CountDownLatch bothCame = new CountDownLatch(2);
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.setExecutor(threads);
            server.createContext("/", exchange -> {
                String id = exchange.getRequestURI().getQuery().replace("ingestId=", "");
                String code = "REFUSED_" + (id.startsWith("1") ? "FIRST" : "SECOND");
                bothCame.countDown();
                try {
                    if (!bothCame.await(60, TimeUnit.SECONDS)) {
                        code = "ALONE";
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                byte[] body = ("{\"code\":\"" + code + "\"}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(400, body.length);
                try (exchange) {
                    exchange.getResponseBody().write(body);
                }
            });
            server.start();
            try {
                // the first command starts the program
                String name = "C:\\Program Files (x86)\\" + BEYOND_ASCII + " a;b,c=d & e|f\\";
                Files.writeString(korean.resolve("data one.txt"), "data");
                Run prepared = cli.run(Map.of(), "attachments-prepare", "data one.txt", "--name=" + name);
                assertThat(prepared.exit()).as(prepared.toString()).isZero();
                assertThat(JsonMapper.shared().readTree(String.join("\n", prepared.out())).get("fileName").asString()).isEqualTo(name);

                staging(korean, "1f5f1d3a-7a64-4a7e-9d53-2f0f6a3f7c11");
                staging(english, "2f5f1d3a-7a64-4a7e-9d53-2f0f6a3f7c11");
                String address = "http://" + server.getAddress().getAddress().getHostAddress() + ":" + server.getAddress().getPort();
                Status first = start(cli, korean, "ko", address);
                Status second = start(new InstalledCli(cli.home(), cli.keys(), english), english, "en", address);

                assertRefused(first, Bundles.KOREAN, address, "REFUSED_FIRST");
                assertRefused(second, Bundles.ENGLISH, address, "REFUSED_SECOND");
            } finally {
                server.stop(0);
            }
        }
    }

    private static void staging(Path folder, String id) throws IOException {
        Files.writeString(folder.resolve("staging.json"), """
                {"ingest_id":"%s","size":1,"sha256":"%s","ticket":"ticket.signature"}
                """.formatted(id, "0".repeat(64)));
    }

    private record Status(Process process, Path out, Path err) {
    }

    /** Starts {@code tests-status} in a folder, in a language, and does not wait for it. */
    private static Status start(InstalledCli cli, Path folder, String language, String address) throws IOException {
        Path out = Files.createTempFile(cli.home(), "out", ".txt");
        Path err = Files.createTempFile(cli.home(), "err", ".txt");
        ProcessBuilder builder = cli.builder(Map.of(), "tests-status", "--staging=staging.json", "--url=" + address);
        builder.command(builder.command().stream()
                .map(word -> word.startsWith("-Duser.language=") ? "-Duser.language=" + language : word)
                .collect(Collectors.toList()));
        assertThat(builder.directory().toPath()).isEqualTo(folder);
        return new Status(builder.redirectOutput(out.toFile()).redirectError(err.toFile()).start(), out, err);
    }

    private static void assertRefused(Status status, Bundles bundle, String address, String code) throws Exception {
        assertThat(status.process().waitFor(120, TimeUnit.SECONDS)).as("the command ends").isTrue();
        assertThat(status.process().exitValue()).isEqualTo(1);
        assertThat(Files.readString(status.out())).isEmpty();
        assertThat(Files.readAllLines(status.err())).containsExactly(
                MessageFormat.format(bundle.load().getProperty("error.ATTACHMENTS_TRANSFER_REFUSED"), address, "400", code));
    }
}
