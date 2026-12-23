// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;
import org.veridger.application.write.WriteResult.CorrectResult;
import org.veridger.domain.rule.Channel;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Correct a history row through the author channel (a verification is corrected through the review service). */
@Service
@Transactional
public class CorrectService {

    private final CorrectOperation operation;

    public CorrectService(CorrectOperation operation) {
        this.operation = operation;
    }

    public CorrectResult correct(@Nullable String actor, CorrectCommand command) {
        return operation.run(actor, Channel.AUTHOR, command);
    }
}
