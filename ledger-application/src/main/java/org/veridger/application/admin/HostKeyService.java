// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.security.PublicKey;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.attestation.AttestationException;
import org.veridger.attestation.KeyBlock;
import org.veridger.attestation.PublicKeys;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.HostKeyRepository;
import org.veridger.database.repository.HostKeyStateRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HostKey;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.VisibleText;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The public keys of the client PCs that sign the author attestation of the MCP writes. Used by the owner's command line
 * tool and the JSON API of the admin web, never by an MCP tool: only the owner decides which key is accepted (the owner
 * compares the fingerprint with the one that the hook command {@code host-key} printed on the PC). A key is registered under a label that names the PC; it stands
 * for the host, not for an author, so the grants of a session are not touched by it. The owner closes a key with
 * {@link #revoke}; rows are never deleted, so the keys a label had stay on record. A key is live under one label only, and a
 * label has one live key at a time: the same key under the same label again changes nothing, the same key under another label
 * and another key under a live label are refused.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class HostKeyService {

    /** The label and the public key (X.509 DER in base64, as the hook prints it) with an optional note. */
    public record RegisterCommand(@Nullable String label, @Nullable String publicKey, @Nullable String note) {
    }

    /**
     * What was registered: the row, the label and the fingerprint the owner compares; {@code created} is false when the
     * same key was live under this label already (nothing was written).
     */
    public record Registered(long id, String label, String fingerprint, boolean created) {
    }

    /** What was closed: the label and the fingerprint of the key. */
    public record Revoked(String label, String fingerprint) {
    }

    /**
     * A key as the owner pasted it, ready to compare and to register: the public key alone, or the whole block that the
     * hook command {@code host-key <server>} prints ({@link KeyBlock}). {@code server} is the server the key was made for
     * when the owner pasted the block (to show it next to the fingerprint), {@code null} for the bare key.
     */
    public record PresentedKey(String publicKey, String fingerprint, @Nullable String server) {
    }

    /**
     * A registration as the owner sends it: the label, what the PC printed (the public key alone or the whole block) and the
     * fingerprint that the owner read on the PC.
     */
    public record PresentedCommand(@Nullable String label, @Nullable String publicKey, @Nullable String fingerprint) {
    }

    /** What {@link #registerPresented} did: {@link Registered} and the server of {@link PresentedKey}. */
    public record PresentedRegistration(String label, String fingerprint, boolean created, @Nullable String server) {
    }

    private final HostKeyStateRepository state;
    private final HostKeyRepository keys;
    private final IdAllocator ids;
    private final OwnerAuditWriter audit;
    private final Clock clock;

    /**
     * Registers the key under the label and records who did it in the owner's audit trail. The same key live under the
     * same label already changes nothing and answers with the existing row. A key that is live under another label is
     * refused (DUPLICATE_KEY), and so is a label that has another live key (DUPLICATE_KEY): a key is never replaced
     * silently, the owner revokes the old one first. A registration that breaks a unique key at the insert (the same
     * moment as another one) ends with the translated DUPLICATE_KEY and everything it wrote is rolled back with its
     * transaction (principle 4.4: no retry, the owner sends the command again and reads the winner's row).
     *
     * @throws ValidationException VALIDATION_FAILED path {@code label} (MUST_MATCH) or {@code public_key}
     *         (REQUIRED, MUST_BE_ED25519_PUBLIC_KEY)
     * @throws ConflictException   DUPLICATE_KEY
     */
    public Registered register(RegisterCommand command, OwnerIdentity actor) {
        String label = requireLabel(command.label());
        PublicKey key = key(command.publicKey());
        String fingerprint = PublicKeys.fingerprint(key);
        return state.findLiveByFingerprint(fingerprint).map(holder -> sameLabel(holder, label, fingerprint))
                .orElseGet(() -> registerNew(label, key, fingerprint, command.note(), actor));
    }

    /**
     * Registers the key that the owner presents, only when it has the fingerprint that the owner read on the PC (spaces and
     * line breaks around it and its letter case do not matter; a control character around it is refused like one inside it).
     * The fingerprint line of a block does not stand for that comparison: it comes from the same place as the key.
     *
     * @throws ValidationException as {@link #present} and {@link #register}, and VALIDATION_FAILED path {@code fingerprint}
     *         (REQUIRED, CONTAINS_CONTROL_CHAR, KEY_FINGERPRINT_DIFFERS with the fingerprint of the key)
     * @throws ConflictException   DUPLICATE_KEY
     */
    public PresentedRegistration registerPresented(PresentedCommand command, OwnerIdentity actor) {
        PresentedKey key = present(command.publicKey());
        String read = VisibleText.text("fingerprint", withoutPasteEdges(command.fingerprint()), false, true);
        if (read == null) {
            throw ValidationException.invalid("fingerprint", ValidationReason.REQUIRED);
        }
        if (!Objects.equals(key.fingerprint(), read.toLowerCase(Locale.ROOT))) {
            throw ValidationException.invalid("fingerprint", ValidationReason.KEY_FINGERPRINT_DIFFERS, key.fingerprint());
        }
        Registered registered = register(new RegisterCommand(command.label(), key.publicKey(), null), actor);
        return new PresentedRegistration(registered.label(), registered.fingerprint(), registered.created(), key.server());
    }

    /**
     * The text without the spaces and line breaks (CR, LF) that typing and pasting leave around it, and nothing else: any other
     * control character stays for {@link VisibleText#text} to refuse.
     */
    private static @Nullable String withoutPasteEdges(@Nullable String text) {
        if (text == null) {
            return null;
        }
        int start = 0;
        int end = text.length();
        while (start < end && isPasteEdge(text.charAt(start))) {
            start++;
        }
        while (end > start && isPasteEdge(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(start, end);
    }

    private static boolean isPasteEdge(char c) {
        return c == ' ' || c == '\r' || c == '\n';
    }

    /** The key is live for nobody: it is registered under the label, unless the label has another live key. */
    private Registered registerNew(String label, PublicKey key, String fingerprint, @Nullable String note,
            OwnerIdentity actor) {
        if (state.findLiveByLabel(label).isPresent()) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("host_key_label", label));
        }
        HostKey row;
        try {
            row = keys.insert(HostKey.register(ids.next(Counter.HOST_KEY), label, PublicKeys.encode(key), fingerprint,
                    actor.value(), clock.instant(), note));
        } catch (DuplicateKeyException duplicate) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("host_key", fingerprint), duplicate);
        }
        audit.record(actor, OwnerAction.HOST_KEY_REGISTERED, label, "key=" + fingerprint);
        return new Registered(row.id(), label, fingerprint, true);
    }

    /** The key is live already: under this label it is the answer of a repeated registration, under another it is refused. */
    private static Registered sameLabel(HostKey holder, String label, String fingerprint) {
        if (Objects.equals(holder.label(), label)) {
            return new Registered(holder.id(), holder.label(), holder.fingerprint(), false);
        }
        throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("public_key", fingerprint));
    }

    /**
     * Closes the live key that {@code reference} names (its fingerprint in any letter case, or its label) and records who
     * did it. A session that signs with the key is refused from then on; the grants of its authors stay.
     *
     * @throws LookupException NOT_FOUND when no live key has that fingerprint or label
     */
    public Revoked revoke(@Nullable String reference, OwnerIdentity actor) {
        String text = VisibleText.token(reference);
        if (text.isEmpty()) {
            throw ValidationException.invalid("host_key", ValidationReason.REQUIRED);
        }
        Optional<HostKey> live = isFingerprint(text.toLowerCase(Locale.ROOT))
                ? state.findLiveByFingerprint(text.toLowerCase(Locale.ROOT)) : state.findLiveByLabel(text);
        HostKey open = live.orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("host key", text)));
        if (!state.close(open.id(), clock.instant())) {
            // closed between the read and the update by another owner action: the same answer as no live key
            throw new LookupException(LookupCode.NOT_FOUND, List.of("host key", text));
        }
        audit.record(actor, OwnerAction.HOST_KEY_REVOKED, open.label(), "key=" + open.fingerprint());
        return new Revoked(open.label(), open.fingerprint());
    }

    /**
     * Reads what the owner pasted: a bare public key, or the block of the hook command. A block's fingerprint line must
     * belong to its key. Nothing is stored.
     *
     * @throws ValidationException VALIDATION_FAILED path {@code public_key} (REQUIRED, MUST_BE_ED25519_PUBLIC_KEY,
     *         MUST_BE_HOST_KEY_BLOCK, KEY_BLOCK_FINGERPRINT_DIFFERS)
     */
    @Transactional(readOnly = true)
    public PresentedKey present(@Nullable String text) {
        if (text == null) {
            throw ValidationException.invalid("public_key", ValidationReason.REQUIRED);
        }
        if (!KeyBlock.isBlock(text)) {
            PublicKey key = key(text);
            return new PresentedKey(PublicKeys.encode(key), PublicKeys.fingerprint(key), null);
        }
        try {
            KeyBlock block = KeyBlock.parse(text);
            return new PresentedKey(block.publicKey(), block.fingerprint(), block.server());
        } catch (AttestationException failure) {
            ValidationReason reason = switch (failure.reason()) {
                case KEY_BLOCK_FINGERPRINT -> ValidationReason.KEY_BLOCK_FINGERPRINT_DIFFERS;
                case KEY_INVALID -> ValidationReason.MUST_BE_ED25519_PUBLIC_KEY;
                // a block that is not one: every other reason of the parser (no token or signature is read here)
                case MALFORMED, SIGNATURE_INVALID, KEY_BLOCK_INVALID -> ValidationReason.MUST_BE_HOST_KEY_BLOCK;
            };
            throw ValidationException.invalid("public_key", reason, failure);
        }
    }

    /** Every live key, by label ({@code host-key-list}). */
    @Transactional(readOnly = true)
    public List<HostKey> liveKeys() {
        return state.findAllLive();
    }

    private static String requireLabel(@Nullable String label) {
        if (label == null || VisibleText.isBlank("label", label)) {
            throw ValidationException.invalid("label", ValidationReason.REQUIRED);
        }
        if (!HostKey.isLabel(label)) {
            throw ValidationException.invalid("label", ValidationReason.MUST_MATCH, HostKey.LABEL_FORMAT);
        }
        return label;
    }

    private static boolean isFingerprint(String text) {
        return PublicKeys.isFingerprint(text);
    }

    private static PublicKey key(@Nullable String text) {
        if (text == null || VisibleText.token(text).isEmpty()) {
            throw ValidationException.invalid("public_key", ValidationReason.REQUIRED);
        }
        try {
            return PublicKeys.decode(text);
        } catch (AttestationException failure) {
            throw ValidationException.invalid("public_key", ValidationReason.MUST_BE_ED25519_PUBLIC_KEY, failure);
        }
    }
}
