// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.database;

import java.util.Set;
import org.springframework.stereotype.Component;
import org.veridger.commandline.FailureException;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.servertool.ServerErrorCode;

/**
 * The one place where a refusal of the ledger becomes the refusal of the CLI. The kind of refusal is an exhaustive switch
 * over the sealed {@link LedgerException} (a new kind does not compile until it is dealt with here). What the owner asked
 * for ({@link Context}) decides which CLI code a refusal of the host keys becomes. No value the owner typed is part of a
 * message.
 */
@Component
public final class LedgerRefusals {

    private static final Set<ValidationReason> KEY_BLOCK_REASONS =
            Set.of(ValidationReason.MUST_BE_HOST_KEY_BLOCK, ValidationReason.KEY_BLOCK_FINGERPRINT_DIFFERS);

    /** What the command was doing when the ledger refused. */
    public enum Context {
        /** Any other command: the refusal is LEDGER_REFUSED with its code. */
        GENERIC,
        /** {@code host-key-register}. */
        HOST_KEY_REGISTER,
        /** {@code host-key-revoke}. */
        HOST_KEY_REVOKE,
        /** {@code passkey-code}: a live passkey refuses a code that could not be used (one passkey is allowed). */
        PASSKEY_CODE,
        /** {@code oauth-client-revoke}. */
        OAUTH_CLIENT_REVOKE,
        /** {@code oauth-grant-revoke}. */
        OAUTH_GRANT_REVOKE
    }

    public FailureException translate(LedgerException refused, Context context) {
        return switch (refused) {
            case ConflictException conflict -> conflict(conflict, context);
            case LookupException lookup -> lookup(lookup, context);
            case ValidationException invalid -> validation(invalid, context);
            case TrustException trust -> generic(trust);
            case InfrastructureException infrastructure -> generic(infrastructure);
            case TransitionException transition -> generic(transition);
            case AdminException admin -> admin(admin, context);
        };
    }

    private static FailureException admin(AdminException refused, Context context) {
        if (context == Context.PASSKEY_CODE && refused.code() == AdminCode.PASSKEY_ALREADY_REGISTERED) {
            return new FailureException(ServerErrorCode.PASSKEY_ALREADY_REGISTERED, refused);
        }
        return generic(refused);
    }

    private static FailureException conflict(ConflictException refused, Context context) {
        if (context == Context.HOST_KEY_REGISTER && refused.code() == ConflictCode.DUPLICATE_KEY) {
            return new FailureException(ServerErrorCode.HOST_KEY_IN_USE, refused);
        }
        return generic(refused);
    }

    private static FailureException lookup(LookupException refused, Context context) {
        if (refused.code() != LookupCode.NOT_FOUND) {
            return generic(refused);
        }
        return switch (context) {
            case HOST_KEY_REVOKE -> new FailureException(ServerErrorCode.NO_LIVE_HOST_KEY, refused);
            case OAUTH_CLIENT_REVOKE -> new FailureException(ServerErrorCode.NO_LIVE_OAUTH_CLIENT, refused);
            case OAUTH_GRANT_REVOKE -> new FailureException(ServerErrorCode.NO_LIVE_OAUTH_GRANT, refused);
            case GENERIC, HOST_KEY_REGISTER, PASSKEY_CODE -> generic(refused);
        };
    }

    private static FailureException validation(ValidationException refused, Context context) {
        if (context == Context.HOST_KEY_REGISTER && refused.code() == ValidationCode.VALIDATION_FAILED
                && !refused.issues().isEmpty()) {
            return hostKeyInput(refused, refused.issues().getFirst());
        }
        return generic(refused);
    }

    /** What is wrong with an operand of {@code host-key-register}; only the fingerprint of the key itself is an argument. */
    private static FailureException hostKeyInput(ValidationException refused, ValidationIssue issue) {
        return switch (issue.path()) {
            case "label" -> new FailureException(ServerErrorCode.INVALID_HOST_LABEL, refused);
            case "public_key" -> new FailureException(KEY_BLOCK_REASONS.contains(issue.reason())
                    ? ServerErrorCode.INVALID_KEY_BLOCK : ServerErrorCode.INVALID_PUBLIC_KEY, refused);
            case "fingerprint" -> new FailureException(ServerErrorCode.FINGERPRINT_MISMATCH, refused,
                    issue.reasonArgs().toArray(String[]::new));
            default -> generic(refused);
        };
    }

    /**
     * LEDGER_REFUSED with the code and, for a validation failure, the first path and reason (never an input value): the answer to a
     * refusal that means nothing more to the operator; public so that the migration tool answers such a refusal the same way.
     */
    public static FailureException generic(LedgerException refused) {
        String detail = refused.code().token();
        if (refused instanceof ValidationException invalid && !invalid.issues().isEmpty()) {
            ValidationIssue first = invalid.issues().getFirst();
            detail = detail + ": " + first.path() + " " + first.reason().name();
        }
        return new FailureException(ServerErrorCode.LEDGER_REFUSED, refused, detail);
    }
}
