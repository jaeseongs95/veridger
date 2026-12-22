// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;
import org.veridger.application.write.WriteResult.RecordCaseResult;
import org.veridger.domain.rule.Channel;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Record an observed case of an issue through the author channel. */
@Service
@Transactional
public class RecordCaseService {

    private final RecordCaseOperation operation;

    public RecordCaseService(RecordCaseOperation operation) {
        this.operation = operation;
    }

    public RecordCaseResult recordCase(@Nullable String actor, RecordCaseCommand command) {
        return operation.run(actor, Channel.AUTHOR, command);
    }
}
