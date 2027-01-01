// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.receipt;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.ReceiptCompletionRepository;
import org.veridger.database.repository.ReceiptRepository;
import org.veridger.database.repository.ReceiptReservationRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.model.Receipt;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.Sha256;
import org.springframework.stereotype.Component;

/**
 * Idempotency. It has no transaction of its own: it joins the one of the write (principle 4.4). The receipt of the author and
 * the operation key is read first (each author has the keys of its own, like the uploads of {@code artifact-begin}): a committed
 * receipt of an earlier call answers with its stored response (a replay) or, for another operation, payload or channel under the
 * same key, with OPERATION_CONFLICT. Without one the receipt is inserted, in the transaction of the write.
 * A second call at the very same moment (a client that timed out and sent the request again) meets the unique key of the author
 * and the operation key: its insert waits until the first call ends and is skipped when that one commits, and the receipt of the
 * first call, now committed and visible to the next statement (READ COMMITTED), answers it exactly as if it had been read
 * first: a replay of the stored response, or OPERATION_CONFLICT for another operation, payload or channel. When the first call
 * rolls back, the insert of the second is made and it writes as the first. A failed write rolls its receipt back with
 * everything else, so a retry with a corrected payload is not a conflict.
 */
@Component
@RequiredArgsConstructor
public class ReceiptService {

    private final ReceiptRepository receipts;
    private final ReceiptReservationRepository reservations;
    private final ReceiptCompletionRepository completion;
    private final LedgerJson json;
    private final Clock clock;

    /**
     * What {@link #reserve} found: the caller is the first, or the same request was answered before. The two differ in
     * shape (the second carries the stored response), so the answer is a type of two variants and the caller decides
     * with a switch that has to name both.
     */
    public sealed interface Reservation<R> {

        /** The operation key is the caller's: it writes and then {@link ReceiptService#finish finishes} the receipt. */
        record Reserved<R>() implements Reservation<R> {
        }

        /** The same request was answered before: its stored response. */
        record Replayed<R>(R response) implements Reservation<R> {
        }
    }

    /** Result of a single {@code request_receipt} lookup shared between gate checks and reservation. */
    public sealed interface LoadedReceipt {

        /** A stored receipt row exists for the author and operation key. */
        record Found(Receipt receipt) implements LoadedReceipt {
        }

        /** No receipt row exists yet for the author and operation key. */
        record Absent() implements LoadedReceipt {
        }
    }

    /** One pending receipt to complete as part of a batch flush. */
    public record Finished(OperationKey operationKey, AuthorId author, Object response) {
    }

    /**
     * Reserves the operation key: {@link Reservation.Reserved} when the caller is the first and writes,
     * {@link Reservation.Replayed} with the stored response when the same request was answered before, also by a call of
     * this author that reserved the key at the very same moment and committed while this one waited for it.
     *
     * @throws ConflictException OPERATION_CONFLICT when the key of this author belongs to another operation, payload or
     *         channel; DUPLICATE_KEY when the unique key of the database holds a key of this author that is not exactly this
     *         one (a collation that compares without case)
     */
    public <R> Reservation<R> reserve(OperationKey id, ReceiptOperation operation, Sha256 digest, AuthorId author,
            Channel channel, Class<R> responseType) {
        LoadedReceipt loaded = lookup(author, id)
                .<LoadedReceipt>map(LoadedReceipt.Found::new)
                .orElseGet(LoadedReceipt.Absent::new);
        return reserveWithLoaded(id, operation, digest, author, channel, responseType, loaded);
    }

    /**
     * Runs {@code write} once for the operation key and stores what it answers: the same request sent again answers the stored
     * response and writes nothing. Must be called inside the transaction of the write; refused as {@link #reserve} refuses.
     */
    public <R> R once(OperationKey id, ReceiptOperation operation, Sha256 digest, AuthorId author, Channel channel,
            Class<R> responseType, Supplier<R> write) {
        return switch (reserve(id, operation, digest, author, channel, responseType)) {
            case Reservation.Replayed<R> replayed -> replayed.response();
            case Reservation.Reserved<R> _ -> {
                R response = write.get();
                finish(id, author, response);
                yield response;
            }
        };
    }

    /**
     * Same as {@link #reserve(OperationKey, ReceiptOperation, Sha256, AuthorId, Channel, Class)}, reusing a receipt
     * lookup already executed in the same transaction (for example by {@code WriteOperation}'s answered-call check) to
     * avoid a duplicate {@code request_receipt} SELECT.
     */
    public <R> Reservation<R> reserveWithLoaded(OperationKey id, ReceiptOperation operation, Sha256 digest,
            AuthorId author, Channel channel, Class<R> responseType, LoadedReceipt loaded) {
        return switch (loaded) {
            case LoadedReceipt.Found found -> new Reservation.Replayed<>(
                    storedResponse(found.receipt(), author, id, operation, digest, channel, responseType));
            case LoadedReceipt.Absent _ ->
                    insertReservation(id, operation, digest, author, channel, responseType);
        };
    }

    /** Looks up a stored receipt once for reuse across answered-target resolution and reservation. */
    public LoadedReceipt find(AuthorId author, @Nullable String operationKey) {
        return OperationKey.find(operationKey)
                .flatMap(id -> lookup(author, id))
                .<LoadedReceipt>map(LoadedReceipt.Found::new)
                .orElseGet(LoadedReceipt.Absent::new);
    }

    /** The receipt of exactly this author and key (the lookup of the database may compare without case). */
    private Optional<Receipt> lookup(AuthorId author, OperationKey id) {
        return receipts.findByAuthorIdAndOperationKey(author, id)
                .filter(stored -> Objects.equals(author, stored.authorId()) && Objects.equals(id, stored.operationKey()));
    }

    /** Extracts a completed stored response for {@code operation} from an already-loaded receipt. */
    public <R> Optional<R> answered(LoadedReceipt loaded, ReceiptOperation operation, Class<R> responseType) {
        if (loaded instanceof LoadedReceipt.Found(Receipt receipt)
                && receipt.operation() == operation
                && receipt.response() != null) {
            return Optional.of(json.read(receipt.response(), responseType));
        }
        return Optional.empty();
    }

    /**
     * The response that the receipt of this author and key stores, when the receipt is of {@code operation} and finished:
     * what a replay of the key answers if the rest of the request is the same. Nothing is reserved and nothing is
     * compared ({@link #reserve} compares the request); the gate asks it to find out which grants the call that was
     * answered needed, because a replay is checked against those and not against the state the world has now.
     */
    public <R> Optional<R> answered(AuthorId author, @Nullable String operationKey, ReceiptOperation operation,
            Class<R> responseType) {
        return answered(find(author, operationKey), operation, responseType);
    }

    /**
     * Inserts the reservation. When the key was taken between the read and the insert, the insert waited until the call that
     * took it committed and was skipped; the receipt of that call is read now and answers as a receipt read first does. A
     * skipped insert without an exact receipt met another key of this author that the database counts as the same.
     */
    private <R> Reservation<R> insertReservation(OperationKey id, ReceiptOperation operation, Sha256 digest,
            AuthorId author, Channel channel, Class<R> responseType) {
        if (reservations.reserve(Receipt.reserve(id, operation, digest, author, channel, clock.instant()))) {
            return new Reservation.Reserved<>();
        }
        Receipt winner = lookup(author, id).orElseThrow(
                () -> new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("operationKey", id.toString())));
        return new Reservation.Replayed<>(storedResponse(winner, author, id, operation, digest, channel, responseType));
    }

    /** The response stored for an operation key that this author reserved before; it must be the exact same request. */
    private <R> R storedResponse(Receipt stored, AuthorId author, OperationKey id, ReceiptOperation operation,
            Sha256 digest, Channel channel, Class<R> responseType) {
        boolean same = Objects.equals(stored.authorId(), author) && Objects.equals(stored.operationKey(), id)
                && stored.operation() == operation && Objects.equals(stored.payloadSha256(), digest)
                && Objects.equals(stored.login(), channel.login());
        if (!same) {
            throw new ConflictException(ConflictCode.OPERATION_CONFLICT, List.of(id.toString()));
        }
        if (stored.response() == null) {
            throw new InfrastructureException(InfrastructureCode.INTEGRITY_VIOLATION,
                    List.of("committed receipt without a response: " + id));
        }
        return json.read(stored.response(), responseType);
    }

    /** Stores the response of the first call, once, before the transaction commits. */
    public void finish(OperationKey id, AuthorId author, Object response) {
        if (!completion.finish(author, id, json.write(response))) {
            throw new InfrastructureException(InfrastructureCode.INTEGRITY_VIOLATION,
                    List.of("receipt missing or already finished: " + id));
        }
    }

    /** Stores responses for multiple reserved receipts in a single JDBC batch update. */
    public void finishAll(List<Finished> items) {
        if (items.isEmpty()) {
            return;
        }
        List<ReceiptCompletionRepository.FinishedReceipt> encoded = items.stream()
                .map(item -> new ReceiptCompletionRepository.FinishedReceipt(item.author(), item.operationKey(),
                        json.write(item.response())))
                .toList();
        OperationKey failed = completion.finishAll(encoded);
        if (failed != null) {
            throw new InfrastructureException(InfrastructureCode.INTEGRITY_VIOLATION,
                    List.of("receipt missing or already finished: " + failed));
        }
    }
}
