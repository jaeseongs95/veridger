// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.apptest;

import java.time.Clock;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.HostKeyService;
import org.veridger.application.gate.HostKeyReads;
import org.veridger.application.gate.AttestationVerifier;
import org.veridger.application.gate.McpCallerResolver.Proof;
import org.veridger.application.gate.SignedAttestationVerifier;
import org.veridger.application.gate.ToolCall;
import org.veridger.domain.value.AuthorId;
import org.veridger.testing.TestOwners;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The service tests call the services with the plain author of a test ({@code claude:e2e-author}), as the services were
 * called before attestations were signed. This class stands in for the hook of the test PC: a plain value is signed with
 * the host key of the context (registered as the owner does, in a transaction of its own, the first time it is needed) and
 * then checked by the real {@link SignedAttestationVerifier}, so every call of a service test runs the whole verification:
 * key lookup, signature, binding, window. A value that already is a token (a test of the verification itself), a missing
 * value and a blank value are passed to the real verifier as they are.
 *
 * <p>A plain value that has no author format is signed like any other: the author format check of the verifier comes
 * first and refuses it, as it did before.
 */
public final class SigningAttestationVerifier implements AttestationVerifier {

    /** The tool of a call that is not made through a tool binding (the service tests call the services directly). */
    static final String DIRECT_TOOL = "ledger_service_test";

    private final SignedAttestationVerifier real;
    private final TestKeyRing keys;
    private final Clock clock;
    private final HostKeyService hostKeys;
    private final TransactionTemplate ownTransaction;
    private volatile boolean enrolled;

    SigningAttestationVerifier(SignedAttestationVerifier real, TestKeyRing keys, Clock clock, HostKeyService hostKeys,
            PlatformTransactionManager transactions) {
        this.real = real;
        this.keys = keys;
        this.clock = clock;
        this.hostKeys = hostKeys;
        this.ownTransaction = new TransactionTemplate(transactions,
                new DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_REQUIRES_NEW));
    }

    @Override
    public Proof prove(@Nullable String presented, ToolCall call, @Nullable String operationKey) {
        return check(presented, call, operationKey, null);
    }

    @Override
    public AuthorId verifyForWrite(@Nullable String presented, ToolCall call, @Nullable String operationKey) {
        return verifyForWrite(presented, call, operationKey, new HostKeyReads());
    }

    @Override
    public AuthorId verifyForWrite(@Nullable String presented, ToolCall call, @Nullable String operationKey,
            HostKeyReads reads) {
        return check(presented, call, operationKey, reads).requireAuthor();
    }

    private Proof check(@Nullable String presented, ToolCall call, @Nullable String operationKey,
            @Nullable HostKeyReads reads) {
        if (presented == null || presented.isBlank() || isTokenLike(presented)) {
            return verifyWith(presented, call, operationKey, reads);
        }
        enroll();
        // a call that is not made through a tool binding is signed for the tool and the digest of the direct calls
        ToolCall.Digested signed = switch (call) {
            case ToolCall.Outside _ -> new ToolCall.Digested(DIRECT_TOOL, TestKeyRing.DIRECT_DIGEST);
            case ToolCall.Named named -> new ToolCall.Digested(named.tool(), TestKeyRing.DIRECT_DIGEST);
            case ToolCall.Digested digested -> digested;
        };
        String token = keys.token(presented, signed.tool(), operationKey == null ? "" : operationKey,
                signed.argumentsDigest(), clock.instant());
        return verifyWith(token, signed, operationKey, reads);
    }

    /** A value that a test made as a token (or as something meant for one): it goes to the real verifier unchanged. */
    private static boolean isTokenLike(String presented) {
        int dot = presented.indexOf('.');
        int colon = presented.indexOf(':');
        return dot > 0 && (colon < 0 || dot < colon);
    }

    /** {@code reads} is what a write reads through; a read proof has none. */
    private Proof verifyWith(@Nullable String token, ToolCall call, @Nullable String operationKey,
            @Nullable HostKeyReads reads) {
        return reads == null ? real.prove(token, call, operationKey)
                : new Proof.Proven(real.verifyForWrite(token, call, operationKey, reads));
    }

    /**
     * Registers the host key of the context as the owner would (once per context): the transaction of its own commits at
     * once, so a rollback of the service call that needs the key does not take the key with it.
     */
    public void enroll() {
        if (!enrolled) {
            synchronized (this) {
                if (!enrolled) {
                    ownTransaction.executeWithoutResult(_ -> hostKeys.register(new HostKeyService.RegisterCommand(
                            "test-" + keys.keyId().substring(0, 12), keys.publicKey(), null), TestOwners.OWNER));
                    enrolled = true;
                }
            }
        }
    }
}
