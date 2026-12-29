// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Function;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.database.repository.TestJobRepository.Job;
import org.veridger.database.repository.TestJobRepository.Key;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.TestJobState;
import org.veridger.domain.value.AuthorId;

/**
 * Syncs or publishes an uploaded test file apart from the call that asks for it. The call is accepted and answered at once; the
 * same call sent again tells where the work stands and, once it is over, gets its answer or its refusal. An accepted call is told
 * in the event {@link Begun}: who hears it hands the key to {@link #carryOut}; calls that a stopped server left are found with
 * {@link #left}.
 *
 * <p>Carrying a call out twice is harmless: the write has a receipt under the operation key, and the reading of a file goes on
 * where it stopped. So a call that was cut off is begun again. It opens no transaction: each step is one of {@link TestJobSteps}.
 */
@Slf4j
@Component
@ConditionalOnAttachments
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class TestJobs {

    private final TestJobSteps steps;
    private final TestManifestService manifests;
    private final TestIngestService results;
    private final LedgerJson json;
    private final ApplicationEventPublisher events;

    /** The calls that threads of this server carry out now. */
    private final Set<Key> carried = ConcurrentHashMap.newKeySet();
    /** The calls that this server handed to a thread and that have not ended there: each is handed once. */
    private final Set<Key> handed = ConcurrentHashMap.newKeySet();

    /** A call was accepted and stored: its work is to be carried out, on a thread of whoever hears this. */
    public record Begun(Key key) {
    }

    /** What a call gets that lets the server do the work by itself. */
    public sealed interface Outcome<R> {

        /** What {@code answered} makes of the answer when the work is over, else what {@code waiting} makes of where it stands. */
        <T> T either(Function<R, T> answered, Function<TestJobProgress, T> waiting);

        /** The work is over: its answer. */
        record Answered<R>(R result) implements Outcome<R> {

            @Override
            public <T> T either(Function<R, T> answered, Function<TestJobProgress, T> waiting) {
                return answered.apply(result);
            }
        }

        /** The work is still to be done; {@code first} for the call that brought it. */
        record Accepted<R>(Key key, TestJobProgress progress, boolean first) implements Outcome<R> {

            @Override
            public <T> T either(Function<R, T> answered, Function<TestJobProgress, T> waiting) {
                return waiting.apply(progress);
            }
        }
    }

    public Outcome<TestSyncResult> sync(@Nullable String actor, TestSyncCommand command) {
        if (steps.answeredWithoutJob(actor, ReceiptOperation.TEST_SYNC, command.operationKey(), command.projectId())) {
            return new Outcome.Answered<>(manifests.sync(actor, command));
        }
        return outcome(steps.accept(actor, ReceiptOperation.TEST_SYNC, command, command.projectId(),
                command.tests() == null && command.upload() == null ? command.ingestId() : null), TestSyncResult.class);
    }

    public Outcome<TestResultsResult> publish(@Nullable String actor, TestResultsCommand command) {
        if (steps.answeredWithoutJob(actor, ReceiptOperation.TEST_RESULTS, command.operationKey(), command.projectId())) {
            return new Outcome.Answered<>(results.publish(actor, command));
        }
        return outcome(steps.accept(actor, ReceiptOperation.TEST_RESULTS, command, command.projectId(),
                command.results() == null && command.upload() == null ? command.ingestId() : null), TestResultsResult.class);
    }

    private <R> Outcome<R> outcome(TestJobSteps.Accepted accepted, Class<R> type) {
        Job job = accepted.job();
        if (accepted.first()) {
            events.publishEvent(new Begun(job.key()));
        }
        String row = "test_job " + job.key().operationKey();
        return switch (job.state()) {
            case WAITING, RUNNING -> new Outcome.Accepted<>(job.key(), accepted.progress(), accepted.first());
            case DONE -> new Outcome.Answered<>(json.readStored(job.answer(), type, row));
            case REFUSED -> throw json.readStored(job.answer(), StoredRefusal.class, row).restored();
        };
    }

    /**
     * Hands the call to a thread of {@code executor}, which then carries it out, once: a call that waits for a thread already is
     * not handed again until a thread has ended it. A call that the executor refuses is given back, for the next look for the calls
     * that are left, and the refusal is thrown.
     */
    public void handTo(Executor executor, Key key) {
        if (!handed.add(key)) {
            return;
        }
        try {
            executor.execute(() -> carryOut(key));
        } catch (RejectedExecutionException full) {
            handed.remove(key);
            throw full;
        }
    }

    /**
     * Does the work of the call and keeps its answer or its refusal; nothing when it is over or somebody else does it. A failure
     * that is no refusal of the ledger ends the call too, as an internal error, so that it does not stay running, and goes on to the
     * thread that carried it out.
     */
    public void carryOut(Key key) {
        try {
            steps.begin(key).ifPresent(job -> {
                carried.add(key);
                try {
                    WriteResult answer = work(job);
                    steps.end(key, TestJobState.DONE, json.write(answer).text());
                } catch (LedgerException refused) {
                    steps.end(key, TestJobState.REFUSED, json.write(StoredRefusal.of(refused)).text());
                } catch (RuntimeException failed) {
                    LOG.error("the call {} of {} failed and is ended as an internal error", key.operationKey(), key.authorId());
                    steps.end(key, TestJobState.REFUSED, json.write(StoredRefusal.of(
                            new InfrastructureException(InfrastructureCode.INTERNAL_ERROR, List.of()))).text());
                    throw failed;
                } finally {
                    carried.remove(key);
                }
            });
        } finally {
            handed.remove(key);
        }
    }

    private WriteResult work(Job job) {
        AuthorId author = AuthorId.of(job.key().authorId());
        String row = "test_job " + job.key().operationKey();
        return job.operation() == ReceiptOperation.TEST_RESULTS
                ? results.publishAccepted(author, json.readStored(job.request(), TestResultsCommand.class, row))
                : manifests.syncAccepted(author, json.readStored(job.request(), TestSyncCommand.class, row));
    }

    /**
     * The calls that were accepted and that nobody carries out, as after a stop of the server. The calls that this server carries
     * out are noted as running first, so that work which takes long is not begun a second time.
     */
    public List<Key> left() {
        carried.forEach(steps::stillRunning);
        // the calls that this server holds already are the oldest ones, so they must not use up the number that is read
        Set<Key> held = Set.copyOf(handed);
        return steps.left(held.size()).stream().filter(key -> !held.contains(key)).toList();
    }

    /** Deletes the calls that have been over for long; answers how many. */
    public int purge() {
        return steps.purge();
    }
}
