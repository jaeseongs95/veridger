// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestClock;
import org.veridger.application.support.TestRuns;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestIngestFlow;
import org.veridger.application.write.TestIngestReaper;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.UploadInput;
import org.veridger.application.write.TestResultsFlow;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncFlow;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.database.repository.LinkedTestRepository;
import org.veridger.database.repository.LinkedTestRepository.LinkedTest;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.TestOwners;

/**
 * A manifest that comes as a file over HTTP: staging it with {@code upload} of {@code ledger_test_sync}, receiving its chunks
 * under the grant {@code test_sync}, syncing its suite from it with {@code ingest_id}, a manifest that is refused, and one left
 * past its time. Every test uses an author of its own, because the limit of staged files of an author counts in every project
 * of the context.
 */
@VeridgerKind("INT")
@AttachmentContext
class TestManifestIngestTest {

    private static final String MILESTONE = "15.1.0";
    private static final String HEADER = "{\"format_version\":3,\"kind\":\"header\",\"tool\":\"acme-discovery\","
            + "\"suite\":\"acme\"}\n";

    private static void enable(Scenario s) {
        TestRuns.enable(s, MILESTONE);
    }

    /** The line of a unit test that checks the cases with these numbers. */
    private static String testLine(String name, String... caseIds) {
        String numbers = String.join(",", Stream.of(caseIds).map(id -> "\"" + id + "\"").toList());
        return "{\"format_version\":3,\"kind\":\"test\",\"name\":\"" + name
                + "\",\"case_kind\":\"UNIT\",\"case_ids\":[" + numbers + "],\"framework\":\"junit\"}";
    }

    /** The line of the test of a new case, both of the same name. */
    private static String linked(Scenario s, String name) {
        return testLine(name, TestRuns.newCase(s, name).id());
    }

    private static String resultLine(String caseId) {
        return "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"" + caseId + "\",\"outcome\":\"PASS\"}";
    }

    private static byte[] manifest(List<String> lines) {
        StringBuilder text = new StringBuilder(HEADER);
        lines.forEach(line -> text.append(line).append('\n'));
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static TestSyncCommand staging(Scenario s, UploadInput upload) {
        return new TestSyncCommand(UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, null, null, null, null,
                upload, null, null, Scenario.REASON);
    }

    private static TestSyncResult stage(Scenario s, String actor, byte[] bytes) {
        return s.bean(TestSyncFlow.class).sync(actor, staging(s,
                new UploadInput((long) bytes.length, Sha256.ofBytes(bytes).hex(), null)));
    }

    private static void send(Scenario s, String actor, String ingestId, long sequence, byte[] chunk) {
        s.bean(TestIngestFlow.class).receive(AuthorId.of(actor), ingestId, sequence, chunk, Sha256.ofBytes(chunk).hex());
    }

    private static TestSyncResult sync(Scenario s, String actor, String ingestId) {
        return s.bean(TestSyncFlow.class).sync(actor, new TestSyncCommand(UUID.randomUUID().toString(), s.projectId(),
                null, null, null, null, null, null, null, ingestId, "commit abc", Scenario.REASON));
    }

    /** Stages the manifest and sends it whole in one chunk; answers the ingest id. */
    private static String staged(Scenario s, String actor, byte[] bytes) {
        String ingestId = Objects.requireNonNull(stage(s, actor, bytes).upload()).ingestId();
        send(s, actor, ingestId, 0, bytes);
        return ingestId;
    }

    private static TestResultsResult stageResults(Scenario s, String actor, String runKey, byte[] bytes) {
        return s.bean(TestResultsFlow.class).record(actor, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE, runKey, "linux", null,
                new UploadInput((long) bytes.length, Sha256.ofBytes(bytes).hex(), "TEST_NDJSON"), null, Scenario.REASON));
    }

    /** Reads the file of results and publishes its run. */
    private static TestResultsResult publishResults(Scenario s, String actor, String ingestId) {
        return s.bean(TestResultsFlow.class).record(actor, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE, null, null, null, null, ingestId, Scenario.REASON));
    }

    private static String column(Scenario s, String column, String id) {
        return s.ctx().jdbc().sql("SELECT " + column + " FROM test_ingest WHERE id = ?").param(id).query(String.class)
                .single();
    }

    /** The tests that the suite of the manifests of this class holds. */
    private static List<LinkedTest> suite(Scenario s) {
        return s.bean(LinkedTestRepository.class).ofSuite(s.projectId(), "acme");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8743")
    @Test
    @DisplayName("TCM-UPL-11: a manifest of more than 200 tests is staged, sent under test_sync alone and synced as the suite its header names; staging it again answers the staged file, and syncing it again changes nothing")
    void aLargeManifestComesAsAFile(Scenario s) {
        enable(s);
        String author = s.actorWith("test_sync");
        List<String> names = IntStream.rangeClosed(1, 250).mapToObj(i -> "acme::c" + i).toList();
        List<String> cases = TestRuns.newCases(s, names);
        List<String> lines = new ArrayList<>(IntStream.range(0, names.size())
                .mapToObj(i -> testLine(names.get(i), cases.get(i))).toList());
        lines.add(testLine("acme::bare"));
        lines.add(linked(s, "acme::off").replace("\"framework\":\"junit\"}", "\"framework\":\"junit\",\"disabled\":true}"));
        byte[] bytes = manifest(lines);

        TestSyncResult begun = stage(s, author, bytes);
        assertThat(begun.suite()).isNull();
        assertThat(begun.tests()).isZero();
        assertThat(begun.historyId()).isNull();
        var begunUpload = Objects.requireNonNull(begun.upload());
        assertThat(begunUpload.state()).isEqualTo("STAGED");
        assertThat(begunUpload.format()).isEqualTo("MANIFEST_NDJSON");
        assertThat(begunUpload.stagedUntil()).isEqualTo(s.ctx().clock().instant().plus(Duration.ofHours(24)));
        String ingestId = begunUpload.ingestId();
        assertThat(Objects.requireNonNull(stage(s, author, bytes).upload()).ingestId()).isEqualTo(ingestId);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_ingest WHERE project_id = ?").param(s.projectId()).query(Long.class).single()).isEqualTo(1);

        // the chunks of a manifest need test_sync, not test_upload
        send(s, author, ingestId, 0, Arrays.copyOfRange(bytes, 0, 100));
        send(s, author, ingestId, 1, Arrays.copyOfRange(bytes, 100, bytes.length));

        TestSyncResult synced = sync(s, author, ingestId);
        assertThat(synced.suite()).isEqualTo("acme");
        assertThat(synced.tests()).isEqualTo(252);
        assertThat(synced.linkedCases()).isEqualTo(251);
        assertThat(synced.unnumberedTests()).containsExactly(new TestSyncResult.UnnumberedTest("acme::bare", "UNIT"));
        assertThat(synced.milestoneLinked()).isEqualTo(251);
        assertThat(synced.milestoneDisabled()).as("the one test declared disabled links its case disabled").isEqualTo(1);
        assertThat(synced.milestoneIds()).hasSize(1);
        assertThat(synced.historyId()).isNotNull();
        var syncedUpload = Objects.requireNonNull(synced.upload());
        assertThat(syncedUpload.ingestId()).isEqualTo(ingestId);
        assertThat(syncedUpload.state()).isEqualTo("PARSED");
        assertThat(column(s, "state", ingestId)).isEqualTo("PARSED");
        assertThat(suite(s)).hasSize(251);
        long summaryVersion = s.ctx().jdbc().sql("SELECT version FROM test_ms_summary WHERE project_id = ?").param(s.projectId()).query(Long.class).single();

        TestSyncResult again = sync(s, author, ingestId);
        assertThat(again.linkedCases()).isEqualTo(251);
        assertThat(again.milestoneLinked()).isZero();
        assertThat(again.milestoneDisabled()).as("nothing was disabled by the repeated sync").isZero();
        assertThat(again.unlinkedCases()).isZero();
        assertThat(again.historyId()).as("a sync that changes nothing writes no history").isNull();
        assertThat(Objects.requireNonNull(again.upload()).state()).isEqualTo("PARSED");
        assertThat(s.ctx().jdbc().sql("SELECT version FROM test_ms_summary WHERE project_id = ?").param(s.projectId()).query(Long.class).single())
                .as("the summary of the milestone is not touched").isEqualTo(summaryVersion);
        assertThat(s.testCaseCountInProject()).as("a sync creates no case").isEqualTo(251);
        assertThat(s.testCaseMilestoneCountInProject())
                .isEqualTo(251);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8744")
    @Test
    @DisplayName("TCM-UPL-12: a manifest that holds a result, or whose bytes are not the declared file, syncs nothing and fails with the problem and its line; a manifest is not a file of results, a suite is given with inline tests only, and a file of results is not a manifest")
    void aRefusedManifestSyncsNothing(Scenario s) {
        enable(s);
        String author = s.actorWith("test_sync", "test_upload");
        String one = TestRuns.newCase(s, "acme::one").id();
        byte[] good = manifest(List.of(testLine("acme::one", one)));
        String ingestId = staged(s, author, manifest(List.of(testLine("acme::one", one), resultLine(one))));

        var refused = Expect.failure(() -> sync(s, author, ingestId), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(refused).reason()).isEqualTo(ValidationReason.TEST_FILE_INVALID);
        assertThat(Expect.firstIssue(refused).reasonArgs()).containsExactly("NOT_MANIFEST", "3");
        assertThat(column(s, "state", ingestId)).isEqualTo("FAILED");
        assertThat(column(s, "error_text", ingestId)).isEqualTo("NOT_MANIFEST");
        assertThat(suite(s)).isEmpty();
        assertThat(s.testCaseMilestoneCountInProject()).isZero();
        var again = Expect.failure(() -> sync(s, author, ingestId), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(again).reason()).isEqualTo(ValidationReason.TEST_INGEST_STATE);

        byte[] sent = manifest(List.of(testLine("acme::two", one)));
        String mismatch = Objects.requireNonNull(s.bean(TestSyncFlow.class).sync(author, staging(s,
                new UploadInput((long) sent.length, Sha256.ofBytes(good).hex(), "MANIFEST_NDJSON"))).upload()).ingestId();
        send(s, author, mismatch, 0, sent);
        var hash = Expect.failure(() -> sync(s, author, mismatch), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(hash).reasonArgs()).first().isEqualTo("HASH_MISMATCH");
        assertThat(column(s, "state", mismatch)).isEqualTo("FAILED");

        // a manifest is not published as a run, and its header names the suite
        Expect.fails(() -> publishResults(s, author, mismatch), LookupCode.NOT_FOUND);
        UploadInput upload = new UploadInput((long) good.length, Sha256.ofBytes(good).hex(), null);
        var named = Expect.failure(() -> s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, null, null, "acme", null, upload, null, null,
                Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(named).path()).isEqualTo("suite");
        assertThat(Expect.firstIssue(named).reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);
        var format = Expect.failure(() -> s.bean(TestSyncFlow.class).sync(author, staging(s,
                new UploadInput((long) good.length, Sha256.ofBytes(good).hex(), "TEST_NDJSON"))),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(format).path()).isEqualTo("upload.format");
        var both = Expect.failure(() -> s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, null, null, "acme",
                TestRuns.tests(s, "acme::one"), null, mismatch, null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(both).reason()).isEqualTo(ValidationReason.MUST_BE_EXACTLY_ONE_OF);

        // a file of results is not read as a manifest
        TestRuns.sync(s, MILESTONE, "acme::one");
        String resultsFile = Objects.requireNonNull(stageResults(s, author, "ci-m", manifest(List.of(resultLine(one))))
                .upload()).ingestId();
        Expect.fails(() -> sync(s, author, resultsFile), LookupCode.NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10003")
    @Test
    @DisplayName("a manifest of an earlier format version is refused as a version the server does not read, and syncs nothing")
    void anEarlierFormatVersionIsRefused(Scenario s) {
        enable(s);
        String author = s.actorWith("test_sync");
        String ingestId = staged(s, author, """
                {"format_version":2,"kind":"header","tool":"acme-discovery"}
                {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"acme::one","title":"One","purpose":"One"}
                """.getBytes(StandardCharsets.UTF_8));
        var refused = Expect.failure(() -> sync(s, author, ingestId), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(refused).reasonArgs()).containsExactly("UNKNOWN_FORMAT_VERSION", "1");
        assertThat(column(s, "error_text", ingestId)).isEqualTo("UNKNOWN_FORMAT_VERSION");
        assertThat(suite(s)).isEmpty();
        assertThat(s.testCaseCountInProject()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8745")
    @Test
    @DisplayName("TCM-UPL-13: a manifest past abandon-after is not read, even before the reaper ran; the reaper gives it up and deletes its bytes, and another author cannot send its chunks")
    void aManifestPastItsTime(Scenario s) {
        enable(s);
        String author = s.actorWith("test_sync");
        String uploader = s.actorWith("test_upload");
        byte[] bytes = manifest(List.of(linked(s, "acme::t1"), linked(s, "acme::t2")));
        try {
            TestSyncResult begun = stage(s, author, bytes);
            var begunUpload = Objects.requireNonNull(begun.upload());
            String ingestId = begunUpload.ingestId();
            Expect.fails(() -> send(s, uploader, ingestId, 0, bytes), LookupCode.NOT_FOUND);
            send(s, author, ingestId, 0, bytes);

            s.ctx().clock().set(Objects.requireNonNull(begunUpload.stagedUntil()).plusSeconds(1));
            Expect.fails(() -> sync(s, author, ingestId), ConflictCode.ARTIFACT_EXPIRED);
            assertThat(column(s, "state", ingestId)).isEqualTo("STAGED");
            s.bean(TestIngestReaper.class).reap();
            assertThat(column(s, "state", ingestId)).isEqualTo("PURGED");
            assertThat(column(s, "error_text", ingestId)).isEqualTo("ABANDONED");
            assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_ingest_file WHERE ingest_id = ?").param(ingestId).query(Long.class).single()).isZero();
            assertThat(suite(s)).isEmpty();
        } finally {
            s.ctx().clock().set(TestClock.START);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10004")
    @Test
    @DisplayName("TCM-UPL-14: staging a manifest with multiple milestones preserves them through ingest_id sync")
    void multiMilestonePreservedThroughStagedIngest(Scenario s) {
        enable(s);
        s.ensureMilestone("15.2.0");
        String author = s.actorWith("test_sync");
        byte[] bytes = manifest(List.of(linked(s, "multi::keep1"), linked(s, "multi::keep2")));

        TestSyncResult staged = s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(
                UUID.randomUUID().toString(), s.projectId(), null, null, null, List.of(MILESTONE, "15.2.0"), null, null,
                new UploadInput((long) bytes.length, Sha256.ofBytes(bytes).hex(), "MANIFEST_NDJSON"), null, null,
                Scenario.REASON));
        assertThat(staged.milestoneIds()).hasSize(2);
        String ingestId = Objects.requireNonNull(staged.upload()).ingestId();
        send(s, author, ingestId, 0, bytes);

        TestSyncResult synced = sync(s, author, ingestId);
        assertThat(synced.milestoneIds()).containsExactlyInAnyOrderElementsOf(staged.milestoneIds());
        assertThat(synced.linkedCases()).isEqualTo(2);
        assertThat(synced.milestoneLinked()).isEqualTo(4);
    }

    /**
     * What the JUnit 5 discovery wrote for a class with a plain, a parameterized, a repeated and a disabled test, two test
     * factories, and a nested class, in which one test has no number. The two files are kept as text, because this module does
     * not depend on the adapter; the numbers are those of the cases that the test writes first.
     */
    private static final String DISCOVERED = """
            {"format_version":3,"kind":"header","tool":"veridger-junit5-discovery","tool_version":"18.0.0","suite":"acme"}
            {"format_version":3,"kind":"test","name":"org.example.shop.CartSuite.repeated()","case_kind":"UNIT","case_ids":["CODE-TC-UNIT-0001"],"framework":"junit5","path":"src/test/java/org/example/shop/CartSuite.java"}
            {"format_version":3,"kind":"test","name":"org.example.shop.CartSuite.discounts()","case_kind":"UNIT","case_ids":["CODE-TC-UNIT-0002","CODE-TC-UNIT-0003"],"framework":"junit5","path":"src/test/java/org/example/shop/CartSuite.java"}
            {"format_version":3,"kind":"test","name":"org.example.shop.CartSuite.empty()","case_kind":"UNIT","case_ids":[],"framework":"junit5","path":"src/test/java/org/example/shop/CartSuite.java"}
            {"format_version":3,"kind":"test","name":"org.example.shop.CartSuite.later()","case_kind":"UNIT","case_ids":["CODE-TC-UNIT-0004"],"framework":"junit5","path":"src/test/java/org/example/shop/CartSuite.java","disabled":true}
            {"format_version":3,"kind":"test","name":"org.example.shop.CartSuite.quantities(int)","case_kind":"UNIT","case_ids":["CODE-TC-UNIT-0005"],"framework":"junit5","path":"src/test/java/org/example/shop/CartSuite.java"}
            {"format_version":3,"kind":"test","name":"org.example.shop.CartSuite$Coupons.codes()","case_kind":"UNIT","case_ids":["CODE-TC-UNIT-0006"],"framework":"junit5","path":"src/test/java/org/example/shop/CartSuite.java"}
            """;

    /**
     * What the JUnit 5 listener wrote for a run of the same class: one result for each number, with the parts of its test,
     * and none for the test that is disabled in the source, which only the manifest names.
     */
    private static final String RAN = """
            {"format_version":3,"kind":"header","tool":"veridger-junit5-adapter","tool_version":"18.0.0","suite":"acme","variant":"linux"}
            {"format_version":3,"kind":"result","case_id":"CODE-TC-UNIT-0001","outcome":"PASS","duration_ms":3,"part_count":2,"parts":[{"name":"repetition 1 of 2","outcome":"PASS","duration_ms":1},{"name":"repetition 2 of 2","outcome":"PASS","duration_ms":2}]}
            {"format_version":3,"kind":"result","case_id":"CODE-TC-UNIT-0002","outcome":"PASS","duration_ms":0}
            {"format_version":3,"kind":"result","case_id":"CODE-TC-UNIT-0003","outcome":"PASS","duration_ms":0}
            {"format_version":3,"kind":"result","case_id":"CODE-TC-UNIT-0005","outcome":"FAIL","duration_ms":3,"message":"expected 2 but was 3","part_count":2,"parts":[{"name":"[1] 1","outcome":"PASS","duration_ms":1},{"name":"[2] 2","outcome":"FAIL","duration_ms":2,"message":"expected 2 but was 3"}]}
            {"format_version":3,"kind":"result","case_id":"CODE-TC-UNIT-0006","outcome":"PASS","duration_ms":0}
            """;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10005")
    @Test
    @DisplayName("The results of a run of a class are all taken after the manifest that the discovery made of the same class was synced, the runs of a parameterized or repeated test as one result of its case with its parts")
    void aRunOfTheDiscoveredClassIsTakenWhole(Scenario s) {
        enable(s);
        String author = s.actorWith("test_sync", "test_upload");
        IntStream.rangeClosed(1, 6).forEach(i -> TestRuns.newCase(s, "Cart case " + i));
        TestSyncResult synced = sync(s, author, staged(s, author,
                DISCOVERED.replace("CODE", s.code()).getBytes(StandardCharsets.UTF_8)));
        assertThat(synced.linkedCases()).isEqualTo(6);
        assertThat(synced.milestoneDisabled()).isEqualTo(1);
        assertThat(synced.unnumberedTests())
                .containsExactly(new TestSyncResult.UnnumberedTest("org.example.shop.CartSuite.empty()", "UNIT"));

        byte[] results = RAN.replace("CODE", s.code()).getBytes(StandardCharsets.UTF_8);
        String ingestId = Objects.requireNonNull(stageResults(s, author, "discovered-run", results).upload()).ingestId();
        send(s, author, ingestId, 0, results);
        TestResultsResult published = publishResults(s, author, ingestId);

        assertThat(published.state()).isEqualTo("PUBLISHED");
        assertThat(List.of(published.pass(), published.fail(), published.error(), published.skip()))
                .containsExactly(4, 1, 0, 0);
        assertThat(s.ctx().jdbc().sql("SELECT substr(case_id, length(case_id) - 3) || ' ' || outcome || ' ' || part_count "
                + "FROM test_result WHERE run_id = ?").param(published.runId()).query(String.class).list())
                .containsExactlyInAnyOrder("0001 PASS 2", "0002 PASS 1", "0003 PASS 1", "0005 FAIL 2", "0006 PASS 1");
        assertThat(s.ctx().jdbc().sql("SELECT variant || ' ' || part_name || ' ' || outcome FROM test_result_part "
                + "WHERE run_id = ? AND case_id = ?").params(published.runId(), s.code() + "-TC-UNIT-0005")
                .query(String.class).list()).contains("linux [2] 2 FAIL");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10006")
    @Test
    @DisplayName("TCM-UPL-15: file manifest ingest preserves every v3 field of a test (name, kind, numbers, framework, path, disabled)")
    void fileManifestPreservesEveryV3Field(Scenario s) {
        enable(s);
        String author = s.actorWith("test_sync");
        String first = TestRuns.newCase(s, "First").id();
        String second = TestRuns.newCase(s, "Second").id();
        String fullLine = "{\"format_version\":3,\"kind\":\"test\",\"name\":\"shop.CartTest.adds(int)\",\"case_kind\":\"UNIT\","
                + "\"case_ids\":[\"" + first + "\",\"" + second + "\"],\"framework\":\"junit5\","
                + "\"path\":\"src/test/CartTest.java\",\"disabled\":true}";
        sync(s, author, staged(s, author, manifest(List.of(fullLine))));
        assertThat(suite(s)).containsExactlyInAnyOrder(
                new LinkedTest(first, "acme", "shop.CartTest.adds(int)", "junit5", "src/test/CartTest.java", true),
                new LinkedTest(second, "acme", "shop.CartTest.adds(int)", "junit5", "src/test/CartTest.java", true));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7400")
    @Test
    @DisplayName("TCM-UPL-16: invalid results upload transitions test_ingest to FAILED_IMPORT in PostgreSQL with WRONG_FORMAT problem")
    void invalidResultsUploadMarksIngestFailedImportInDatabase(Scenario s) {
        enable(s);
        String author = s.actorWith("test_upload");
        TestRuns.sync(s, MILESTONE, "upl::seed");
        byte[] badXml = "<testsuite/>".getBytes(StandardCharsets.UTF_8);
        TestResultsResult stagedRes = stageResults(s, author, "bad-run-key", badXml);
        String ingestId = Objects.requireNonNull(stagedRes.upload()).ingestId();
        send(s, author, ingestId, 0, badXml);

        var err = Expect.failure(() -> publishResults(s, author, ingestId), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(err).reason()).isEqualTo(ValidationReason.TEST_FILE_INVALID);
        assertThat(Expect.firstIssue(err).reasonArgs()).contains("WRONG_FORMAT");
        assertThat(column(s, "state", ingestId)).isEqualTo("FAILED");
        assertThat(column(s, "error_text", ingestId)).isEqualTo("WRONG_FORMAT");
        assertThat(s.ctx().jdbc().sql("SELECT state FROM test_run WHERE id = ?")
                .param(stagedRes.runId()).query(String.class).single()).isEqualTo("FAILED_IMPORT");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10007")
    @Test
    @DisplayName("a refusal that is not about the file, too many milestones or one that is closed, leaves the manifest staged, and the same file is synced afterwards")
    void aRefusedArgumentLeavesTheManifestStaged(Scenario s) {
        enable(s);
        String author = s.actorWith("test_sync");
        String ingestId = staged(s, author, manifest(List.of(linked(s, "acme::one"))));
        MilestoneService milestones = s.bean(MilestoneService.class);
        String milestoneId = milestones.list(s.projectId(), true).stream()
                .filter(m -> MILESTONE.equals(m.name())).findFirst().orElseThrow().id();

        List<String> tooMany = Collections.nCopies(TestCaseSaveCommand.MAX_MILESTONES + 1, MILESTONE);
        Expect.refused(() -> s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(UUID.randomUUID().toString(),
                s.projectId(), null, null, null, tooMany, null, null, null, ingestId, null, Scenario.REASON)),
                "milestone_ids", ValidationReason.MUST_HOLD_ITEMS, "0", Integer.toString(TestCaseSaveCommand.MAX_MILESTONES));
        assertThat(column(s, "state", ingestId)).isEqualTo("STAGED");
        milestones.changeStatus(s.projectId(), s.readMilestone(milestoneId), MilestoneStatus.CLOSED, true, TestOwners.OWNER);
        Expect.fails(() -> sync(s, author, ingestId), TransitionCode.MILESTONE_NOT_ACTIVE);
        assertThat(column(s, "state", ingestId)).isEqualTo("STAGED");

        milestones.changeStatus(s.projectId(), s.readMilestone(milestoneId), MilestoneStatus.ACTIVE, true, TestOwners.OWNER);
        assertThat(sync(s, author, ingestId).linkedCases()).isEqualTo(1);
        assertThat(column(s, "state", ingestId)).isEqualTo("PARSED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7401")
    @Test
    @DisplayName("TCM-UPL-17: semantic manifest sync rejection (e.g. a number that the project does not have) transitions test_ingest to FAILED and immediately frees the project staging slot; expired staged files do not block new uploads before reaping")
    void semanticManifestRejectionMarksFailedAndFreesProjectStagingSlot(Scenario s) {
        enable(s);
        String author = s.actorWith("test_sync", "test_upload");
        String caseId = TestRuns.newCase(s, "acme::one").id();
        String line = testLine("acme::one", caseId);
        String unknown = s.code() + "-TC-UNIT-9999";
        String failedIngest = staged(s, author, manifest(List.of(testLine("acme::one", unknown))));

        var err = Expect.failure(() -> sync(s, author, failedIngest), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(err).path()).isEqualTo("tests");
        assertThat(Expect.firstIssue(err).reason()).isEqualTo(ValidationReason.TEST_CASES_NOT_FOUND);
        assertThat(Expect.firstIssue(err).reasonArgs()).containsExactly(unknown + " (acme::one)", "0");
        assertThat(column(s, "state", failedIngest)).isEqualTo("FAILED");
        assertThat(column(s, "error_text", failedIngest)).isEqualTo("BAD_FIELD");
        assertThat(suite(s)).isEmpty();

        // Project staging slot is immediately free for a corrected manifest and subsequent result upload.
        String nextIngest = staged(s, author, manifest(List.of(line)));
        assertThat(sync(s, author, nextIngest).linkedCases()).isEqualTo(1);
        assertThat(column(s, "state", nextIngest)).isEqualTo("PARSED");

        var stagedUpload = Objects.requireNonNull(stageResults(s, author, "post-fix-run",
                manifest(List.of(resultLine(caseId)))).upload());
        assertThat(stagedUpload.state()).isEqualTo("STAGED");

        // Expired STAGED upload must not block a new upload even before TestIngestReaper runs.
        try {
            s.ctx().clock().set(Objects.requireNonNull(stagedUpload.stagedUntil()).plusSeconds(1));
            TestSyncResult fresh = stage(s, author, manifest(List.of(testLine("acme::after-expiry"))));
            assertThat(Objects.requireNonNull(fresh.upload()).state()).isEqualTo("STAGED");
        } finally {
            s.ctx().clock().set(TestClock.START);
        }
    }
}
