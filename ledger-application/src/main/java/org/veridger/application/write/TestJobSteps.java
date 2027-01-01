// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestJobRepository;
import org.veridger.database.repository.TestJobRepository.Job;
import org.veridger.database.repository.TestJobRepository.Key;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestJobState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;

/**
 * The database steps of the calls that the server carries out by itself ({@link TestJobs}), each a short transaction of its
 * own: accepting one, beginning it, ending it, and finding those that a stopped server left.
 */
@Service
@Transactional
@ConditionalOnAttachments
@RequiredArgsConstructor
class TestJobSteps {

    /**
     * A call that nobody has noted as running for this long was cut off. A server that carries a call out notes it every time it
     * looks for the calls that were left ({@link TestJobs#left}), which is far more often than this.
     */
    static final Duration LOST_AFTER = Duration.ofMinutes(10);

    /** A call that waits this long was accepted by a server that stopped before it began it. */
    static final Duration WAITS_FOR = Duration.ofSeconds(30);

    /** A call that was cut off this many times is not begun again. */
    static final int MAX_ATTEMPTS = 3;

    private static final int LEFT_AT_ONCE = 100;

    private final WriteGate gate;
    private final TestIngestSteps files;
    private final TestIngestRepository ingests;
    private final TestRunRepository runs;
    private final TestJobRepository jobs;
    private final ReceiptService receipts;
    private final TestIngestProperties limits;
    private final LedgerJson json;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    /** The call as it stands, and whether this request brought it. */
    record Accepted(Job job, TestJobProgress progress, boolean first) {
    }

    /**
     * Accepts the call {@code command} on the file {@code ingestId}, or finds it accepted before. The caller, the grant and
     * the state of the file are checked at once, so what is accepted can begin; the rest is checked when it is carried out.
     */
    public Accepted accept(@Nullable String actor, ReceiptOperation operation, WriteCommand command, String projectId,
            @Nullable String ingestId) {
        OperationKey operationKey = OperationKey.parse(command.operationKey());
        ProjectId project = ProjectId.of(projectId);
        if (ingestId == null) {
            throw ValidationException.invalid("ingest_id", ValidationReason.REQUIRED_WHEN_SET, "background");
        }
        String file = TestResultsOperation.ingestId(ingestId);
        AuthorId author = gate.verifyAuthor(actor, command.operationKey());
        gate.requireLive(author, target(operation, project));
        Reason.of(command.reason());
        Key key = new Key(author.value(), operationKey.toString());
        String request = json.write(command).text();
        Optional<Job> known = jobs.find(key);
        if (known.isPresent()) {
            return answer(same(known.orElseThrow(), operation, request), false);
        }
        // a key that a call answered meanwhile without a job is that call's ({@link #answeredWithoutJob})
        if (receipts.find(author, key.operationKey()) instanceof ReceiptService.LoadedReceipt.Found) {
            throw new ConflictException(ConflictCode.OPERATION_CONFLICT, List.of(key.operationKey()));
        }
        if (operation == ReceiptOperation.TEST_RESULTS) {
            files.startAccepted(author, project, file);
        } else {
            files.startManifestAccepted(author, project, file);
        }
        Job job = new Job(key, operation, project.value(), file, request, TestJobState.WAITING, 0, null, now(), null);
        if (jobs.insert(job)) {
            // whoever hears this does so after the commit, so no work is begun on a row that is not there
            events.publishEvent(new TestJobs.Begun(key));
            return answer(job, true);
        }
        Job winner = jobs.find(key).orElseThrow(
                () -> new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("operationKey", key.operationKey())));
        return answer(same(winner, operation, request), false);
    }

    /**
     * Whether the key of this author answered a call that has no job: one carried out at once, or one whose job was deleted after
     * the retention. Such a call is answered as a call carried out at once is, which replays the receipt or refuses another request.
     * The caller has to hold the grant of the call on the project, as for the call itself.
     */
    @Transactional(readOnly = true)
    public boolean answeredWithoutJob(@Nullable String actor, ReceiptOperation operation,
            @Nullable String operationKey, String projectId) {
        AuthorId author = gate.verifyAuthor(actor, operationKey);
        gate.requireLive(author, target(operation, ProjectId.of(projectId)));
        Key key = new Key(author.value(), OperationKey.parse(operationKey).toString());
        return jobs.find(key).isEmpty() && receipts.find(author, key.operationKey()) instanceof ReceiptService.LoadedReceipt.Found;
    }

    /** What the call needs a grant for: the upload of results or the sync of the manifest, on its project. */
    private static Target target(ReceiptOperation operation, ProjectId project) {
        return new Target(project, operation == ReceiptOperation.TEST_RESULTS ? Scope.TEST_UPLOAD : Scope.TEST_SYNC);
    }

    private static Job same(Job known, ReceiptOperation operation, String request) {
        if (known.operation() != operation || !Objects.equals(known.request(), request)) {
            throw new ConflictException(ConflictCode.OPERATION_CONFLICT, List.of(known.key().operationKey()));
        }
        return known;
    }

    /** The call and where it stands; a file or a run that is no longer kept leaves the run out, and the answer stays. */
    private Accepted answer(Job job, boolean first) {
        TestJobProgress.Run run = ingests.find(job.ingestId()).map(TestIngestRepository.Ingest::runId).flatMap(runs::run)
                .map(r -> new TestJobProgress.Run(r.milestoneId(), r.id(), r.runKey(), r.state().name())).orElse(null);
        return new Accepted(job, new TestJobProgress(job.projectId(), job.ingestId(), run, job.key().authorId(),
                WriteOperation.ACCEPTED.login(), job.state(), job.acceptedAt(), job.startedAt()), first);
    }

    /** Begins a call that waits or was cut off; none when another thread or server carries it out, or it is over. */
    public Optional<Job> begin(Key key) {
        Instant now = now();
        if (!jobs.begin(key, now.minus(LOST_AFTER), now)) {
            return Optional.empty();
        }
        Job begun = jobs.find(key).orElseThrow();
        if (begun.attempts() > MAX_ATTEMPTS) {
            end(key, TestJobState.REFUSED, json.write(StoredRefusal.of(
                    new InfrastructureException(InfrastructureCode.INTERNAL_ERROR, List.of()))).text());
            return Optional.empty();
        }
        return Optional.of(begun);
    }

    /** Notes that the call is still being carried out. */
    public void stillRunning(Key key) {
        jobs.touch(key, now());
    }

    public void end(Key key, TestJobState state, String answer) {
        jobs.end(key, state, answer, now());
    }

    /** The calls left, up to {@value #LEFT_AT_ONCE} more than the {@code held} ones that the caller will leave out. */
    @Transactional(readOnly = true)
    public List<Key> left(int held) {
        Instant now = now();
        return jobs.left(now.minus(WAITS_FOR), now.minus(LOST_AFTER), LEFT_AT_ONCE + held);
    }

    /** Deletes the calls that are over for as long as the bytes of a read file are kept. */
    public int purge() {
        return jobs.deleteEnded(now().minus(limits.retention()));
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
