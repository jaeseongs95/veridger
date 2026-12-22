// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.attestation.ProductVersion;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.AttachmentCalls;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.TestOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.testing.TestOwners;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import tools.jackson.databind.JsonNode;

/**
 * A run whose results come as a file, end to end over the running server: {@code ledger_test_results} with {@code upload}
 * stages the file and answers a signed ticket, the chunks go to {@code /tests/ingest-chunk} with that ticket as their only
 * credential, the progress can be read back, and {@code ledger_test_results} with {@code ingest_id} publishes the run.
 */
@McpServerTest
class TestIngestTransferTest {

    private static final String MILESTONE = "M1";
    private static final String UPLOAD_HEADER = "X-Veridger-Upload";

    private static HttpClient http;

    @BeforeAll
    static void openClient() {
        http = HttpClient.newHttpClient();
    }

    @AfterAll
    static void closeClient() {
        http.close();
    }

    private static Map<String, Object> call(String author, Object... pairs) {
        Map<String, Object> arguments = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            arguments.put((String) pairs[i], pairs[i + 1]);
        }
        arguments.put("reason", Scenario.REASON);
        arguments.put("operationKey", Calls.freshKey());
        arguments.put("_hostAttestation", author);
        return arguments;
    }

    private static URI uri(Environment environment, String query) {
        return URI.create("http://localhost:" + environment.getRequiredProperty("local.server.port") + "/tests/ingest-chunk"
                + query);
    }

    private static HttpResponse<String> post(Environment environment, @Nullable String ticket, String ingestId, long sequence,
            byte[] chunk) throws IOException, InterruptedException {
        String boundary = UUID.randomUUID().toString();
        String form = field(boundary, "ingestId", ingestId) + field(boundary, "sequence", Long.toString(sequence))
                + field(boundary, "chunkSha256", AttachmentCalls.sha256(chunk))
                + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"chunk.bin\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n";
        var request = HttpRequest.newBuilder(uri(environment, ""))
                .header("X-Veridger-Client-Version", ProductVersion.current().text()).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(form),
                        HttpRequest.BodyPublishers.ofByteArray(chunk),
                        HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n")));
        if (ticket != null) {
            request.header(UPLOAD_HEADER, ticket);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> progress(Environment environment, @Nullable String ticket, String ingestId)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(uri(environment, "?ingestId=" + ingestId))
                .header("X-Veridger-Client-Version", ProductVersion.current().text()).timeout(Duration.ofSeconds(10)).GET();
        if (ticket != null) {
            request.header(UPLOAD_HEADER, ticket);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String field(String boundary, String name, String value) {
        return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n";
    }

    private static byte[] file(String... results) {
        StringBuilder text = new StringBuilder("{\"format_version\":2,\"kind\":\"header\",\"tool\":\"acme-runner\"}\n");
        for (String result : results) {
            text.append(result).append('\n');
        }
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String result(String testRef, String outcome) {
        return "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"" + testRef + "\",\"outcome\":\"" + outcome + "\"}";
    }

    private static WriteOutputs.TestResultsRecorded stage(McpSession session, String author, String project,
            String runKey, byte[] bytes) {
        return session.ok("ledger_test_results", call(author, "project_id", project, "milestone", MILESTONE, "run_key",
                runKey, "upload", Map.of("size", bytes.length, "sha256", AttachmentCalls.sha256(bytes), "format",
                        "TEST_NDJSON")), WriteOutputs.TestResultsRecorded.class);
    }

    @Test
    @DisplayName("TCM-MCP-04: upload stages a file and answers a signed ticket and the size of a chunk; the chunks go over HTTP with the ticket alone, the progress reads back, a missing or foreign ticket is 403, an out-of-order chunk is 409 with its code, and ingest_id publishes the run")
    void aFileTravelsWithItsTicketAndIsPublished(McpSession session, Scenario scenario,
            @Autowired Environment environment) throws Exception {
        String project = scenario.projectId();
        scenario.bean(MilestoneService.class).add(project, MILESTONE, null);
        scenario.bean(ProjectAttributeService.class).set(project,
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        String author = scenario.actorWith("ingest", "test_sync", "test_upload");
        session.ok("ledger_test_sync", call(author, "project_id", project, "milestone", MILESTONE, "cases",
                List.of(Map.of("kind", "UNIT", "test_ref", "acme::one", "title", "Acme one", "purpose", "Verify one",
                                "framework", "junit"),
                        Map.of("kind", "UNIT", "test_ref", "acme::two", "title", "Acme two", "purpose", "Verify two",
                                "framework", "junit"))),
                WriteOutputs.TestSynced.class);
        byte[] bytes = file(result("acme::one", "PASS"), result("acme::two", "FAIL"));

        WriteOutputs.TestResultsRecorded staged = stage(session, author, project, "ci-1", bytes);
        assertThat(staged.state()).isEqualTo("OPEN");
        WriteOutputs.TestUpload upload = Objects.requireNonNull(staged.upload());
        assertThat(upload.state()).isEqualTo("STAGED");
        assertThat(upload.ticket()).isNotBlank();
        assertThat(upload.ticketExpiresAt()).isNotNull();
        // no transfer address is set in this context, so the answer leaves it out and the client uses the local server
        assertThat(upload.transferUrl()).isNull();
        assertThat(upload.chunkBytes()).isPositive();
        String ingestId = upload.ingestId();
        // the answer printed to a log never shows the ticket
        assertThat(upload.toString()).doesNotContain(upload.ticket());

        byte[] first = Arrays.copyOfRange(bytes, 0, 30);
        byte[] rest = Arrays.copyOfRange(bytes, 30, bytes.length);
        assertThat(post(environment, null, ingestId, 0, first).statusCode()).isEqualTo(403);
        assertThat(post(environment, "forged." + upload.ticket(), ingestId, 0, first).statusCode()).isEqualTo(403);
        var accepted = post(environment, upload.ticket(), ingestId, 0, first);
        assertThat(accepted.statusCode()).isEqualTo(200);
        JsonNode stands = session.mapper().readTree(accepted.body());
        assertThat(stands.path("received").asLong()).isEqualTo(30);
        assertThat(stands.path("sequence").asInt()).isEqualTo(1);
        var ahead = post(environment, upload.ticket(), ingestId, 4, rest);
        assertThat(ahead.statusCode()).isEqualTo(409);
        assertThat(ahead.body()).contains("ARTIFACT_CHUNK_CONFLICT");
        var resumed = progress(environment, upload.ticket(), ingestId);
        assertThat(resumed.statusCode()).isEqualTo(200);
        assertThat(session.mapper().readTree(resumed.body()).path("received").asLong()).isEqualTo(30);
        assertThat(progress(environment, null, ingestId).statusCode()).isEqualTo(403);
        assertThat(post(environment, upload.ticket(), ingestId, 1, rest).statusCode()).isEqualTo(200);

        // a ticket names its own file: it opens no other staged file, even one of the same author
        Scenario second = scenario.anotherProject();
        String other = second.projectId();
        second.grant(author, "test_sync", "test_upload");
        scenario.bean(MilestoneService.class).add(other, MILESTONE, null);
        scenario.bean(ProjectAttributeService.class).set(other,
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        session.ok("ledger_test_sync", call(author, "project_id", other, "milestone", MILESTONE, "cases",
                List.of(Map.of("kind", "UNIT", "test_ref", "acme::one", "title", "Acme one", "purpose", "Verify one",
                        "framework", "junit"))), WriteOutputs.TestSynced.class);
        String foreign = Objects.requireNonNull(stage(session, author, other, "ci-1", bytes).upload()).ingestId();
        assertThat(post(environment, upload.ticket(), foreign, 0, bytes).statusCode()).isEqualTo(403);

        WriteOutputs.TestResultsRecorded published = session.ok("ledger_test_results", call(author, "project_id", project,
                "ingest_id", ingestId), WriteOutputs.TestResultsRecorded.class);
        assertThat(published.state()).isEqualTo("PUBLISHED");
        assertThat(published.runId()).isEqualTo(staged.runId());
        assertThat(published.pass()).isEqualTo(1);
        assertThat(published.fail()).isEqualTo(1);
        WriteOutputs.TestUpload publishedUpload = Objects.requireNonNull(published.upload());
        assertThat(publishedUpload.state()).isEqualTo("PARSED");
        assertThat(publishedUpload.ticket()).isNull();
    }

    @Test
    @DisplayName("TCM-MCP-05: ledger_test_sync with upload stages a manifest and answers a signed ticket; the file goes over HTTP with the ticket alone, and ingest_id syncs the plan from it and answers the file as parsed with no ticket")
    void aManifestTravelsWithItsTicketAndSyncsThePlan(McpSession session, Scenario scenario,
            @Autowired Environment environment) throws Exception {
        String project = scenario.projectId();
        scenario.bean(MilestoneService.class).add(project, MILESTONE, null);
        scenario.bean(ProjectAttributeService.class).set(project,
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        String author = scenario.actorWith("ingest", "test_sync", "test_upload");
        byte[] bytes = """
                {"format_version":2,"kind":"header","tool":"acme-discovery"}
                {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"acme::one","title":"Acme one","purpose":"Verify one","framework":"junit"}
                {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"acme::two","title":"Acme two","purpose":"Verify two","framework":"junit"}
                """.getBytes(StandardCharsets.UTF_8);

        WriteOutputs.TestSynced staged = session.ok("ledger_test_sync", call(author, "project_id", project, "milestone",
                MILESTONE, "upload", Map.of("size", bytes.length, "sha256", AttachmentCalls.sha256(bytes))),
                WriteOutputs.TestSynced.class);
        WriteOutputs.TestUpload upload = Objects.requireNonNull(staged.upload());
        assertThat(upload.state()).isEqualTo("STAGED");
        assertThat(upload.ticket()).isNotBlank();
        assertThat(upload.chunkBytes()).isPositive();
        assertThat(upload.toString()).doesNotContain(upload.ticket());
        // nothing is synced yet: the catalog waits for the file
        assertThat(staged.historyId()).isNull();
        assertThat(staged.totalCases()).isZero();

        assertThat(post(environment, null, upload.ingestId(), 0, bytes).statusCode()).isEqualTo(403);
        assertThat(post(environment, upload.ticket(), upload.ingestId(), 0, bytes).statusCode()).isEqualTo(200);

        WriteOutputs.TestSynced synced = session.ok("ledger_test_sync", call(author, "project_id", project, "ingest_id",
                upload.ingestId()), WriteOutputs.TestSynced.class);
        assertThat(synced.historyId()).isNotNull();
        assertThat(synced.totalCases()).isEqualTo(2);
        assertThat(synced.newCases()).isEqualTo(2);
        assertThat(synced.linked()).isEqualTo(2);
        assertThat(synced.milestoneIds()).hasSize(1);
        WriteOutputs.TestUpload syncedUpload = Objects.requireNonNull(synced.upload());
        assertThat(syncedUpload.state()).isEqualTo("PARSED");
        assertThat(syncedUpload.ticket()).isNull();
    }

    @Test
    @DisplayName("TCM-MCP-11: a manifest staged for the union of milestone, milestone_ids and milestones is synced by ingest_id alone into each of them once, and into no other milestone")
    void aStagedManifestKeepsEveryTargetMilestone(McpSession session, Scenario scenario,
            @Autowired Environment environment) throws Exception {
        String project = scenario.projectId();
        MilestoneService milestones = scenario.bean(MilestoneService.class);
        for (String name : List.of(MILESTONE, "M2", "M3", "M4")) {
            milestones.add(project, name, null);
        }
        Map<String, String> ids = new LinkedHashMap<>();
        milestones.list(project, true).forEach(milestone -> ids.put(milestone.name(), milestone.id()));
        scenario.bean(ProjectAttributeService.class).set(project,
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        String author = scenario.actorWith("ingest", "test_sync", "test_upload");
        byte[] bytes = """
                {"format_version":2,"kind":"header","tool":"acme-discovery"}
                {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"acme::one","title":"Acme one","purpose":"Verify one","framework":"junit"}
                {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"acme::two","title":"Acme two","purpose":"Verify two","framework":"junit"}
                """.getBytes(StandardCharsets.UTF_8);

        // M1 is named twice, by its name and by its id
        WriteOutputs.TestSynced staged = session.ok("ledger_test_sync", call(author, "project_id", project, "milestone",
                MILESTONE, "milestone_ids", List.of(ids.get("M2"), ids.get(MILESTONE)), "milestones", List.of("M3"),
                "upload", Map.of("size", bytes.length, "sha256", AttachmentCalls.sha256(bytes))),
                WriteOutputs.TestSynced.class);
        WriteOutputs.TestUpload upload = Objects.requireNonNull(staged.upload());
        assertThat(post(environment, upload.ticket(), upload.ingestId(), 0, bytes).statusCode()).isEqualTo(200);

        WriteOutputs.TestSynced synced = session.ok("ledger_test_sync", call(author, "project_id", project, "ingest_id",
                upload.ingestId()), WriteOutputs.TestSynced.class);

        assertThat(synced.milestoneIds()).containsExactlyInAnyOrder(ids.get(MILESTONE), ids.get("M2"), ids.get("M3"));
        assertThat(synced.newCases()).isEqualTo(2);
        assertThat(synced.linked()).as("two cases in each of three milestones").isEqualTo(6);
        for (String name : List.of(MILESTONE, "M2", "M3")) {
            assertThat(casesOf(session, project, name)).as(name).containsExactlyInAnyOrder("Acme one", "Acme two");
        }
        assertThat(casesOf(session, project, "M4")).isEmpty();
    }

    private static List<String> casesOf(McpSession session, String project, String milestone) {
        TestOutputs.Tests catalog = session.ok("ledger_tests", Args.of().with("project", project)
                .with("milestone", milestone).with("_hostAttestation", Scenario.AUTHOR), TestOutputs.Tests.class);
        return Objects.requireNonNull(catalog.cases()).stream().map(TestOutputs.Case::title).toList();
    }
}
