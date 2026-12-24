// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.apptest.Refusals.failedWith;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestClock;
import org.veridger.application.support.TestRuns;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.application.write.TestIngestFlow;
import org.veridger.application.write.TestIngestFlow.Progress;
import org.veridger.application.write.TestIngestReaper;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.UploadInput;
import org.veridger.application.write.TestResultsFlow;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.TestOwners;

/**
 * Results of a run that come as a file over HTTP: staging the file with {@code upload}, receiving its chunks in order, reading
 * and publishing it with {@code ingest_id}, a file that is refused, a plan that moved on, and the purge of files left behind.
 * Every test uses an author of its own, because the limit of staged files of an author counts in every project of the context.
 */
@VeridgerKind("INT")
@AttachmentContext
class TestIngestCoreTest {

    private static final String MILESTONE = "15.1.0";
    private static final String HEADER = "{\"format_version\":3,\"kind\":\"header\",\"tool\":\"acme-runner\","
            + "\"suite\":\"backend\"}\n";

    private static void enable(Scenario s, String... titles) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, titles);
    }

    private static byte[] file(String... lines) {
        StringBuilder text = new StringBuilder(HEADER);
        for (String line : lines) {
            text.append(line).append('\n');
        }
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** The result line of the case with this title. */
    private static String result(Scenario s, String title, String outcome) {
        return line(TestRuns.caseId(s, title), outcome);
    }

    private static String line(String caseId, String outcome) {
        return "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"" + caseId + "\",\"outcome\":\"" + outcome
                + "\"}";
    }

    private static TestResultsResult stage(Scenario s, String actor, String runKey, byte[] bytes) {
        return s.bean(TestResultsFlow.class).record(actor, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE, runKey, "linux", null,
                new UploadInput((long) bytes.length, Sha256.ofBytes(bytes).hex(), "TEST_NDJSON"), null, Scenario.REASON));
    }

    private static Progress send(Scenario s, String actor, String ingestId, long sequence, byte[] chunk) {
        return s.bean(TestIngestFlow.class).receive(AuthorId.of(actor), ingestId, sequence, chunk,
                Sha256.ofBytes(chunk).hex());
    }

    private static TestResultsResult publish(Scenario s, String actor, String ingestId) {
        return s.bean(TestResultsFlow.class).record(actor, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE, null, null, null, null, ingestId, Scenario.REASON));
    }

    /** Stages the file under the run key and sends it whole in one chunk; answers the ingest id. */
    private static String staged(Scenario s, String actor, String runKey, byte[] bytes) {
        String ingestId = Objects.requireNonNull(stage(s, actor, runKey, bytes).upload()).ingestId();
        send(s, actor, ingestId, 0, bytes);
        return ingestId;
    }

    private static String state(Scenario s, String table, String id) {
        return s.ctx().jdbc().sql("SELECT state FROM " + table + " WHERE id = ?").param(id).query(String.class).single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8734")
    @Test
    @DisplayName("TCM-UPL-01: a staged file takes its chunks in order, a resent last chunk answers where it stands, the file is read and the run published once; the same call and the same run key with the same file answer it again")
    void stageSendAndPublish(Scenario s) {
        enable(s, "acme::one", "acme::two", "acme::three");
        String actor = s.actorWith("test_upload");
        byte[] bytes = file(result(s, "acme::one", "PASS"), result(s, "acme::two", "FAIL"));

        TestResultsResult begun = stage(s, actor, "ci-1", bytes);
        assertThat(begun.state()).isEqualTo("OPEN");
        assertThat(Objects.requireNonNull(begun.upload()).state()).isEqualTo("STAGED");
        assertThat(begun.upload().size()).isEqualTo(bytes.length);
        assertThat(begun.upload().sha256()).isEqualTo(Sha256.ofBytes(bytes).hex());
        assertThat(begun.upload().received()).isZero();
        String ingestId = begun.upload().ingestId();

        byte[] first = Arrays.copyOfRange(bytes, 0, 40);
        byte[] rest = Arrays.copyOfRange(bytes, 40, bytes.length);
        assertThat(send(s, actor, ingestId, 0, first).received()).isEqualTo(40);
        // the last chunk again with the same bytes answers where the transfer stands and keeps nothing more
        Progress again = send(s, actor, ingestId, 0, first);
        assertThat(again.chunks()).isEqualTo(1);
        assertThat(again.received()).isEqualTo(40);
        var ahead = Expect.failure(() -> send(s, actor, ingestId, 3, rest), ConflictCode.ARTIFACT_CHUNK_CONFLICT);
        assertThat(ahead.args()).containsExactly("1");
        Progress done = send(s, actor, ingestId, 1, rest);
        assertThat(done.received()).isEqualTo(bytes.length);
        assertThat(done.chunks()).isEqualTo(2);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_ingest_file WHERE ingest_id = ?").param(ingestId).query(Long.class).single()).isEqualTo(2);

        TestResultsResult published = publish(s, actor, ingestId);
        assertThat(published.state()).isEqualTo("PUBLISHED");
        assertThat(published.replayed()).isFalse();
        assertThat(published.runId()).isEqualTo(begun.runId());
        assertThat(published.pass()).isEqualTo(1);
        assertThat(published.fail()).isEqualTo(1);
        assertThat(published.members()).isEqualTo(3);
        assertThat(published.met()).isEqualTo(1);
        assertThat(published.unmet()).isEqualTo(2);
        assertThat(published.historyId()).isNotNull();
        assertThat(state(s, "test_ingest", ingestId)).isEqualTo("PARSED");
        assertThat(s.testResultCountForRun(begun.runId())).isEqualTo(2);

        TestResultsResult replayed = publish(s, actor, ingestId);
        assertThat(replayed.replayed()).isTrue();
        assertThat(replayed.historyId()).isNull();
        TestResultsResult sameKey = stage(s, actor, "ci-1", bytes);
        assertThat(sameKey.replayed()).isTrue();
        assertThat(sameKey.runId()).isEqualTo(begun.runId());
        assertThat(Objects.requireNonNull(sameKey.upload()).state()).isEqualTo("PARSED");
        var other = Expect.failure(() -> stage(s, actor, "ci-1", file(result(s, "acme::one", "FAIL"))),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(other).reason()).isEqualTo(ValidationReason.TEST_RUN_KEY_REUSED);
        assertThat(s.testRunCountInProject()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10074")
    @Test
    @DisplayName("a file of results takes no chunk after the owner revoked the grant of its author")
    void aFileTakesNoChunkAfterTheRevocation(Scenario s) {
        enable(s, "acme::one");
        String actor = s.actorWith("test_upload");
        byte[] bytes = file(result(s, "acme::one", "PASS"));
        String ingestId = Objects.requireNonNull(stage(s, actor, "ci-1", bytes).upload()).ingestId();
        s.bean(GrantService.class).revoke(new RevokeCommand(actor, null, null), TestOwners.OWNER);

        Expect.fails(() -> send(s, actor, ingestId, 0, bytes), TrustCode.SESSION_NOT_GRANTED);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_ingest_file WHERE ingest_id = ?").param(ingestId)
                .query(Long.class).single()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8735")
    @Test
    @DisplayName("TCM-UPL-02: a file is published only whole and by its author; a chunk past the declared size, a second staged file of the project and an ingest id given with results are refused")
    void refusalsBeforeTheFileIsRead(Scenario s) {
        enable(s, "acme::one");
        String actor = s.actorWith("test_upload");
        byte[] bytes = file(result(s, "acme::one", "PASS"));
        String ingestId = Objects.requireNonNull(stage(s, actor, "ci-2", bytes).upload()).ingestId();
        send(s, actor, ingestId, 0, Arrays.copyOfRange(bytes, 0, 10));

        Expect.fails(() -> publish(s, actor, ingestId), ConflictCode.ARTIFACT_INCOMPLETE);
        Expect.fails(() -> send(s, actor, ingestId, 1, bytes), ConflictCode.ARTIFACT_HASH_MISMATCH);
        String stranger = s.actorWith("test_upload");
        Expect.fails(() -> publish(s, stranger, ingestId), LookupCode.NOT_FOUND);
        Expect.fails(() -> send(s, stranger, ingestId, 1, Arrays.copyOfRange(bytes, 10, bytes.length)),
                LookupCode.NOT_FOUND);
        Expect.fails(() -> stage(s, actor, "ci-3", bytes), ConflictCode.ARTIFACT_LIMIT);
        var both = Expect.failure(() -> s.bean(TestResultsFlow.class).record(actor, new TestResultsCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, null, null,
                List.of(TestRuns.result(s, "acme::one", "PASS")), null,
                ingestId, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(both).reason()).isEqualTo(ValidationReason.MUST_BE_EXACTLY_ONE_OF);

        send(s, actor, ingestId, 1, Arrays.copyOfRange(bytes, 10, bytes.length));
        assertThat(publish(s, actor, ingestId).state()).isEqualTo("PUBLISHED");
        // a file that was read takes no more chunks
        var closed = Expect.failure(() -> send(s, actor, ingestId, 2, bytes), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(closed).reason()).isEqualTo(ValidationReason.TEST_INGEST_STATE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8736")
    @Test
    @DisplayName("TCM-UPL-03: a file that names a case outside the plan, or whose bytes are not the declared file, publishes nothing: the run fails to import, the file keeps the problem and its line only, and the run key begins again with a new file")
    void aRefusedFilePublishesNothing(Scenario s) {
        enable(s, "acme::one", "acme::two");
        String actor = s.actorWith("test_upload");
        byte[] bad = file(result(s, "acme::one", "PASS"), line(s.code() + "-TC-UNIT-9999", "FAIL"));
        String ingestId = staged(s, actor, "ci-4", bad);
        String runId = s.ctx().jdbc().sql("SELECT run_id FROM test_ingest WHERE id = ?").param(ingestId)
                .query(String.class).single();

        var refused = Expect.failure(() -> publish(s, actor, ingestId), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(refused).reason()).isEqualTo(ValidationReason.TEST_FILE_INVALID);
        assertThat(Expect.firstIssue(refused).reasonArgs()).containsExactly("NOT_IN_PLAN", "3");
        assertThat(state(s, "test_run", runId)).isEqualTo("FAILED_IMPORT");
        assertThat(state(s, "test_ingest", ingestId)).isEqualTo("FAILED");
        assertThat(s.ctx().jdbc().sql("SELECT error_text FROM test_ingest WHERE id = ?").param(ingestId)
                .query(String.class).single()).isEqualTo("NOT_IN_PLAN");
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_ingest WHERE id = ? AND error_line = 3").param(ingestId).query(Long.class).single()).isEqualTo(1);
        assertThat(s.testResultCountForRun(runId)).isZero();
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_case_state WHERE project_id = ?").param(s.projectId()).query(Long.class).single()).isZero();
        // publishing the refused file again answers its state, not a second reading
        var again = Expect.failure(() -> publish(s, actor, ingestId), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(again).reason()).isEqualTo(ValidationReason.TEST_INGEST_STATE);

        byte[] good = file(result(s, "acme::one", "PASS"), result(s, "acme::two", "PASS"));
        String second = staged(s, actor, "ci-4", good);
        assertThat(second).isNotEqualTo(ingestId);
        TestResultsResult published = publish(s, actor, second);
        assertThat(published.runId()).isEqualTo(runId);
        assertThat(published.pass()).isEqualTo(2);
        assertThat(published.met()).isEqualTo(2);

        // bytes that are not the declared file: the chunks match their own hashes, the whole does not
        byte[] declared = file(result(s, "acme::one", "PASS"));
        byte[] sent = file(result(s, "acme::one", "FAIL"));
        String mismatch = Objects.requireNonNull(s.bean(TestResultsFlow.class).record(actor, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE, "ci-5", "linux", null,
                new UploadInput((long) sent.length, Sha256.ofBytes(declared).hex(), "TEST_NDJSON"), null,
                Scenario.REASON)).upload()).ingestId();
        send(s, actor, mismatch, 0, sent);
        var hash = Expect.failure(() -> publish(s, actor, mismatch), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(hash).reasonArgs()).first().isEqualTo("HASH_MISMATCH");
        assertThat(state(s, "test_ingest", mismatch)).isEqualTo("FAILED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7396")
    @Test
    @DisplayName("TCM-UPL-04: adding another case to the milestone after staging still publishes cleanly, while unlinking a reported case fails import so the run key can restart")
    void milestoneChangesAfterStaging(Scenario s) {
        enable(s, "acme::one");
        String actor = s.actorWith("test_upload");
        byte[] bytes = file(result(s, "acme::one", "PASS"));
        String ingestId = staged(s, actor, "ci-6", bytes);
        TestRuns.sync(s, MILESTONE, "acme::one", "acme::two");

        TestResultsResult published = publish(s, actor, ingestId);
        assertThat(published.state()).isEqualTo("PUBLISHED");
        assertThat(published.members()).isEqualTo(2);
        assertThat(published.met()).isEqualTo(1);
        assertThat(published.unmet()).isEqualTo(1);

        // If a case reported by a staged file is unlinked before publish, publish fails cleanly and the run key restarts
        byte[] twoBytes = file(result(s, "acme::two", "PASS"));
        String unlinkedIngest = staged(s, actor, "ci-6b", twoBytes);
        String runId = s.ctx().jdbc().sql("SELECT run_id FROM test_ingest WHERE id = ?").param(unlinkedIngest)
                .query(String.class).single();
        String milestoneId = s.bean(MilestoneService.class).list(s.projectId(), true).stream()
                .filter(m -> MILESTONE.equals(m.name())).findFirst().orElseThrow().id();
        String caseTwo = TestRuns.caseId(s, "acme::two");
        s.bean(ConsoleTestService.class).changeCaseMilestone(TestOwners.OWNER, caseTwo, milestoneId, true, Scenario.uuid());

        var missing = Expect.failure(() -> publish(s, actor, unlinkedIngest), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(missing).reason()).isEqualTo(ValidationReason.TEST_FILE_INVALID);
        assertThat(Expect.firstIssue(missing).reasonArgs()).containsExactly("NOT_IN_PLAN", "2");
        assertThat(state(s, "test_run", runId)).isEqualTo("FAILED_IMPORT");
        assertThat(state(s, "test_ingest", unlinkedIngest)).isEqualTo("FAILED");

        String restarted = staged(s, actor, "ci-6b", bytes);
        TestResultsResult recovered = publish(s, actor, restarted);
        assertThat(recovered.runId()).isEqualTo(runId);
        assertThat(recovered.members()).isEqualTo(1);
        assertThat(recovered.met()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8737")
    @Test
    @DisplayName("TCM-UPL-05: the reaper deletes the bytes of a file left staged past abandon-after and gives its run up, and the bytes of a read file after its retention; the rows stay with their SHA-256 and outcome")
    void theReaperPurgesFilesLeftBehind(Scenario s) {
        enable(s, "acme::one");
        String actor = s.actorWith("test_upload");
        TestIngestRepository ingests = s.bean(TestIngestRepository.class);
        TestIngestStore store = s.bean(TestIngestStore.class);
        TestIngestReaper reaper = s.bean(TestIngestReaper.class);
        byte[] bytes = file(result(s, "acme::one", "PASS"));

        String left = Objects.requireNonNull(stage(s, actor, "ci-7", bytes).upload()).ingestId();
        send(s, actor, left, 0, Arrays.copyOfRange(bytes, 0, 20));
        List<TestIngestStore.Stored> leftChunks = ingests.chunks(left).stream()
                .map(c -> new TestIngestStore.Stored(c.storageKey(), c.keyId())).toList();
        String runId = Objects.requireNonNull(ingests.find(left).orElseThrow().runId());

        s.ctx().clock().set(TestClock.START.plus(Duration.ofHours(23)));
        reaper.reap();
        assertThat(state(s, "test_ingest", left)).isEqualTo("STAGED");
        s.ctx().clock().set(TestClock.START.plus(Duration.ofHours(25)));
        reaper.reap();
        assertThat(state(s, "test_ingest", left)).isEqualTo("PURGED");
        assertThat(state(s, "test_run", runId)).isEqualTo("ABANDONED");
        assertThat(ingests.find(left).orElseThrow().fileSha256()).isEqualTo(Sha256.ofBytes(bytes).hex());
        assertThat(ingests.chunks(left)).isEmpty();
        assertThatThrownBy(() -> {
            try (InputStream in = store.open(leftChunks)) {
                in.readAllBytes();
            }
        }).satisfies(failedWith(InfrastructureCode.ARTIFACT_CORRUPTED));

        // the run key begins again; a published file keeps its bytes until its retention has passed
        String read = staged(s, actor, "ci-7", bytes);
        publish(s, actor, read);
        reaper.reap();
        assertThat(state(s, "test_ingest", read)).isEqualTo("PARSED");
        s.ctx().clock().set(TestClock.START.plus(Duration.ofDays(32)));
        reaper.reap();
        assertThat(state(s, "test_ingest", read)).isEqualTo("PURGED");
        assertThat(state(s, "test_run", runId)).isEqualTo("PUBLISHED");
        s.ctx().clock().set(TestClock.START);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8738")
    @Test
    @DisplayName("TCM-UPL-06: a staged file past abandon-after takes no chunk and is not read, even before the reaper ran, and keeps no copy of the refused chunk; the answer gives the time it is given up, which a second staging of the same file keeps")
    void aFilePastItsTimeTakesNothing(Scenario s) {
        enable(s, "acme::one");
        String actor = s.actorWith("test_upload");
        TestIngestStore store = s.bean(TestIngestStore.class);
        byte[] bytes = file(result(s, "acme::one", "PASS"));
        try {
            TestResultsResult begun = stage(s, actor, "ci-9", bytes);
            Instant until = Objects.requireNonNull(Objects.requireNonNull(begun.upload()).stagedUntil());
            assertThat(until).isEqualTo(s.ctx().clock().instant().plus(Duration.ofHours(24)));
            String ingestId = begun.upload().ingestId();
            send(s, actor, ingestId, 0, Arrays.copyOfRange(bytes, 0, 20));

            s.ctx().clock().set(s.ctx().clock().instant().plus(Duration.ofHours(23)));
            assertThat(Objects.requireNonNull(stage(s, actor, "ci-9", bytes).upload()).stagedUntil()).isEqualTo(until);

            s.ctx().clock().set(until);
            int files = store.list().size();
            Expect.fails(() -> send(s, actor, ingestId, 1, Arrays.copyOfRange(bytes, 20, bytes.length)),
                    ConflictCode.ARTIFACT_EXPIRED);
            assertThat(store.list()).hasSize(files);
            assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_ingest_file WHERE ingest_id = ?").param(ingestId).query(Long.class).single()).isEqualTo(1);
            s.ctx().clock().set(until.minusSeconds(1));
            send(s, actor, ingestId, 1, Arrays.copyOfRange(bytes, 20, bytes.length));
            s.ctx().clock().set(until);
            Expect.fails(() -> publish(s, actor, ingestId), ConflictCode.ARTIFACT_EXPIRED);
            assertThat(state(s, "test_ingest", ingestId)).isEqualTo("STAGED");
        } finally {
            s.ctx().clock().set(TestClock.START);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8739")
    @Test
    @DisplayName("TCM-UPL-07: the budget and the limit of an author span projects, so a file staged in another project that is not committed yet is waited for and counted, never passed by")
    void theBudgetIsCountedAfterAConcurrentStaging(Scenario s) throws Exception {
        enable(s, "acme::one");
        String actor = s.actorWith("test_upload");
        byte[] bytes = file(result(s, "acme::one", "PASS"));
        String other = s.otherProject();
        String milestone = other + "-acme";
        long budget = s.bean(TestIngestProperties.class).budgetBytes().toBytes();
        String competitor = UUID.randomUUID().toString();
        CompletableFuture<TestResultsResult> staging;
        try (Connection held = s.bean(DataSource.class).getConnection()) {
            held.setAutoCommit(false);
            // another request that stages a file of the whole budget in another project, whose rows it alone touches: it holds
            // the gate until it commits
            try (PreparedStatement mine = held.prepareStatement(
                    "INSERT INTO milestone (id, project_id, name, status, sort_order) VALUES (?, ?, ?, 'ACTIVE', 1)");
                    PreparedStatement gate = held.prepareStatement(
                    "UPDATE upload_quota_gate SET revision = revision + 1 WHERE id = 1");
                    PreparedStatement insert = held.prepareStatement("INSERT INTO test_ingest (id, project_id, milestone_id, "
                            + "file_sha256, byte_size, file_format, parser_version, state, created_by, created_at, purge_after) "
                            + "VALUES (?, ?, ?, ?, ?, 'TEST_NDJSON', '1', 'STAGED', ?, ?, ?)")) {
                mine.setString(1, milestone);
                mine.setString(2, other);
                mine.setString(3, MILESTONE);
                mine.executeUpdate();
                gate.executeUpdate();
                insert.setString(1, competitor);
                insert.setString(2, other);
                insert.setString(3, milestone);
                insert.setString(4, Sha256.ofBytes(bytes).hex());
                insert.setLong(5, budget);
                insert.setString(6, Scenario.AUTHOR);
                insert.setTimestamp(7, Timestamp.valueOf("2026-11-05 10:00:00"));
                insert.setTimestamp(8, Timestamp.valueOf("2026-11-06 10:00:00"));
                insert.executeUpdate();
            }
            staging = CompletableFuture.supplyAsync(() -> stage(s, actor, "ci-10", bytes));
            assertThatThrownBy(() -> staging.get(1, TimeUnit.SECONDS))
                    .as("the staging counted before the other staging committed")
                    .isInstanceOf(java.util.concurrent.TimeoutException.class);
            held.commit();
        }
        try {
            assertThatThrownBy(() -> staging.get(10, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                    .cause().isInstanceOfSatisfying(ConflictException.class, refused -> {
                        assertThat(refused.code()).isEqualTo(ConflictCode.ARTIFACT_LIMIT);
                        assertThat(refused.args()).containsExactly("test_ingest_budget");
                    });
        } finally {
            s.ctx().jdbc().sql("UPDATE test_ingest SET state = 'PURGED' WHERE id = ?").param(competitor).update();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8740")
    @Test
    @DisplayName("TCM-UPL-08: shards that an earlier call wrote another way are kept, never deleted: the run is given up, the call refused with CONCURRENT_MODIFICATION and the run key spent; a new run key publishes the file")
    void shardsWrittenAnotherWayAreKept(Scenario s) {
        enable(s, "acme::one", "acme::two");
        String actor = s.actorWith("test_upload");
        byte[] bytes = file(result(s, "acme::one", "PASS"), result(s, "acme::two", "PASS"));
        String ingestId = staged(s, actor, "ci-11", bytes);
        String runId = s.ctx().jdbc().sql("SELECT run_id FROM test_ingest WHERE id = ?").param(ingestId)
                .query(String.class).single();
        String two = TestRuns.caseId(s, "acme::two");
        // an earlier call stopped after writing shard 1 with other rows and a shard 2 the file has no room for
        for (int no = 1; no <= 2; no++) {
            s.ctx().jdbc().sql("INSERT INTO test_run_shard (run_id, shard_no, payload_sha256, row_count, uploaded_by, "
                    + "created_at) VALUES (?, ?, ?, 1, ?, ?)").params(runId, no, "0".repeat(64), actor,
                    Timestamp.valueOf("2026-11-05 10:00:00")).update();
        }
        s.ctx().jdbc().sql("INSERT INTO test_result (run_id, case_id, shard_no, outcome, flaky_flag, attempts) "
                + "VALUES (?, ?, 1, 'FAIL', 0, 1)").params(runId, two).update();

        Expect.fails(() -> publish(s, actor, ingestId), ConflictCode.CONCURRENT_MODIFICATION);
        assertThat(state(s, "test_run", runId)).isEqualTo("ABANDONED");
        assertThat(state(s, "test_ingest", ingestId)).isEqualTo("FAILED");
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_run_shard WHERE run_id = ?").param(runId).query(Long.class).single()).isEqualTo(2);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_result WHERE run_id = ? AND outcome = 'FAIL'").param(runId).query(Long.class).single()).isEqualTo(1);
        var spent = Expect.failure(() -> stage(s, actor, "ci-11", bytes), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(spent).reason()).isEqualTo(ValidationReason.TEST_RUN_KEY_REUSED);
        assertThat(Expect.firstIssue(spent).reasonArgs()).containsExactly(runId);

        TestResultsResult published = publish(s, actor, staged(s, actor, "ci-11b", bytes));
        assertThat(published.pass()).isEqualTo(2);
        assertThat(published.fail()).isZero();
        assertThat(published.runId()).isNotEqualTo(runId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8741")
    @Test
    @DisplayName("TCM-UPL-10: a run the reaper gives up after some of its shards were written keeps them, and its run key is spent; a refused or given-up run that holds no shard opens again under its run key")
    void aRunGivenUpKeepsItsShards(Scenario s) {
        enable(s, "acme::one");
        String actor = s.actorWith("test_upload");
        byte[] bytes = file(result(s, "acme::one", "PASS"));
        String ingestId = staged(s, actor, "ci-13", bytes);
        String runId = s.ctx().jdbc().sql("SELECT run_id FROM test_ingest WHERE id = ?").param(ingestId)
                .query(String.class).single();
        String one = TestRuns.caseId(s, "acme::one");
        // the server stopped after it wrote the first shard of the file
        s.ctx().jdbc().sql("INSERT INTO test_run_shard (run_id, shard_no, payload_sha256, row_count, uploaded_by, "
                + "created_at) VALUES (?, 1, ?, 1, ?, ?)").params(runId, "0".repeat(64), actor,
                Timestamp.valueOf("2026-11-05 10:00:00")).update();
        s.ctx().jdbc().sql("INSERT INTO test_result (run_id, case_id, shard_no, outcome, flaky_flag, attempts) "
                + "VALUES (?, ?, 1, 'PASS', 0, 1)").params(runId, one).update();
        try {
            s.ctx().clock().set(TestClock.START.plus(Duration.ofHours(25)));
            s.bean(TestIngestReaper.class).reap();
            assertThat(state(s, "test_run", runId)).isEqualTo("ABANDONED");
            assertThat(state(s, "test_ingest", ingestId)).isEqualTo("PURGED");
            assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_run_shard WHERE run_id = ?").param(runId).query(Long.class).single()).isEqualTo(1);
            assertThat(s.testResultCountForRun(runId)).isEqualTo(1);
            var spent = Expect.failure(() -> stage(s, actor, "ci-13", bytes), ValidationCode.VALIDATION_FAILED);
            assertThat(Expect.firstIssue(spent).reason()).isEqualTo(ValidationReason.TEST_RUN_KEY_REUSED);

            // a run given up before any shard opens again under its run key and keeps its id
            String bare = stage(s, actor, "ci-14", bytes).runId();
            s.ctx().clock().set(TestClock.START.plus(Duration.ofHours(50)));
            s.bean(TestIngestReaper.class).reap();
            assertThat(state(s, "test_run", bare)).isEqualTo("ABANDONED");
            assertThat(publish(s, actor, staged(s, actor, "ci-14", bytes)).runId()).isEqualTo(bare);
        } finally {
            s.ctx().clock().set(TestClock.START);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8742")
    @Test
    @DisplayName("TCM-UPL-09: a chunk file that no row names is deleted by the reaper once it is older than abandon-after; a recorded chunk stays")
    void strayChunkFilesAreSwept(Scenario s) {
        enable(s, "acme::one");
        String actor = s.actorWith("test_upload");
        TestIngestStore store = s.bean(TestIngestStore.class);
        TestIngestReaper reaper = s.bean(TestIngestReaper.class);
        byte[] bytes = file(result(s, "acme::one", "PASS"));
        String stray = store.write(bytes, Sha256.ofBytes(bytes)).storageKey();
        try {
            reaper.reap();
            assertThat(store.list()).extracting(f -> f.key().hex()).contains(stray);
            // a day on, by the clock of the server: the files written now are older than abandon-after
            s.ctx().clock().set(Instant.now().plus(Duration.ofHours(25)));
            String ingestId = staged(s, actor, "ci-12", bytes);
            String kept = s.bean(TestIngestRepository.class).chunks(ingestId).getFirst().storageKey();
            reaper.reap();
            assertThat(store.list()).extracting(f -> f.key().hex()).contains(kept).doesNotContain(stray);
            assertThat(store.remove(stray)).isFalse();
        } finally {
            s.ctx().clock().set(TestClock.START);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10002")
    @Test
    @DisplayName("TCM-UPL-11: result NDJSON with two results of the same case fails cleanly with KEY_TWICE and marks run FAILED_IMPORT and ingest FAILED")
    void twoResultsOfOneCaseFailCleanly(Scenario s) {
        enable(s, "acme::dup-target");
        String actor = s.actorWith("test_upload");
        byte[] bytes = file(
                result(s, "acme::dup-target", "PASS"),
                result(s, "acme::dup-target", "FAIL"));
        String ingestId = staged(s, actor, "ci-dup-case-1", bytes);
        String runId = s.ctx().jdbc().sql("SELECT run_id FROM test_ingest WHERE id = ?").param(ingestId)
                .query(String.class).single();

        var err = Expect.failure(() -> publish(s, actor, ingestId), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(err).reason()).isEqualTo(ValidationReason.TEST_FILE_INVALID);
        assertThat(Expect.firstIssue(err).reasonArgs()).containsExactly("KEY_TWICE", "3");
        assertThat(state(s, "test_run", runId)).isEqualTo("FAILED_IMPORT");
        assertThat(state(s, "test_ingest", ingestId)).isEqualTo("FAILED");
        assertThat(s.testResultCountForRun(runId)).isZero();
    }
}
