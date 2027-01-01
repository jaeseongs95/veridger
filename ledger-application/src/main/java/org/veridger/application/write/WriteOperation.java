// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.gate.AnsweredCall;
import org.veridger.application.gate.GateSession;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.Sha256;

/**
 * The fixed shape of every write, in the order of the gate: find out what the request touches, check the actor
 * and the grants (in the transaction of the write), validate the reason, validate and normalise the input, insert
 * the receipt first (a replay returns the stored response here), then apply the business rules and write, and
 * finally store the response in the receipt. The grants of a replay are those of the call that was answered
 * ({@link #targetsAnswered}). Each write is a subclass that fills in the three steps that differ.
 * The class has no transaction of its own: it runs inside the transaction of the service that calls it.
 */
@RequiredArgsConstructor(access = AccessLevel.PROTECTED)
public abstract class WriteOperation<C extends WriteCommand, R extends WriteResult> {

    /** The validated input of a request: what the receipt digest covers, and the work to do once it is the first. */
    public record Prepared<R>(CanonicalPayload.Fields payload, Function<WriteContext, R> execute) {
    }

    private final WriteTools tools;
    private final ReceiptOperation operation;
    private final Class<R> resultType;

    /** The gate, for the checks beyond {@link #authorize}. */
    protected final WriteGate gate() {
        return tools.gate();
    }

    /** The locks of the rows that a write touches. */
    protected final Rows rows() {
        return tools.rows();
    }

    /** The time of the write, as exact as the ledger stores it. */
    protected final Instant now() {
        return tools.now();
    }

    /** Locks the grants of the caller and refuses the write when one of the targets is not granted. */
    protected final void authorize(WriteContext ctx, List<Target> targets) {
        ctx.authorize(tools.gate(), targets);
    }

    /** Adds a row to the history of the write. */
    protected final long append(WriteContext ctx, HistoryWriter.Entry entry) {
        return tools.append(ctx, entry);
    }

    /**
     * What the request touches; the gate asks once its author is proven. Ids and tokens are checked for their form before
     * anything is looked up, so that a request that is refused for its form says nothing about the records it names.
     */
    protected abstract Resolution resolve(C command);

    protected Resolution resolve(C command, Channel channel) {
        return resolve(command);
    }

    /** As {@link #resolve(WriteCommand, Channel)} for an operation that reads a code list here, which a batch reads once. */
    Resolution resolve(C command, Channel channel, @Nullable BatchBuffer batch) {
        return resolve(command, channel);
    }

    /** Whether {@link WriteContext#authorize} automatically enforces the lockless work-rule ACK gate. */
    protected boolean enforceRulesAck() {
        return true;
    }

    /** Optional project for operations that require any live grant on that project (e.g. {@code ledger_rules_ack}). */
    protected Optional<ProjectId> anyGrantProject(C command) {
        return Optional.empty();
    }

    /** Validates and normalises the input; the work is run only when the receipt is new. */
    protected abstract Prepared<R> prepare(C command);

    /** As {@link #prepare(WriteCommand)} for an operation that reads a code list here, which a batch reads once. */
    Prepared<R> prepare(C command, @Nullable BatchBuffer batch) {
        return prepare(command);
    }

    /**
     * The targets that the call needed when it was answered, for the replay of an answer that is stored. By default
     * they are the targets the request needs now ({@code now}); an operation whose targets depend on the state of the
     * entities (a transition needs {@code verify} for a verification) derives them from the stored response instead,
     * so that a replay is not refused or answered otherwise because the entity has changed since.
     */
    protected List<Target> targetsAnswered(C command, R stored, List<Target> now) {
        return now;
    }

    /**
     * Runs the write for {@code actor} (the raw host attestation, possibly absent) through {@code channel}. Must be
     * called inside a transaction.
     */
    public final R run(@Nullable String actor, Channel channel, C command) {
        return run(actor, command.operationKey(), channel, command);
    }

    /**
     * As {@link #run(String, Channel, WriteCommand)}, for an operation of a batch: the attestation of the call is bound
     * to {@code boundOperationKey}, the operation key of the whole batch, while the operation has a key of its own
     * (derived from the key of the batch and its position).
     */
    public final R run(@Nullable String actor, @Nullable String boundOperationKey, Channel channel, C command) {
        return run(actor, boundOperationKey, channel, command, null);
    }

    /**
     * Package-private entry for {@link BatchService}: passes {@code batch} through {@link WriteContext} so locks and
     * deferred counter/history flushes obey the global canonical lock order across all operations in the batch.
     */
    final R run(@Nullable String actor, @Nullable String boundOperationKey, Channel channel, C command,
            @Nullable BatchBuffer batch) {
        return run(channel, command, batch, (lookup, answered) -> batch == null
                ? tools.gate().open(actor, boundOperationKey, channel, lookup, answered, null)
                : tools.gate().admit(tools.gate().verifyAuthor(actor, boundOperationKey, batch.hostKeys()), channel, lookup,
                        answered, batch::isAuthorized));
    }

    /**
     * The receipt of an earlier call of this author under the key, for a service that does work before the write and must not do
     * it for a key that is answered already. Must be called inside a transaction.
     */
    final ReceiptService.LoadedReceipt receiptOf(AuthorId author, @Nullable String operationKey) {
        return tools.receipts().find(author, operationKey);
    }

    /**
     * As {@link #receiptOf(AuthorId, String)} for the {@code actor} of a call, verified as the write verifies it and holding
     * the grant of the write, {@code scope} on {@code projectId}.
     */
    final ReceiptService.LoadedReceipt receiptOf(@Nullable String actor, @Nullable String operationKey, Scope scope,
            String projectId) {
        AuthorId author = tools.gate().verifyAuthor(actor, operationKey);
        tools.gate().requireLive(author, new Target(ProjectId.of(projectId), scope));
        return receiptOf(author, operationKey);
    }

    /** The stored answer of {@code loaded}, when it is the receipt of a call of this operation. */
    final Optional<R> answeredBy(ReceiptService.LoadedReceipt loaded) {
        return tools.receipts().answered(loaded, operation, resultType);
    }

    /**
     * The channel of a call that the server carries out by itself after it accepted it: the tools that let it do so are tools of
     * authors. The progress that such a call answers names the same login ({@link TestJobSteps}).
     */
    static final Channel ACCEPTED = Channel.AUTHOR;

    /** For a call whose author was proven when it was accepted, now that it is carried out. Must be called inside a transaction. */
    final R runAccepted(AuthorId author, C command) {
        return run(ACCEPTED, command, null, (lookup, answered) -> tools.gate().admit(author, ACCEPTED, lookup, answered, null));
    }

    private R run(Channel channel, C command, @Nullable BatchBuffer batch,
            BiFunction<Supplier<Resolution>, AnsweredCall, GateSession> open) {
        AtomicReference<ReceiptService.@Nullable LoadedReceipt> preloadedReceipt = new AtomicReference<>();
        GateSession session = open.apply(() -> resolve(command, channel, batch),
                (author, now) -> {
                    ReceiptService.LoadedReceipt found = tools.receipts().find(author, command.operationKey());
                    preloadedReceipt.set(found);
                    return tools.receipts().answered(found, operation, resultType)
                            .map(stored -> targetsAnswered(command, stored, now));
                });
        anyGrantProject(command).ifPresent(project -> tools.gate().requireAnyLiveOnProject(session.author(), project));
        return execute(session, command, batch, preloadedReceipt.get()).result();
    }

    /** For authenticated owner-console calls made within the corresponding service boundary. */
    final R runAsOwner(C command) {
        return execute(GateSession.of(AuthorId.OWNER, Channel.ADMIN), command, null, null).result();
    }

    /**
     * For a state change that the signed-in owner makes at the admin console: the owner is the reviewer of it (see
     * {@link GateSession#ownerConsole()}). Must be called inside a transaction of the console service.
     */
    final R runAsConsole(C command) {
        return answerAsConsole(command).result();
    }

    /** As {@link #runAsConsole}, for a service that writes or tells something beside the write and must do so once. */
    final Answer<R> answerAsConsole(C command) {
        return execute(GateSession.ownerConsole(), command, null, null);
    }

    /** For an authenticated CI credential calling test upload or test sync within its bound transaction. */
    final R runAsCi(CiCaller caller, C command) {
        return execute(GateSession.ci(caller), command, null, null).result();
    }

    /**
     * The answer of a call. The same call sent again gets the same {@code result}, so what a caller does beside the write (an
     * audit record, a warning) asks {@code replayed}: then this call wrote nothing.
     */
    record Answer<R>(R result, boolean replayed) {
    }

    private Answer<R> execute(GateSession session, C command, @Nullable BatchBuffer batch,
            ReceiptService.@Nullable LoadedReceipt loaded) {
        return session.bind(() -> {
            Reason reason = Reason.of(command.reason());
            OperationKey operationKey = OperationKey.parse(command.operationKey());
            Prepared<R> prepared = prepare(command, batch);
            Sha256 digest = CanonicalPayload.digest(operation.name(),
                    prepared.payload().text("reason", reason.text()));
            // a replay returns the stored response; the first call writes and stores its response in the receipt
            ReceiptService.Reservation<R> reservation = loaded != null
                    ? tools.receipts().reserveWithLoaded(operationKey, operation, digest, session.author(), session.channel(),
                            resultType, loaded)
                    : tools.receipts().reserve(operationKey, operation, digest, session.author(), session.channel(),
                            resultType);
            return switch (reservation) {
                case ReceiptService.Reservation.Replayed<R> replayed -> {
                    if (batch != null) {
                        batch.recordReplayed(replayed.response());
                    }
                    yield new Answer<>(replayed.response(), true);
                }
                case ReceiptService.Reservation.Reserved<R> _ -> {
                    R result = prepared.execute().apply(
                            WriteContext.of(session, reason, operationKey, batch, enforceRulesAck()));
                    if (batch == null) {
                        tools.receipts().finish(operationKey, session.author(), result);
                    } else {
                        batch.recordPendingReceipt(operationKey, session.author(), result);
                    }
                    yield new Answer<>(result, false);
                }
            };
        });
    }
}
