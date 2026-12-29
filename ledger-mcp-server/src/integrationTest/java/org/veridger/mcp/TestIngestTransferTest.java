// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.write.WriteStatus;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.AttachmentCalls;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.TestCaseCalls;
import org.veridger.mcp.support.TransferHttp;
import org.veridger.mcp.support.TransferHttp.Chunk;
import org.veridger.mcp.tool.TestOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;

/**
 * A run whose results come as a file, end to end over the running server: {@code ledger_test_results} with {@code upload}
 * stages the file and answers a signed ticket, the chunks go to {@code /tests/ingest-chunk} with that ticket as their only
 * credential, the progress can be read back, and {@code ledger_test_results} with {@code ingest_id} publishes the run.
 */
@VeridgerKind("INT")
@McpServerTest
class TestIngestTransferTest {

    private static final String MILESTONE = "M1";

    /** A manifest of the suite acme with a unit test for each of two cases. */
    private static byte[] manifest(String one, String two) {
        return """
                {"format_version":3,"kind":"header","tool":"acme-discovery","suite":"acme"}
                {"format_version":3,"kind":"test","name":"acme.one()","case_kind":"UNIT","case_ids":["%s"],"framework":"junit"}
                {"format_version":3,"kind":"test","name":"acme.two()","case_kind":"UNIT","case_ids":["%s"],"framework":"junit"}
                """.formatted(one, two).getBytes(StandardCharsets.UTF_8);
    }

    private static Map<String, Object> uploadOf(byte[] manifest) {
        return Map.of("size", manifest.length, "sha256", AttachmentCalls.sha256(manifest));
    }

    /** Turns the test cases of the project on and adds the milestones to it. */
    private static void prepare(Scenario scenario, String... milestones) {
        for (String milestone : milestones) {
            scenario.bean(MilestoneService.class).add(scenario.projectId(), milestone, null);
        }
        scenario.bean(ProjectAttributeService.class).set(scenario.projectId(),
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
    }

    private static byte[] file(String... results) {
        StringBuilder text = new StringBuilder(
                "{\"format_version\":3,\"kind\":\"header\",\"tool\":\"acme-runner\",\"suite\":\"acme\"}\n");
        for (String result : results) {
            text.append(result).append('\n');
        }
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String result(String caseId, String outcome) {
        return "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"" + caseId + "\",\"outcome\":\"" + outcome + "\"}";
    }

    private static WriteOutputs.TestResultsRecorded stage(McpSession session, String author, String project,
            byte[] bytes) {
        return session.ok("ledger_test_results", Calls.write(author, "project_id", project, "milestone", MILESTONE,
                "run_key", "ci-1", "upload", Map.of("size", bytes.length, "sha256", AttachmentCalls.sha256(bytes),
                        "format", "TEST_NDJSON")), WriteOutputs.TestResultsRecorded.class);
    }

    /** Syncs the plan of the project from the staged manifest. */
    private static WriteOutputs.TestSynced publishManifest(McpSession session, String author, String project,
            WriteOutputs.TestUpload upload) {
        return session.ok("ledger_test_sync", Calls.write(author, "project_id", project, "ingest_id",
                upload.ingestId()), WriteOutputs.TestSynced.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9681")
    @Test
    @DisplayName("TCM-MCP-04: upload stages a file and answers a signed ticket and the size of a chunk; the chunks go over HTTP with the ticket alone, the progress reads back, a missing or foreign ticket is 403, an out-of-order chunk is 409 with its code, and ingest_id publishes the run")
    void aFileTravelsWithItsTicketAndIsPublished(McpSession session, Scenario scenario,
            TransferHttp http) throws Exception {
        String project = scenario.projectId();
        prepare(scenario, MILESTONE);
        String author = scenario.actorWith("ingest", "test_sync", "test_upload");
        String one = TestCaseCalls.create(session, project, "UNIT", "Acme one", "milestones", List.of(MILESTONE));
        String two = TestCaseCalls.create(session, project, "UNIT", "Acme two", "milestones", List.of(MILESTONE));
        byte[] bytes = file(result(one, "PASS"), result(two, "FAIL"));

        WriteOutputs.TestResultsRecorded staged = stage(session, author, project, bytes);
        assertThat(staged.state()).isEqualTo("OPEN");
        WriteOutputs.TestUpload upload = Objects.requireNonNull(staged.upload());
        assertThat(upload.state()).isEqualTo("STAGED");
        assertThat(upload.ticket()).isNotBlank();
        assertThat(upload.ticketExpiresAt()).isNotNull();
        // no transfer address is set in this context, so the answer leaves it out and the client uses the local server
        assertThat(upload.transferUrl()).isNull();
        assertThat(upload.chunkBytes()).isPositive();
        String ingestId = upload.ingestId();
        String ticket = Objects.requireNonNull(upload.ticket());
        // the answer printed to a log never shows the ticket
        assertThat(upload.toString()).doesNotContain(ticket);

        byte[] first = Arrays.copyOfRange(bytes, 0, 30);
        byte[] rest = Arrays.copyOfRange(bytes, 30, bytes.length);
        assertThat(http.post(null, Chunk.ofTestFile(ingestId, 0, first)).statusCode()).isEqualTo(403);
        assertThat(http.post("forged." + ticket, Chunk.ofTestFile(ingestId, 0, first)).statusCode()).isEqualTo(403);
        var accepted = http.post(ticket, Chunk.ofTestFile(ingestId, 0, first));
        assertThat(accepted.statusCode()).isEqualTo(200);
        JsonNode stands = session.mapper().readTree(accepted.body());
        assertThat(stands.path("received").asLong()).isEqualTo(30);
        assertThat(stands.path("sequence").asInt()).isEqualTo(1);
        var ahead = http.post(ticket, Chunk.ofTestFile(ingestId, 4, rest));
        assertThat(ahead.statusCode()).isEqualTo(409);
        assertThat(ahead.body()).contains("ARTIFACT_CHUNK_CONFLICT");
        var resumed = http.testFileProgress(ticket, ingestId);
        assertThat(resumed.statusCode()).isEqualTo(200);
        assertThat(session.mapper().readTree(resumed.body()).path("received").asLong()).isEqualTo(30);
        assertThat(http.testFileProgress(null, ingestId).statusCode()).isEqualTo(403);
        assertThat(http.post(ticket, Chunk.ofTestFile(ingestId, 1, rest)).statusCode()).isEqualTo(200);

        // a ticket names its own file: it opens no other staged file, even one of the same author
        Scenario second = scenario.anotherProject();
        String other = second.projectId();
        second.grant(author, "test_sync", "test_upload");
        prepare(second, MILESTONE);
        TestCaseCalls.create(session, other, "UNIT", "Acme one", "milestones", List.of(MILESTONE));
        String foreign = Objects.requireNonNull(stage(session, author, other, bytes).upload()).ingestId();
        assertThat(http.post(ticket, Chunk.ofTestFile(foreign, 0, bytes)).statusCode()).isEqualTo(403);

        WriteOutputs.TestResultsRecorded published = session.ok("ledger_test_results", Calls.write(author, "project_id",
                project, "ingest_id", ingestId), WriteOutputs.TestResultsRecorded.class);
        assertThat(published.state()).isEqualTo("PUBLISHED");
        assertThat(published.runId()).isEqualTo(staged.runId());
        assertThat(published.pass()).isEqualTo(1);
        assertThat(published.fail()).isEqualTo(1);
        WriteOutputs.TestUpload publishedUpload = Objects.requireNonNull(published.upload());
        assertThat(publishedUpload.state()).isEqualTo("PARSED");
        assertThat(publishedUpload.ticket()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9682")
    @Test
    @DisplayName("TCM-MCP-05: ledger_test_sync with upload stages a manifest and answers a signed ticket; the file goes over HTTP with the ticket alone, and ingest_id syncs the plan from it and answers the file as parsed with no ticket")
    void aManifestTravelsWithItsTicketAndSyncsThePlan(McpSession session, Scenario scenario, TransferHttp http)
            throws Exception {
        String project = scenario.projectId();
        prepare(scenario, MILESTONE);
        String author = scenario.actorWith("ingest", "test_sync", "test_upload");
        byte[] manifest = manifest(TestCaseCalls.create(session, project, "UNIT", "Acme one"),
                TestCaseCalls.create(session, project, "UNIT", "Acme two"));

        WriteOutputs.TestSynced staged = session.ok("ledger_test_sync", Calls.write(author, "project_id", project,
                "milestone", MILESTONE, "upload", uploadOf(manifest)), WriteOutputs.TestSynced.class);
        WriteOutputs.TestUpload upload = Objects.requireNonNull(staged.upload());
        assertThat(upload.state()).isEqualTo("STAGED");
        assertThat(upload.ticket()).isNotBlank();
        assertThat(upload.chunkBytes()).isPositive();
        assertThat(upload.toString()).doesNotContain(upload.ticket());
        // nothing is synced yet: the server waits for the file, whose header will name the suite
        assertThat(staged.historyId()).isNull();
        assertThat(staged.suite()).isNull();
        assertThat(staged.tests()).isZero();

        Chunk chunk = Chunk.ofTestFile(upload.ingestId(), 0, manifest);
        assertThat(http.post(null, chunk).statusCode()).isEqualTo(403);
        assertThat(http.post(upload.ticket(), chunk).statusCode()).isEqualTo(200);

        WriteOutputs.TestSynced synced = publishManifest(session, author, project, upload);
        assertThat(synced.historyId()).isNotNull();
        assertThat(synced.suite()).isEqualTo("acme");
        assertThat(synced.tests()).isEqualTo(2);
        assertThat(synced.linkedCases()).isEqualTo(2);
        assertThat(synced.milestoneLinked()).isEqualTo(2);
        assertThat(synced.milestoneIds()).hasSize(1);
        WriteOutputs.TestUpload syncedUpload = Objects.requireNonNull(synced.upload());
        assertThat(syncedUpload.state()).isEqualTo("PARSED");
        assertThat(syncedUpload.ticket()).isNull();
    }

    /** Sends a file of one result and the coverage of the milestone and publishes its run. */
    private static WriteOutputs.TestResultsRecorded record(McpSession session, TransferHttp http, String author, String project,
            String milestone, byte[] bytes) throws Exception {
        WriteOutputs.TestUpload upload = Objects.requireNonNull(session.ok("ledger_test_results", Calls.write(author, "project_id",
                project, "milestone", milestone, "run_key", "ci-" + milestone, "upload", Map.of("size", bytes.length, "sha256",
                        AttachmentCalls.sha256(bytes), "format", "TEST_NDJSON")), WriteOutputs.TestResultsRecorded.class).upload());
        assertThat(http.post(upload.ticket(), Chunk.ofTestFile(upload.ingestId(), 0, bytes)).statusCode()).isEqualTo(200);
        return session.ok("ledger_test_results", Calls.write(author, "project_id", project, "ingest_id", upload.ingestId()),
                WriteOutputs.TestResultsRecorded.class);
    }

    private static String coverage(int lines, int ran, int branches, int branchesRan) {
        return ("{\"format_version\":3,\"kind\":\"coverage\",\"commit\":\"%s\",\"lines_total\":%d,\"lines_covered\":%d,"
                + "\"branches_total\":%d,\"branches_covered\":%d}").formatted("b".repeat(40), lines, ran, branches, branchesRan);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10367")
    @Test
    @DisplayName("the coverage of a file stays with its run, and the runs of the milestone show the latest one, where it stands against the minimums of the project and how it differs from the milestone before")
    void theCoverageOfAFileStaysWithItsRun(McpSession session, Scenario scenario, TransferHttp http) throws Exception {
        String project = scenario.projectId();
        prepare(scenario, MILESTONE, "M2", "M3");
        String author = scenario.actorWith("coverage", "test_upload");
        String one = TestCaseCalls.create(session, project, "UNIT", "Acme one", "milestones", List.of(MILESTONE, "M2", "M3"));
        scenario.bean(ProjectAttributeService.class).set(project, List.of(new ProjectAttrInput("coverage_line_min", List.of("80"), null)),
                null, TestOwners.OWNER);
        record(session, http, author, project, MILESTONE, file(result(one, "PASS"), coverage(1000, 799, 10, 5)));
        String run = record(session, http, author, project, "M2", file(result(one, "PASS"), coverage(1000, 805, 10, 4))).runId();

        TestOutputs.Tests runs = session.ok("ledger_tests", Map.of("project", project, "view", "runs", "milestone", "M2"),
                TestOutputs.Tests.class);

        TestOutputs.MilestoneCoverage coverage = Objects.requireNonNull(runs.coverage());
        assertThat(coverage.standing()).isEqualTo("MET");
        assertThat(coverage.linesMinimum()).isEqualTo(80);
        assertThat(coverage.branchesMinimum()).isNull();
        assertThat(coverage.runId()).isEqualTo(run);
        TestOutputs.Coverage latest = Objects.requireNonNull(coverage.latest());
        assertThat(latest.commit()).isEqualTo("b".repeat(40));
        assertThat(latest.linesCovered()).isEqualTo(805);
        assertThat(latest.linesPercent()).isEqualByComparingTo("80.5");
        TestOutputs.EarlierCoverage previous = Objects.requireNonNull(coverage.previous());
        assertThat(previous.milestone()).isEqualTo(MILESTONE);
        assertThat(previous.linesChange()).isEqualByComparingTo("0.6");
        assertThat(previous.branchesChange()).isEqualByComparingTo("-10.0");
        assertThat(Objects.requireNonNull(session.ok("ledger_tests", Map.of("project", project, "view", "run", "id", run),
                TestOutputs.Tests.class).run()).coverage()).isEqualTo(latest);

        TestOutputs.MilestoneCoverage none = Objects.requireNonNull(session.ok("ledger_tests", Map.of("project", project, "view",
                "runs", "milestone", "M3"), TestOutputs.Tests.class).coverage());
        assertThat(none.standing()).isEqualTo("NOT_REPORTED");
        assertThat(none.latest()).isNull();
        // a file whose coverage does not add up leaves neither a published run nor a coverage behind
        byte[] broken = file(result(one, "PASS"), coverage(10, 11, 0, 0));
        WriteOutputs.TestUpload upload = Objects.requireNonNull(session.ok("ledger_test_results", Calls.write(author, "project_id",
                project, "milestone", "M3", "run_key", "broken", "upload", Map.of("size", broken.length, "sha256",
                        AttachmentCalls.sha256(broken), "format", "TEST_NDJSON")), WriteOutputs.TestResultsRecorded.class).upload());
        assertThat(http.post(upload.ticket(), Chunk.ofTestFile(upload.ingestId(), 0, broken)).statusCode()).isEqualTo(200);
        session.failed("ledger_test_results", Calls.write(author, "project_id", project, "ingest_id", upload.ingestId()));
        assertThat(Objects.requireNonNull(session.ok("ledger_tests", Map.of("project", project, "view", "runs", "milestone", "M3"),
                TestOutputs.Tests.class).coverage()).standing()).isEqualTo("NOT_REPORTED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10343")
    @Test
    @DisplayName("with background=true the call is answered while the work waits, the same call sent again ends in the usual answer, and a call without a file does not take it")
    void theSameCallAsksForWorkInTheBackground(McpSession session, Scenario scenario, TransferHttp http) throws Exception {
        String project = scenario.projectId();
        prepare(scenario, MILESTONE);
        String author = scenario.actorWith("ingest", "test_sync");
        byte[] manifest = manifest(TestCaseCalls.create(session, project, "UNIT", "Acme one"),
                TestCaseCalls.create(session, project, "UNIT", "Acme two"));
        WriteOutputs.TestUpload upload = Objects.requireNonNull(session.ok("ledger_test_sync", Calls.write(author, "project_id",
                project, "milestone", MILESTONE, "upload", uploadOf(manifest)), WriteOutputs.TestSynced.class).upload());
        assertThat(http.post(upload.ticket(), Chunk.ofTestFile(upload.ingestId(), 0, manifest)).statusCode()).isEqualTo(200);

        Map<String, Object> call = Calls.write(author, "project_id", project, "ingest_id", upload.ingestId(), "background", true);
        WriteOutputs.TestSynced first = session.ok("ledger_test_sync", call, WriteOutputs.TestSynced.class);
        assertThat(first.status()).isNull();
        assertThat(first.tests()).isZero();
        assertThat(Objects.requireNonNull(first.background()).state()).isEqualTo("WAITING");

        WriteOutputs.TestSynced synced = Awaitility.await("the end of the work").atMost(Duration.ofSeconds(30))
                .until(() -> session.ok("ledger_test_sync", call, WriteOutputs.TestSynced.class), answer -> answer.background() == null);
        assertThat(synced.status()).isEqualTo(WriteStatus.COMMITTED);
        assertThat(synced.linkedCases()).isEqualTo(2);
        assertThat(Objects.requireNonNull(synced.upload()).state()).isEqualTo("PARSED");

        session.refused("ledger_test_sync", Calls.write(author, "project_id", project, "milestone", MILESTONE, "upload",
                uploadOf(manifest), "background", true), "ingest_id", "is required when background is set");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10478")
    @Test
    @DisplayName("ledger_test_results with background=true is answered while the work waits, names the run it fills, and the same "
            + "call sent again ends in the published run; a call without a file does not take it")
    void theSameCallPublishesInTheBackground(McpSession session, Scenario scenario, TransferHttp http) throws Exception {
        String project = scenario.projectId();
        prepare(scenario, MILESTONE);
        String author = scenario.actorWith("ingest", "test_upload");
        String one = TestCaseCalls.create(session, project, "UNIT", "Acme one", "milestones", List.of(MILESTONE));
        byte[] bytes = file(result(one, "PASS"));
        WriteOutputs.TestUpload upload = Objects.requireNonNull(stage(session, author, project, bytes).upload());
        assertThat(http.post(upload.ticket(), Chunk.ofTestFile(upload.ingestId(), 0, bytes)).statusCode()).isEqualTo(200);

        Map<String, Object> call = Calls.write(author, "project_id", project, "ingest_id", upload.ingestId(), "background", true);
        WriteOutputs.TestResultsRecorded first = session.ok("ledger_test_results", call, WriteOutputs.TestResultsRecorded.class);
        assertThat(first.status()).isNull();
        assertThat(first.runKey()).isEqualTo("ci-1");
        assertThat(Objects.requireNonNull(first.background()).state()).isEqualTo("WAITING");
        assertThat(first.login()).isEqualTo("ledger_author");

        WriteOutputs.TestResultsRecorded published = Awaitility.await("the end of the work").atMost(Duration.ofSeconds(30))
                .until(() -> session.ok("ledger_test_results", call, WriteOutputs.TestResultsRecorded.class),
                        answer -> answer.background() == null);
        assertThat(published.status()).isEqualTo(WriteStatus.COMMITTED);
        assertThat(published.state()).isEqualTo("PUBLISHED");
        assertThat(published.pass()).isEqualTo(1);
        assertThat(published.met()).isEqualTo(1);

        session.refused("ledger_test_results", Calls.write(author, "project_id", project, "milestone", MILESTONE, "run_key", "ci-2",
                "upload", Map.of("size", bytes.length, "sha256", AttachmentCalls.sha256(bytes), "format", "TEST_NDJSON"),
                "background", true), "ingest_id", "is required when background is set");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9683")
    @Test
    @DisplayName("TCM-MCP-11: a manifest staged for the union of milestone, milestone_ids and milestones is synced by ingest_id alone into each of them once, and into no other milestone")
    void aStagedManifestKeepsEveryTargetMilestone(McpSession session, Scenario scenario, TransferHttp http)
            throws Exception {
        String project = scenario.projectId();
        prepare(scenario, MILESTONE, "M2", "M3", "M4");
        Map<String, String> ids = new LinkedHashMap<>();
        scenario.bean(MilestoneService.class).list(project, true)
                .forEach(milestone -> ids.put(milestone.name(), milestone.id()));
        String author = scenario.actorWith("ingest", "test_sync", "test_upload");
        byte[] manifest = manifest(TestCaseCalls.create(session, project, "UNIT", "Acme one"),
                TestCaseCalls.create(session, project, "UNIT", "Acme two"));

        // M1 is named twice, by its name and by its id
        WriteOutputs.TestSynced staged = session.ok("ledger_test_sync", Calls.write(author, "project_id", project,
                "milestone", MILESTONE, "milestone_ids", List.of(ids.get("M2"), ids.get(MILESTONE)), "milestones",
                List.of("M3"), "upload", uploadOf(manifest)), WriteOutputs.TestSynced.class);
        WriteOutputs.TestUpload upload = Objects.requireNonNull(staged.upload());
        assertThat(http.post(upload.ticket(), Chunk.ofTestFile(upload.ingestId(), 0, manifest)).statusCode())
                .isEqualTo(200);

        WriteOutputs.TestSynced synced = publishManifest(session, author, project, upload);

        assertThat(synced.milestoneIds()).containsExactlyInAnyOrder(ids.get(MILESTONE), ids.get("M2"), ids.get("M3"));
        assertThat(synced.linkedCases()).isEqualTo(2);
        assertThat(synced.milestoneLinked()).as("two cases in each of three milestones").isEqualTo(6);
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
