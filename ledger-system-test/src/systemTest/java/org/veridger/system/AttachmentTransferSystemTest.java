// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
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
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.system.purpose.Ledger;
import org.veridger.system.purpose.Session;
import org.veridger.system.purpose.SharedInstallation;
import org.veridger.testing.Waits;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Files on their way to the packaged server and back, with the commands of the packaged {@code ledger-cli} and with the MCP tools,
 * and the descriptions of the attachment tools against what the server does: an agent has nothing but them to go by.
 */
@VeridgerKind("E2E")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(SharedInstallation.class)
class AttachmentTransferSystemTest {

    private static final int PROCESS_SECONDS = 180;
    private static final String PROJECT = "transfer";
    private static final TypeReference<Map<String, Object>> ARGUMENTS = new TypeReference<>() {
    };

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Path mcpJar = Path.of(System.getProperty("ledger.mcp.jar"));
    private final InstalledProduct product;
    private final Path work;
    /** A session that may write in the project, which is what lets its files in. */
    private final Session agent;
    @AutoClose
    private final McpConnection connection;
    /** The descriptions as the server gives them. */
    private final ToolDescriptionContract.Texts served;
    /** The descriptions whose words the tests hold the server to. */
    private final ToolDescriptionContract.Texts contract;

    AttachmentTransferSystemTest(InstalledProduct product, @TempDir Path work) {
        this.product = product;
        this.work = work;
        try (Ledger ledger = Ledger.of(product)) {
            ledger.project(PROJECT, Map.of());
            agent = ledger.hooked(PROJECT, List.of("read", "issue_create"));
        }
        connection = McpConnection.open(product.mcpAddress(), product.agentToken());
        served = ToolDescriptionContract.read(connection.client());
        contract = ToolDescriptionContract.contract(served);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0018")
    @Test
    @DisplayName("Uploads 95 original files through Spring Boot multipart and seals one attachment with MCP")
    void uploadsOriginalFilesAsOneAttachment() throws Exception {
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
        JsonNode begun = begin(product.cli("attachments-upload", "plan", "--file-list=" + list,
                "--operation-key=" + UUID.randomUUID()));
        assertThat(begun.path("files").size()).isEqualTo(95);

        String attachmentId = begun.path("attachmentId").asString();
        String uploadId = begun.path("files").get(0).path("uploadId").asString();
        String uploadTicket = begun.path("files").get(0).path("uploadTicket").asString();
        assertThat(uploadTicket).isNotBlank();
        byte[] first = Arrays.copyOf(bytes.getFirst(), 2);
        assertMultipartGuards(uploadId, uploadTicket, first);
        connection.data("artifact_chunk", Map.of("uploadId", uploadId, "sequence", 0,
                "data", Base64.getEncoder().encodeToString(first), "chunkSha256", sha(first)));

        Path staging = originals.resolve("staging.json");
        Files.writeString(staging, mapper.writeValueAsString(begun));
        String[] send = {"attachments-upload", "send", "--file-list=" + list, "--staging=" + staging,
                "--url=" + product.mcpAddress()};
        String uploaded = product.cli(send);
        assertThat(uploaded).doesNotContain(uploadId, uploadTicket);
        JsonNode receipt = mapper.readTree(uploaded);
        assertThat(receipt.path("attachmentId").asString()).isEqualTo(attachmentId);
        assertThat(receipt.path("files").size()).isEqualTo(95);
        assertThat(mapper.readTree(product.cli(send))).as("the receipt of the same files sent again").isEqualTo(receipt);
        JsonNode sealed = does("artifact_finish", Map.of("attachmentId", attachmentId));
        assertThat(sealed.path("attachmentId").asString()).isEqualTo(attachmentId);
        assertThat(sealed.path("files").size()).isEqualTo(95);
        for (int seq = 0; seq < bytes.size(); seq++) {
            JsonNode file = sealed.path("files").get(seq);
            assertThat(file.path("fileName").asString()).isEqualTo(names.get(seq));
            assertThat(file.path("sha256").asString()).isEqualTo(sha(bytes.get(seq)));
            assertThat(file.path("size").asLong()).isEqualTo(bytes.get(seq).length);
        }
        JsonNode last = does("artifact_read", Map.of("attachmentId", attachmentId, "seq", 94));
        Path plan = Files.writeString(work.resolve("download-plan.json"), mapper.writeValueAsString(last));
        Path saved = work.resolve("downloaded.bin");
        product.cli("attachments-download", "--plan=" + plan, "--out=" + saved, "--url=" + product.mcpAddress());
        assertThat(Files.readAllBytes(saved)).isEqualTo(bytes.get(94));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0125")
    @Test
    @DisplayName("an agent without ledger-cli gives a text with artifact_begin and a file with one plain request and its ticket: the "
            + "request seals the bundle, the same ticket again and a file without a size are refused, and the same artifact_begin "
            + "again tells that the bundle is sealed")
    void anAgentWithoutTheCliUploadsWithPlainRequests() throws Exception {
        byte[] file = sampleBytes(7);
        Map<String, Object> call = Map.of("operationKey", UUID.randomUUID().toString(), "files", List.of(
                Map.of("fileName", "notes.md", "mediaType", "text/markdown", "text", "# 결과\n"),
                Map.of("fileName", "log.bin", "mediaType", "application/octet-stream", "size", file.length, "sha256", sha(file))));
        JsonNode begun = does("artifact_begin", call);
        assertThat(begun.path("sealed").asBoolean()).isFalse();
        String ticket = begun.path("files").get(1).path("uploadTicket").asString();

        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpRequest.Builder bare = HttpRequest.newBuilder(product.mcpAddress().resolve("/attachments/upload-chunk"))
                    .timeout(Waits.STUCK).PUT(HttpRequest.BodyPublishers.ofByteArray(file));
            assertThat(http.send(bare.build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
            assertThat(http.send(TransferHeader.UPLOAD.on(bare.copy(), ticket)
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(file, 0, file.length - 1)).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(409);
            HttpRequest.Builder put = TransferHeader.UPLOAD.on(bare.copy(), ticket);
            HttpResponse<String> sent = http.send(put.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(sent.statusCode()).isEqualTo(200);
            assertThat(mapper.readTree(sent.body()).path("sealed").asBoolean()).isTrue();
            HttpResponse<String> again = http.send(put.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(again.statusCode()).isEqualTo(409);
        }
        assertThat(does("artifact_begin", call).path("sealed").asBoolean()).isTrue();
        assertThat(refused("artifact_begin", Map.of("operationKey", UUID.randomUUID().toString(), "files", List.of(
                Map.of("fileName", "log.bin", "mediaType", "application/octet-stream", "sha256", sha(file))))))
                .isEqualTo("VALIDATION_FAILED");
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
        HttpRequest.Builder request = HttpRequest.newBuilder(product.mcpAddress().resolve("/attachments/upload-chunk"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .timeout(Waits.STUCK)
                .POST(HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(requestData),
                        HttpRequest.BodyPublishers.ofByteArray(part),
                        HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n")));
        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpResponse<String> unauthenticated = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(unauthenticated.statusCode()).isEqualTo(403);
            HttpResponse<String> bearerOnly = http.send(request.header("Authorization", "Bearer " + product.agentToken()).build(),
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
        JsonNode status = connection.data("artifact_status", Map.of("uploadId", uploadId));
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

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0019")
    @Test
    @DisplayName("tools/list of the packaged server, in English and in Korean locale, gives the same descriptions of the attachment tools, each starting with the marker of the version of the build, and the Korean bundle quotes the same numbers")
    void descriptionsComeFromToolsList() throws Exception {
        String build = System.getProperty("ledger.test.project-version");
        var english = connection.client().getCurrentInitializationResult();

        try (McpConnection korean = McpConnection.open(product.mcpAddress(),
                Map.of("Authorization", "Bearer " + product.agentToken(), "Accept-Language", "ko-KR"), _ -> {
                })) {
            // the server answers the model in English whatever the locale of the request is (McpMessagesConfiguration)
            assertThat(ToolDescriptionContract.read(korean.client())).isEqualTo(served);
            assertThat(korean.client().getCurrentInitializationResult().instructions()).isEqualTo(english.instructions());
        }

        assertThat(english.serverInfo().version()).isEqualTo(build);
        assertThat(english.instructions()).startsWith("Veridger " + build + ".");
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
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0020")
    @Test
    @DisplayName("the limits that the attachment descriptions quote are the limits the server applies: the bytes of a chunk and of a page, the characters of a base64 chunk, the size of a file, the minutes of the upload and of the two tickets, the error codes")
    void quotedLimitsAreTheLimitsOfTheServer() throws Exception {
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
        JsonNode begun = does("artifact_begin", Map.of("operationKey", UUID.randomUUID().toString(),
                "files", List.of(declaration("limits.bin", body))));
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
        assertThat(connection.send("artifact_chunk", chunkArguments(uploadId, 0, body)).isError())
                .as("a chunk of %d bytes is refused", limit + 1).isTrue();
        byte[] first = Arrays.copyOf(body, Math.toIntExact(limit));
        assertThat(Base64.getEncoder().encodeToString(first)).as("the base64 text of a chunk of %d bytes", limit)
                .hasSize(Math.toIntExact(base64Length));
        assertThat(connection.data("artifact_chunk", chunkArguments(uploadId, 0, first)).path("received").asLong()).isEqualTo(limit);
        connection.data("artifact_chunk", chunkArguments(uploadId, 1, Arrays.copyOfRange(body, first.length, body.length)));
        does("artifact_finish", Map.of("attachmentId", attachmentId));

        // the pages: the default and the largest are limit bytes, one more is refused
        Instant asked = Instant.now();
        JsonNode plan = does("artifact_read", Map.of("attachmentId", attachmentId, "seq", 0));
        if (quoted.contains("5 minutes")) {
            assertThat(Instant.parse(plan.path("expiresAt").asString())).as("the download ticket lasts five minutes")
                    .isBetween(asked.plus(Duration.ofMinutes(5)).minusSeconds(10), Instant.now().plus(Duration.ofMinutes(5)).plusSeconds(10));
        }
        String ticket = plan.path("downloadTicket").asString();
        assertThat(connection.data("artifact_download_chunk", Map.of("downloadTicket", ticket, "offsetBytes", 0)).path("size").asLong())
                .as("the default page").isEqualTo(limit);
        assertThat(connection.data("artifact_download_chunk", Map.of("downloadTicket", ticket, "offsetBytes", 0, "maxBytes", limit))
                .path("size").asLong()).as("the largest page").isEqualTo(limit);
        assertThat(connection.send("artifact_download_chunk", Map.of("downloadTicket", ticket, "offsetBytes", 0, "maxBytes", limit + 1))
                .isError()).as("a page of %d bytes is refused", limit + 1).isTrue();

        // the error codes that the descriptions name are codes of the server (its table), and some of them are made here
        Set<String> named = new TreeSet<>();
        contract.all().forEach(text -> named.addAll(ToolDescriptionContract.errorCodes(text)));
        assertThat(named).as("the error codes that the descriptions name").isNotEmpty().isSubsetOf(mcpErrorCodes());
        long maxFile = 64L * 1024 * 1024;
        String keyAtLimit = UUID.randomUUID().toString();
        if (quoted.contains("64 MiB")) {
            does("artifact_begin", Map.of("operationKey", keyAtLimit,
                    "files", List.of(declared("at-limit.bin", maxFile, sha(new byte[0])))));
            assertThat(refused("artifact_begin", Map.of("operationKey", UUID.randomUUID().toString(),
                    "files", List.of(declared("over-limit.bin", maxFile + 1, sha(new byte[0]))))))
                    .as("a file of 64 MiB + 1 byte is refused").isEqualTo("ARTIFACT_LIMIT").isIn(named);
            assertThat(refused("artifact_begin", Map.of("operationKey", keyAtLimit,
                    "files", List.of(declared("other.bin", 1, sha(new byte[1]))))))
                    .as("an operation key that is open for another file").isEqualTo("ARTIFACT_OPERATION_CONFLICT")
                    .isIn(mcpErrorCodes());
        }
        assertThat(declaredButOtherBytes()).as("finish of bytes that are not the declared ones")
                .isEqualTo("ARTIFACT_HASH_MISMATCH").isIn(named);
        assertThat(incompleteFinish()).as("finish of an upload that lacks its bytes").isEqualTo("ARTIFACT_INCOMPLETE").isIn(named);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0021")
    @Test
    @DisplayName("the ledger-cli commands and options that the descriptions tell to run exist in the packaged CLI, and the steps in the order of the descriptions (plan, artifact_begin, send, artifact_finish; artifact_read, attachments-download) upload and return the same bytes, with the fields that the descriptions name")
    void followingTheDescriptionsWorks() throws Exception {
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
        JavaProcess.Result help = JavaProcess.run(work, Map.of(), null, PROCESS_SECONDS,
                Path.of(System.getProperty("ledger.cli.jar")));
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
        values.put("--url", product.mcpAddress().toString());

        JsonNode begun = begin(product.cli(plan.arguments(values).toArray(String[]::new)));
        values.put("--staging", Files.writeString(folder.resolve("staging.json"), mapper.writeValueAsString(begun)).toString());
        product.cli(send.arguments(values).toArray(String[]::new));
        String attachmentId = begun.path("attachmentId").asString();
        JsonNode sealed = does("artifact_finish", Map.of("attachmentId", attachmentId));
        assertThat(sealed.path("attachmentId").asString()).isEqualTo(attachmentId);
        assertThat(sealed.path("files").size()).isEqualTo(names.size());

        Set<String> used = new TreeSet<>(responseNames(begun));
        used.addAll(responseNames(sealed));
        List<Together.Step> downloads = new ArrayList<>();
        for (int seq = 0; seq < names.size(); seq++) {
            JsonNode downloadPlan = does("artifact_read", Map.of("attachmentId", attachmentId, "seq", seq));
            used.addAll(responseNames(downloadPlan));
            Map<String, String> ofFile = new LinkedHashMap<>(values);
            ofFile.put("--plan", Files.writeString(folder.resolve("plan-" + seq + ".json"), mapper.writeValueAsString(downloadPlan))
                    .toString());
            ofFile.put("--out", folder.resolve("saved-" + seq + ".bin").toString());
            downloads.add(() -> product.cli(download.arguments(ofFile).toArray(String[]::new)));
        }
        Together.run(downloads.toArray(Together.Step[]::new));
        for (int seq = 0; seq < names.size(); seq++) {
            assertThat(Files.readAllBytes(folder.resolve("saved-" + seq + ".bin"))).as(names.get(seq)).isEqualTo(contents.get(seq));
        }
        used.addAll(responseNames(does("artifact_status", Map.of("attachmentId", attachmentId))));
        String ticket = does("artifact_read", Map.of("attachmentId", attachmentId, "seq", 0))
                .path("downloadTicket").asString();
        used.addAll(responseNames(connection.data("artifact_download_chunk",
                Map.of("downloadTicket", ticket, "offsetBytes", 0, "maxBytes", 16))));

        // the field names that the descriptions use are properties of a schema or keys of a response of this walk
        Set<String> known = new TreeSet<>(ToolDescriptionContract.schemaNames(connection.client()));
        known.addAll(used);
        Set<String> fields = new TreeSet<>();
        contract.all().forEach(text -> fields.addAll(ToolDescriptionContract.fieldNames(text)));
        assertThat(fields).as("the field names that the descriptions use").isNotEmpty().isSubsetOf(known);
    }

    /** Calls {@code artifact_begin} with the arguments that {@code attachments-upload plan} printed. */
    private JsonNode begin(String plan) {
        return does("artifact_begin", mapper.convertValue(mapper.readTree(plan), ARGUMENTS));
    }

    /** The data of a signed call of the session of these tests, which has to succeed. */
    private JsonNode does(String tool, Map<String, Object> input) {
        return connection.data(tool, product.signed(agent.vendor(), agent.id(), tool, input));
    }

    /** The error code of a signed call of the session of these tests, which has to be refused. */
    private String refused(String tool, Map<String, Object> input) {
        return connection.refusal(tool, product.signed(agent.vendor(), agent.id(), tool, input));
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

    /** The error code of {@code artifact_finish} for 16 bytes that are not the declared ones. */
    private String declaredButOtherBytes() throws Exception {
        byte[] other = new byte[16];
        other[0] = 1;
        JsonNode begun = does("artifact_begin", Map.of("operationKey", UUID.randomUUID().toString(),
                "files", List.of(declaration("declared.bin", new byte[16]))));
        connection.data("artifact_chunk", chunkArguments(begun.path("files").get(0).path("uploadId").asString(), 0, other));
        return refused("artifact_finish", Map.of("attachmentId", begun.path("attachmentId").asString()));
    }

    /** The error code of {@code artifact_finish} for an upload whose second chunk is missing. */
    private String incompleteFinish() throws Exception {
        JsonNode begun = does("artifact_begin", Map.of("operationKey", UUID.randomUUID().toString(),
                "files", List.of(declaration("short.bin", new byte[32]))));
        connection.data("artifact_chunk", chunkArguments(begun.path("files").get(0).path("uploadId").asString(), 0, new byte[16]));
        return refused("artifact_finish", Map.of("attachmentId", begun.path("attachmentId").asString()));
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
                    if ("messages/ledger-errors.properties".equals(entry.getName())) {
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
}
