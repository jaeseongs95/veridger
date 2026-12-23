// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;
import org.veridger.application.write.WriteResult.RecordVerificationResult;
import org.veridger.domain.rule.Channel;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Record a verification of issues, specifications or tasks through the author channel. */
@Service
@Transactional
public class RecordVerificationService {

    private final RecordVerificationOperation operation;

    public RecordVerificationService(RecordVerificationOperation operation) {
        this.operation = operation;
    }

    public RecordVerificationResult recordVerification(@Nullable String actor, RecordVerificationCommand command) {
        return operation.run(actor, Channel.AUTHOR, command);
    }
}
