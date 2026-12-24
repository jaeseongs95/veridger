// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.domain.rule.Channel;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Change the state of an issue, specification, task, or milestone criterion through the author channel. */
@Service
@Transactional
@RequiredArgsConstructor
public class TransitionService {

    private final TransitionOperation operation;

    public TransitionResult transition(@Nullable String actor, TransitionCommand command) {
        return operation.run(actor, Channel.AUTHOR, command);
    }
}
