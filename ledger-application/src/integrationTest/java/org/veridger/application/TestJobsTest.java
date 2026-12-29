// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.write.TestIngestFlow;
import org.veridger.application.write.TestJobs;
import org.veridger.application.write.TestJobs.Outcome;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.UploadInput;
import org.veridger.application.write.TestResultsFlow;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncFlow;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.database.repository.LinkedTestRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestJobRepository;
import org.veridger.database.repository.TestJobRepository.Key;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestJobState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.TestOwners;

/**
 * An uploaded test file whose sync or publication the server carries out by itself: the call is accepted, the same call tells
 * where the work stands, and it ends in the answer or the refusal that the call would have got if it had waited. Every test uses an
 * author of its own, because the limit of staged files of an author counts in every project of the context.
 */
@VeridgerKind("INT")
@AttachmentContext
class TestJobsTest {

    private static final String MILESTONE = "M1";
    private static final String HEADER = "{\"format_version\":3,\"kind\":\"header\",\"tool\":\"acme\",\"suite\":\"acme\"}";

    private static byte[] file(String... lines) {
        return String.join("\n", Stream.concat(Stream.of(HEADER), Stream.of(lines)).toList()).concat("\n")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static String testLine(String caseId) {
        return "{\"format_version\":3,\"kind\":\"test\",\"name\":\"acme::one\",\"case_kind\":\"UNIT\",\"case_ids\":[\"" + caseId
                + "\"],\"framework\":\"junit\"}";
    }

    private static String passLine(String caseId) {
        return "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"" + caseId + "\",\"outcome\":\"PASS\"}";
    }

    private static UploadInput upload(byte[] bytes, String format) {
        return new UploadInput((long) bytes.length, Sha256.ofBytes(bytes).hex(), format);
    }

    private static String sent(Scenario s, String author, String ingestId, byte[] bytes) {
        s.bean(TestIngestFlow.class).receive(AuthorId.of(author), ingestId, 0, bytes, Sha256.ofBytes(bytes).hex());
        return ingestId;
    }

    /** A manifest that arrived, for the milestone. */
    private static String manifest(Scenario s, String author, byte[] bytes) {
        return sent(s, author, Objects.requireNonNull(s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(
                Scenario.uuid(), s.projectId(), null, MILESTONE, null, null, null, null, upload(bytes, "MANIFEST_NDJSON"), null,
                null, Scenario.REASON)).upload()).ingestId(), bytes);
    }

    /** The call that syncs from the file, under this operation key. */
    private static TestSyncCommand sync(Scenario s, String operationKey, String ingestId) {
        return new TestSyncCommand(operationKey, s.projectId(), null, null, null, null, null, null, null, ingestId, null,
                Scenario.REASON);
    }

    private static Outcome.Accepted<?> accepted(Outcome<?> outcome) {
        assertThat(outcome).isInstanceOf(Outcome.Accepted.class);
        return (Outcome.Accepted<?>) outcome;
    }

    private static long historyRows(Scenario s) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM history WHERE project_id = ?").param(s.projectId())
                .query(Long.class).single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10340")
    @Test
    @DisplayName("a sync and a publication are accepted at once, the same call tells where they stand and then gets the answer, and they are done once; a key that a call carried out at once answered gets that answer")
    void theSameCallGetsTheAnswer(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestJobs jobs = s.bean(TestJobs.class);
        String author = s.actorWith("test_sync", "test_upload");
        String one = TestRuns.newCase(s, "acme::one").id();
        TestSyncCommand call = sync(s, Scenario.uuid(), manifest(s, author, file(testLine(one))));

        Outcome.Accepted<?> first = accepted(jobs.sync(author, call));
        assertThat(first.first()).isTrue();
        assertThat(first.progress().state()).isEqualTo(TestJobState.WAITING);
        assertThat(s.bean(LinkedTestRepository.class).ofSuite(s.projectId(), "acme")).as("nothing is done yet").isEmpty();
        assertThat(accepted(jobs.sync(author, call)).first()).as("the same call again").isFalse();

        jobs.carryOut(first.key());
        Outcome<TestSyncResult> over = jobs.sync(author, call);
        assertThat(over).isInstanceOfSatisfying(Outcome.Answered.class, answered ->
                assertThat(answered.result()).isEqualTo(s.bean(TestSyncFlow.class).sync(author, call)));
        assertThat(s.bean(LinkedTestRepository.class).ofSuite(s.projectId(), "acme")).hasSize(1);
        long written = historyRows(s);
        jobs.carryOut(first.key());
        assertThat(historyRows(s)).as("a call that is over is not carried out again").isEqualTo(written);

        Expect.fails(() -> jobs.sync(author, new TestSyncCommand(call.operationKey(), s.projectId(), null, null, null, null, null,
                null, null, call.ingestId(), "another commit", Scenario.REASON)), ConflictCode.OPERATION_CONFLICT);
        // a key that a call carried out at once has answered gets that answer, and is no work in the background
        TestSyncCommand atOnce = sync(s, Scenario.uuid(), manifest(s, author, file(testLine(one))));
        TestSyncResult answeredAtOnce = s.bean(TestSyncFlow.class).sync(author, atOnce);
        assertThat(jobs.sync(author, atOnce)).isInstanceOfSatisfying(Outcome.Answered.class, answered ->
                assertThat(answered.result()).isEqualTo(answeredAtOnce));
        assertThat(s.bean(TestJobRepository.class).find(new Key(author, atOnce.operationKey()))).isEmpty();
        Expect.fails(() -> jobs.sync(author, new TestSyncCommand(atOnce.operationKey(), s.projectId(), null, null, null, null,
                null, null, null, atOnce.ingestId(), "another commit", Scenario.REASON)), ConflictCode.OPERATION_CONFLICT);

        byte[] results = file(passLine(one));
        String resultsFile = sent(s, author, Objects.requireNonNull(s.bean(TestResultsFlow.class).record(author,
                new TestResultsCommand(Scenario.uuid(), s.projectId(), null, MILESTONE, "run-1", null, null,
                        upload(results, "TEST_NDJSON"), null, Scenario.REASON)).upload()).ingestId(), results);
        TestResultsCommand publish = new TestResultsCommand(Scenario.uuid(), s.projectId(), null, MILESTONE, null, null, null, null,
                resultsFile, Scenario.REASON);
        Outcome.Accepted<?> waiting = accepted(jobs.publish(author, publish));
        assertThat(Objects.requireNonNull(waiting.progress().run()).key()).isEqualTo("run-1");
        jobs.carryOut(waiting.key());
        assertThat(jobs.publish(author, publish)).isInstanceOfSatisfying(Outcome.Answered.class, answered ->
                assertThat(answered.result()).isInstanceOfSatisfying(TestResultsResult.class, run -> {
                    assertThat(run.state()).isEqualTo("PUBLISHED");
                    assertThat(run.pass()).isEqualTo(1);
                    assertThat(run.met()).isEqualTo(1);
                }));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10341")
    @Test
    @DisplayName("a refused work gives its refusal to the same call each time, and the grants that count are those at the time of the work")
    void theSameCallGetsTheRefusal(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestJobs jobs = s.bean(TestJobs.class);
        String author = s.actorWith("test_sync");
        String one = TestRuns.newCase(s, "acme::one").id();
        TestSyncCommand unreadable = sync(s, Scenario.uuid(), manifest(s, author, file(testLine(one), passLine(one))));
        jobs.carryOut(accepted(jobs.sync(author, unreadable)).key());
        for (int asked = 0; asked < 2; asked++) {
            var refused = Expect.failure(() -> jobs.sync(author, unreadable), ValidationCode.VALIDATION_FAILED);
            assertThat(Expect.firstIssue(refused).path()).isEqualTo("ingest_id");
            assertThat(Expect.firstIssue(refused).reason()).isEqualTo(ValidationReason.TEST_FILE_INVALID);
            assertThat(Expect.firstIssue(refused).reasonArgs()).containsExactly("NOT_MANIFEST", "3");
        }

        String other = s.actorWith("test_sync");
        TestSyncCommand good = sync(s, Scenario.uuid(), manifest(s, other, file(testLine(one))));
        Key key = accepted(jobs.sync(other, good)).key();
        s.bean(GrantService.class).revoke(new RevokeCommand(other, s.projectId(), "test_sync"), TestOwners.OWNER);
        jobs.carryOut(key);
        assertThat(s.bean(LinkedTestRepository.class).ofSuite(s.projectId(), "acme")).isEmpty();
        s.grant(other, s.projectId(), "test_sync");
        Expect.fails(() -> jobs.sync(other, good), TrustCode.SESSION_NOT_GRANTED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10508")
    @Test
    @DisplayName("the same call gets its first answer after the file it read is deleted, in the background and waited for, and "
            + "another request under its key is refused without anything of its file being read or changed")
    void theReplayNeedsNoFile(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestJobs jobs = s.bean(TestJobs.class);
        TestSyncFlow flow = s.bean(TestSyncFlow.class);
        String author = s.actorWith("test_sync");
        String one = TestRuns.newCase(s, "acme::one").id();
        TestSyncCommand waited = sync(s, Scenario.uuid(), manifest(s, author, file(testLine(one))));
        TestSyncResult first = flow.sync(author, waited);
        TestSyncCommand behind = sync(s, Scenario.uuid(), manifest(s, author, file(testLine(one))));
        jobs.carryOut(accepted(jobs.sync(author, behind)).key());
        TestSyncResult carried = flow.sync(author, behind);

        s.ctx().clock().advance(s.bean(TestIngestProperties.class).retention().plus(Duration.ofMinutes(1)));
        jobs.purge();

        assertThat(flow.sync(author, waited)).isEqualTo(first);
        assertThat(jobs.sync(author, behind)).isInstanceOfSatisfying(Outcome.Answered.class, answered ->
                assertThat(answered.result()).isEqualTo(carried));

        // a file that cannot be read would be marked as failed by reading it
        String unreadable = manifest(s, author, file(passLine(one)));
        long written = historyRows(s);
        Expect.fails(() -> flow.sync(author, sync(s, waited.operationKey(), unreadable)), ConflictCode.OPERATION_CONFLICT);
        Expect.fails(() -> jobs.sync(author, sync(s, behind.operationKey(), unreadable)), ConflictCode.OPERATION_CONFLICT);
        assertThat(s.bean(TestIngestRepository.class).find(unreadable).orElseThrow().state()).isEqualTo(TestIngestState.STAGED);
        assertThat(historyRows(s)).isEqualTo(written);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10342")
    @Test
    @DisplayName("a call that a stopped server left is found and carried out, one that is cut off three times ends in a refusal, and one that is over is deleted after the retention")
    void whatAStoppedServerLeft(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestJobs jobs = s.bean(TestJobs.class);
        TestJobRepository rows = s.bean(TestJobRepository.class);
        String author = s.actorWith("test_sync");
        String one = TestRuns.newCase(s, "acme::one").id();
        TestSyncCommand call = sync(s, Scenario.uuid(), manifest(s, author, file(testLine(one))));
        Key waiting = accepted(jobs.sync(author, call)).key();

        assertThat(jobs.left()).as("the server that accepted it is about to begin it").doesNotContain(waiting);
        s.ctx().clock().advance(Duration.ofSeconds(31));
        assertThat(jobs.left()).contains(waiting);
        jobs.left().stream().filter(waiting::equals).forEach(jobs::carryOut);
        assertThat(jobs.sync(author, call)).isInstanceOf(Outcome.Answered.class);
        assertThat(jobs.left()).doesNotContain(waiting);

        TestSyncCommand again = sync(s, Scenario.uuid(), Objects.requireNonNull(call.ingestId()));
        Key cutOff = accepted(jobs.sync(author, again)).key();
        for (int begun = 0; begun < 3; begun++) {
            assertThat(s.ctx().tx(() -> rows.begin(cutOff, s.ctx().clock().instant().minus(Duration.ofMinutes(10)),
                    s.ctx().clock().instant()))).isTrue();
            assertThat(jobs.left()).as("it may still be running").doesNotContain(cutOff);
            s.ctx().clock().advance(Duration.ofMinutes(11));
            assertThat(jobs.left()).contains(cutOff);
        }
        jobs.carryOut(cutOff);
        Expect.fails(() -> jobs.sync(author, again), InfrastructureCode.INTERNAL_ERROR);

        s.ctx().clock().advance(s.bean(TestIngestProperties.class).retention().plus(Duration.ofMinutes(1)));
        jobs.purge();
        assertThat(List.of(waiting, cutOff)).allSatisfy(over -> assertThat(rows.find(over)).isEmpty());
    }
}
