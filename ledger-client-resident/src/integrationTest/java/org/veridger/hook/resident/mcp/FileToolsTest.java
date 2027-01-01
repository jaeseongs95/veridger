// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Stream;
import org.apache.catalina.connector.ClientAbortException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.AttestationToken;
import org.veridger.attestation.Sha256Hex;
import org.veridger.hook.HookBeans;
import org.veridger.hook.resident.mcp.RunningProgram.Agent;
import org.veridger.hookclient.StateFolder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The file tools at the address of the agents, against a server that gives prepared answers: what of a call goes to the server and
 * what the agent gets. That a file arrives whole is what the system test of the installed product shows; the rules of a transfer and
 * of the files are those of the commands of ledger-cli, whose tests are in ledger-client-commands.
 */
@VeridgerKind("INT")
@ExtendWith(OutputCaptureExtension.class)
@ResourceLock(HookBeans.LOGGING_OF_THE_JVM)
class FileToolsTest {

    private static final String SESSION = "session-of-the-agent";
    private static final String ATTACHMENT = "11111111-2222-3333-4444-555555555555";
    private static final String UPLOAD = "66666666-7777-8888-9999-000000000000";
    private static final String TICKET = "dGlja2V0LW9mLXRoZS10ZXN0.c2lnbmF0dXJl";
    private static final int CHUNK = 262_144;

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Path home;
    private final StateFolder state;
    private final HttpClient http = HttpClient.newHttpClient();
    @AutoClose
    private final RunningProgram program;
    @AutoClose
    private final FakeServer server = FakeServer.ofHttp1();
    private final Agent agent;

    @AfterEach
    void endTheClientOfTheTest() {
        http.shutdownNow();
    }

    FileToolsTest(@TempDir Path home) throws Exception {
        this.home = home.toRealPath();
        state = RunningProgram.state(this.home);
        program = RunningProgram.start(state);
        agent = program.connect(server.address("/mcp"), "the-token-of-the-server");
    }

    @BeforeEach
    void theServerHasNoAnswer() {
        server.answers((_, response) -> response.setStatus(500));
    }

    // ---- the agent ----

    private HttpResponse<String> post(String method, Map<String, Object> params) throws IOException, InterruptedException {
        return http.send(agent.request().header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream").header("Accept-Encoding", "gzip")
                .header(FakeServer.SESSION_HEADER, "mcp-session").POST(BodyPublishers.ofString(mapper.writeValueAsString(
                        Map.of("jsonrpc", "2.0", "id", 7, "method", method, "params", params)))).build(), BodyHandlers.ofString());
    }

    private JsonNode call(String tool, Object arguments) throws IOException, InterruptedException {
        HttpResponse<String> answer = post("tools/call", Map.of("name", tool, "arguments", arguments));
        assertThat(answer.statusCode()).isEqualTo(200);
        JsonNode message = mapper.readTree(answer.body());
        assertThat(message.path("id").asInt()).as("the id of the agent's own request").isEqualTo(7);
        return message.path("result");
    }

    private JsonNode signedCall(String tool, Map<String, Object> arguments) throws IOException, InterruptedException {
        return call(tool, program.signed(SESSION, tool, arguments));
    }

    private static String code(JsonNode result) {
        assertThat(result.path("isError").asBoolean()).isTrue();
        assertThat(result.path("structuredContent").path("ok").asBoolean(true)).isFalse();
        String code = result.path("structuredContent").path("error").path("code").asString();
        assertThat(result.path("content").path(0).path("text").asString()).startsWith(code + ": ");
        return code;
    }

    // ---- the server ----

    /** Answers each tool call with the result for its name, as the server does it: as an event, after one of its own. */
    private void answer(HttpServletResponse response, Function<String, Map<String, Object>> results) throws IOException {
        JsonNode sent = mapper.readTree(server.received().getLast().body());
        response.setContentType("text/event-stream");
        String result = mapper.writeValueAsString(Map.of("jsonrpc", "2.0", "id", sent.path("id"), "result",
                results.apply(sent.path("params").path("name").asString())));
        response.getOutputStream().write(("event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/message\"}\n\n"
                + "event: message\ndata: " + result + "\n\n").getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, Object> done(Map<String, Object> data) {
        return Map.of("isError", false, "content", List.of(), "structuredContent",
                Map.of("schemaVersion", "1.0.0", "ok", true, "data", data));
    }

    private List<JsonNode> calls() {
        return server.received().stream().filter(request -> Objects.equals("/mcp", request.path()))
                .map(request -> mapper.readTree(request.body()).path("params")).toList();
    }

    private Path file(String name, byte[] content) throws IOException {
        return Files.write(home.resolve(name), content);
    }

    // ---- the list ----

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10168")
    @Test
    @DisplayName("an agent that asks for the tools gets a complete answer with the file tools in it, although the server gave the length of its own answer")
    void theAgentSeesTheFileTools() throws Exception {
        byte[] list = "{\"jsonrpc\":\"2.0\",\"id\":7,\"result\":{\"tools\":[{\"name\":\"ledger_get\"}]}}".getBytes(StandardCharsets.UTF_8);
        server.answers((_, response) -> {
            response.setContentType("application/json");
            response.setContentLength(list.length);
            response.getOutputStream().write(list);
        });

        JsonNode tools = mapper.readTree(post("tools/list", Map.of()).body()).path("result").path("tools");

        assertThat(tools.valueStream().map(tool -> tool.path("name").asString()))
                .containsExactly("ledger_get", "artifact_upload", "artifact_download");
        assertThat(server.received().getFirst().headers()).as("the program reads the answer").doesNotContainKey("Accept-Encoding");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10180")
    @Test
    @DisplayName("a list of the tools that breaks off is a lost answer, not a list and not a mistake of the agent")
    void aListThatBreaksOffIsALostAnswer() throws Exception {
        server.answers((_, response) -> {
            response.setContentType("application/json");
            response.getOutputStream().write('{');
            response.flushBuffer();
            throw new ClientAbortException("the server goes away");
        });

        HttpResponse<String> answer = post("tools/list", Map.of());

        assertThat(answer.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(answer.body()).path("error").path("message").asString("")).startsWith("SERVER_ANSWER_LOST: ");
    }

    // ---- who asks ----

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10169")
    @Test
    @DisplayName("a call that the hook has not signed is refused in the form of the answers of the server, and nothing of it reaches the server")
    void anUnsignedCallIsRefusedHere() throws Exception {
        JsonNode result = call("artifact_upload", upload(file("a.txt", new byte[1]).toString()));

        assertThat(code(result)).isEqualTo("HOST_ATTESTATION_REQUIRED");
        assertThat(server.received()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10170")
    @Test
    @DisplayName("the server is asked in the MCP session of the agent, signed for the session that signed the call, and its refusal is the answer of the agent, with nothing sent after it")
    void theServerDecides() throws Exception {
        Path file = file("report.md", "a report".getBytes(StandardCharsets.UTF_8));
        Map<String, Object> refusal = Map.of("isError", true,
                "content", List.of(Map.of("type", "text", "text", "GRANT_REQUIRED: no")),
                "structuredContent", Map.of("schemaVersion", "1.0.0", "ok", false,
                        "error", Map.of("code", "GRANT_REQUIRED", "message", "no")));
        server.answers((_, response) -> answer(response, _ -> refusal));

        JsonNode result = signedCall("artifact_upload", upload(file.toString()));

        assertThat(result).isEqualTo(mapper.valueToTree(refusal));
        assertThat(server.received()).hasSize(1);
        assertThat(server.received().getFirst().headers()).containsEntry(FakeServer.SESSION_HEADER, "mcp-session");
        JsonNode begin = calls().getFirst();
        assertThat(begin.path("name").asString()).isEqualTo("artifact_begin");
        JsonNode declared = begin.path("arguments").path("files").path(0);
        assertThat(begin.path("arguments").path("operationKey").asString()).isEqualTo("k-1");
        assertThat(declared.path("fileName").asString()).isEqualTo("report.md");
        assertThat(declared.path("size").asLong()).isEqualTo(8);
        assertThat(declared.path("sha256").asString()).isEqualTo(Sha256Hex.of(Files.readAllBytes(file)));
        var claims = AttestationToken.parse(begin.path("arguments").path("_hostAttestation").asString()).claims();
        assertThat(claims.author()).isEqualTo("claude:" + SESSION);
        assertThat(claims.tool()).isEqualTo("artifact_begin");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10171")
    @Test
    @DisplayName("when the server does not know the MCP session any more, the agent gets that answer and can start a new session")
    void anEndedSessionIsTheAnswerOfTheAgent() throws Exception {
        Path file = file("a.txt", new byte[1]);
        server.answers((_, response) -> response.setStatus(404));

        HttpResponse<String> answer = post("tools/call", Map.of("name", "artifact_upload", "arguments",
                program.signed(SESSION, "artifact_upload", upload(file.toString()))));

        assertThat(answer.statusCode()).isEqualTo(404);
    }

    // ---- upload ----

    /** A server that takes one file of one chunk and one byte, and loses the connection when that byte comes for the first time. */
    private FakeServer.Answer losesTheSecondChunkOnce(byte[] content) {
        Map<String, Object> begun = Map.of("attachmentId", ATTACHMENT, "files",
                List.of(Map.of("seq", 0, "uploadId", UPLOAD, "uploadTicket", TICKET)));
        Map<String, Object> sealed = Map.of("attachmentId", ATTACHMENT, "files", List.of(kept(0, "big.bin", content)));
        AtomicInteger held = new AtomicInteger();
        AtomicBoolean lost = new AtomicBoolean();
        return (request, response) -> {
            if (Objects.equals("/mcp", request.getRequestURI())) {
                answer(response, tool -> done(Objects.equals("artifact_begin", tool) ? begun : sealed));
                return;
            }
            response.setContentType("application/json");
            if (Objects.equals("POST", request.getMethod())) {
                if (held.get() == 1 && lost.compareAndSet(false, true)) {
                    response.getOutputStream().write('{');
                    response.flushBuffer();
                    throw new ClientAbortException("the server goes away");
                }
                held.incrementAndGet();
            }
            // the position of the upload, and for a chunk its own number
            int sequence = Objects.equals("POST", request.getMethod()) ? held.get() - 1 : held.get();
            response.getOutputStream().write(mapper.writeValueAsBytes(Map.of("attachmentId", ATTACHMENT, "seq", 0,
                    "fileName", "big.bin", "state", "STAGING", "size", content.length, "sha256", Sha256Hex.of(content),
                    "received", Math.min(held.get() * CHUNK, content.length), "sequence", sequence)));
        };
    }

    private long chunks() {
        return server.received().stream().filter(request -> Objects.equals("POST", request.method())
                && !Objects.equals("/mcp", request.path())).count();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10172")
    @Test
    @DisplayName("an upload that broke off goes on where the server stands when the same call is made again and answers the sealed attachment; no answer and no line of the log has a ticket, and none of the answers has the address of the server")
    void theSameCallGoesOn(CapturedOutput log) throws Exception {
        byte[] content = new byte[CHUNK + 1];
        Map<String, Object> arguments = upload(file("big.bin", content).toString());
        server.answers(losesTheSecondChunkOnce(content));

        JsonNode brokenOff = signedCall("artifact_upload", arguments);
        assertThat(code(brokenOff)).isEqualTo("ATTACHMENTS_TRANSFER_FAILED");
        assertThat(chunks()).isEqualTo(2);
        JsonNode sealed = signedCall("artifact_upload", arguments);

        assertThat(sealed.path("structuredContent").path("data").path("attachmentId").asString()).isEqualTo(ATTACHMENT);
        assertThat(chunks()).as("only the lost chunk came again").isEqualTo(3);
        assertThat(calls()).extracting(call -> call.path("name").asString())
                .containsExactly("artifact_begin", "artifact_begin", "artifact_finish");
        assertThat(brokenOff + " " + sealed).doesNotContain(TICKET, server.address("/").getAuthority());
        assertThat(log.getAll()).doesNotContain(TICKET);
    }

    // ---- what an agent cannot reach ----

    static Stream<Arguments> unusable() {
        return Stream.of(
                Arguments.argumentSet("upload of the saved connection", "artifact_upload",
                        (Function<StateFolder, Map<String, Object>>) state -> upload(state.connectionFile().toString())),
                Arguments.argumentSet("upload from the key folder", "artifact_upload",
                        (Function<StateFolder, Map<String, Object>>) state -> upload(
                                state.directory().resolve("../../../keys/a.key").normalize().toString())),
                Arguments.argumentSet("download into the state folder", "artifact_download",
                        (Function<StateFolder, Map<String, Object>>) state -> Map.of("attachmentId", ATTACHMENT, "folder",
                                state.directory().toString())),
                Arguments.argumentSet("a relative path", "artifact_upload",
                        (Function<StateFolder, Map<String, Object>>) _ -> upload("build.gradle.kts")));
    }

    private static Map<String, Object> upload(String path) {
        return Map.of("operationKey", "k-1", "files", List.of(path));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10173")
    @ParameterizedTest
    @MethodSource("unusable")
    @DisplayName("a path in a folder with the keys or the token of the program, and a path that is not absolute, is refused before the server is asked")
    void aPrivateOrRelativePathIsRefused(String tool, Function<StateFolder, Map<String, Object>> arguments) throws Exception {
        assertThat(code(signedCall(tool, arguments.apply(state)))).isEqualTo("ATTACHMENTS_FILE_INVALID");

        assertThat(server.received()).isEmpty();
    }

    // ---- download ----

    private JsonNode download() throws IOException, InterruptedException {
        return signedCall("artifact_download", Map.of("attachmentId", ATTACHMENT, "folder", home.toString()));
    }

    private String errorOfTheDownload() throws Exception {
        return mapper.readTree(post("tools/call", Map.of("name", "artifact_download", "arguments", program.signed(SESSION,
                "artifact_download", Map.of("attachmentId", ATTACHMENT, "folder", home.toString())))).body())
                .path("error").path("message").asString("");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10181")
    @ParameterizedTest
    @ValueSource(strings = {"artifact_status", "artifact_read"})
    @DisplayName("what the server refuses in a download is the answer of the agent, with nothing written")
    void theServerDecidesOnTheDownloadToo(String refusedTool) throws Exception {
        Map<String, Object> refusal = Map.of("isError", true, "content", List.of(), "structuredContent",
                Map.of("schemaVersion", "1.0.0", "ok", false, "error", Map.of("code", "GRANT_REQUIRED", "message", "no")));
        server.answers((_, response) -> answer(response, tool -> Objects.equals(refusedTool, tool) ? refusal
                : done(Map.of("files", List.of(kept(0, "one.txt", new byte[1]))))));

        assertThat(download()).isEqualTo(mapper.valueToTree(refusal));

        assertThat(home.resolve("one.txt")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10182")
    @ParameterizedTest
    @ValueSource(strings = {"../outside.txt", "one.txt"})
    @DisplayName("an attachment with a name that leads out of the folder, or with the same name twice, is refused before anything is written")
    void aNameThatTheFolderCannotTakeIsRefused(String name) throws Exception {
        server.answers((request, response) -> {
            if (Objects.equals("/mcp", request.getRequestURI())) {
                answer(response, tool -> done(Objects.equals("artifact_status", tool)
                        ? Map.of("files", List.of(kept(0, "one.txt", new byte[1]), kept(1, name, new byte[1])))
                        : Map.of("size", 1, "sha256", Sha256Hex.of(new byte[1]), "downloadTicket", TICKET)));
            } else {
                response.getOutputStream().write(new byte[1]);
            }
        });

        assertThat(code(download())).isEqualTo("ATTACHMENTS_FILE_INVALID");

        assertThat(calls()).extracting(call -> call.path("name").asString()).containsExactly("artifact_status");
        assertThat(home.resolve("one.txt")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10183")
    @Test
    @DisplayName("an answer of the server without a result is a lost answer")
    void anAnswerWithoutAResultIsALostAnswer() throws Exception {
        server.answers((_, response) -> {
            response.setContentType("text/event-stream");
            response.getOutputStream().write("event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/message\"}\n\n"
                    .getBytes(StandardCharsets.UTF_8));
        });

        assertThat(errorOfTheDownload()).startsWith("SERVER_ANSWER_LOST: ");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10184")
    @Test
    @DisplayName("a server that goes away between the calls of a file tool is not reported as one that got nothing")
    void aServerThatWentAwayHasGotACall() throws Exception {
        server.answers((_, response) -> {
            server.takesNoMoreConnections();
            response.setHeader("Connection", "close");
            answer(response, _ -> done(Map.of("files", List.of(kept(0, "one.txt", new byte[1])))));
        });

        assertThat(errorOfTheDownload()).startsWith("SERVER_ANSWER_LOST: ");
        assertThat(calls()).hasSize(1);
    }

    /** A server with an attachment of two files, which gives the content of the second one. */
    private FakeServer.Answer hasTwoFiles(byte[] first, byte[] second) {
        return (request, response) -> {
            if (Objects.equals("/mcp", request.getRequestURI())) {
                answer(response, tool -> done(Objects.equals("artifact_status", tool)
                        ? Map.of("files", List.of(kept(0, "one.txt", first), kept(1, "two.txt", second)))
                        : Map.of("size", second.length, "sha256", Sha256Hex.of(second), "downloadTicket", TICKET)));
            } else {
                response.getOutputStream().write(second);
            }
        };
    }

    private static Map<String, Object> kept(int seq, String name, byte[] content) {
        return Map.of("seq", seq, "fileName", name, "size", content.length, "sha256", Sha256Hex.of(content));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10174")
    @Test
    @DisplayName("a file that is in the folder already is not fetched again, so a download that broke off can be made again, and the answer names every file")
    void aDownloadFetchesWhatIsMissing(CapturedOutput log) throws Exception {
        byte[] first = "first".getBytes(StandardCharsets.UTF_8);
        byte[] second = "second".getBytes(StandardCharsets.UTF_8);
        file("one.txt", first);
        server.answers(hasTwoFiles(first, second));

        JsonNode result = signedCall("artifact_download", Map.of("attachmentId", ATTACHMENT, "folder", home.toString()));

        assertThat(result.path("isError").asBoolean(true)).isFalse();
        assertThat(result.path("structuredContent").path("data").path("files").valueStream().map(file -> file.path("path").asString()))
                .containsExactly(home.resolve("one.txt").toString(), home.resolve("two.txt").toString());
        assertThat(home.resolve("two.txt")).hasBinaryContent(second);
        assertThat(calls()).extracting(call -> call.path("name").asString()).containsExactly("artifact_status", "artifact_read");
        assertThat(result.toString()).doesNotContain(TICKET);
        assertThat(log.getAll()).doesNotContain(TICKET);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10175")
    @Test
    @DisplayName("another file with the name of a file of the attachment is not replaced, and none of the other files is written either")
    void anotherFileIsNotReplaced() throws Exception {
        byte[] mine = "mine".getBytes(StandardCharsets.UTF_8);
        file("two.txt", mine);
        server.answers(hasTwoFiles("first".getBytes(StandardCharsets.UTF_8), "second".getBytes(StandardCharsets.UTF_8)));

        assertThat(code(signedCall("artifact_download", Map.of("attachmentId", ATTACHMENT, "folder", home.toString()))))
                .isEqualTo("ATTACHMENTS_FILE_INVALID");

        assertThat(home.resolve("two.txt")).hasBinaryContent(mine);
        assertThat(home.resolve("one.txt")).doesNotExist();
    }
}
