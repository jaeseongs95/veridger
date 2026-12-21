// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.WriteResult.CorrectResult;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.VerificationId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The signed-in owner retracts a verification record at the admin console: the same correction of the record's {@code CREATE}
 * row as {@code ledger_correct} of an agent (the same rows held, the same retraction row, a reason required), made by the owner as
 * a console write ({@link WriteOperation#runAsConsole}) with the owner identity as the evidence of the row.
 */
@Service
@Transactional
public class ConsoleRetractionService {

    private final CorrectOperation operation;
    private final VerificationRepository verifications;

    public ConsoleRetractionService(CorrectOperation operation, VerificationRepository verifications) {
        this.operation = operation;
        this.verifications = verifications;
    }

    /**
     * Retracts the record {@code verificationId} for {@code reason}.
     *
     * @throws LookupException NOT_FOUND when there is no such record
     * @throws org.veridger.domain.error.TransitionException NOTHING_CHANGES when it is retracted already
     */
    public CorrectResult retract(OwnerIdentity owner, String operationKey, String verificationId,
            @Nullable String reason) {
        Objects.requireNonNull(owner);
        String id = VerificationId.of(verificationId).value();
        long created = verifications.creation(id).orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND,
                List.of("verification", id)));
        return operation.runAsConsole(new CorrectCommand(operationKey, created, reason));
    }
}
